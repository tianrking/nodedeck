package eu.w0x7ce.nodedeck.android.hardware

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import eu.w0x7ce.nodedeck.hardware.HardwareTransport
import eu.w0x7ce.nodedeck.hardware.TransportState
import eu.w0x7ce.nodedeck.hardware.TransportType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android USB-OTG serial [HardwareTransport] backed by `usb-serial-for-android`.
 *
 * Discovers the first attached CDC/ACM, FTDI, CP210x, or CH34x USB serial device, checks
 * [UsbManager.hasPermission], configures 8N1 at [baudRate], and streams RX bytes into [incoming].
 */
class AndroidUsbSerialTransport(
    private val context: Context,
    val baudRate: Int = 115200,
    private val writeTimeoutMs: Int = 200,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HardwareTransport {

    private val appContext = context.applicationContext

    override val type: TransportType = TransportType.USB_SERIAL

    @Volatile
    private var resolvedLabel: String = "USB Serial ($baudRate baud)"

    override val label: String
        get() = resolvedLabel

    private val _state = MutableStateFlow(TransportState.DISCONNECTED)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val incoming: SharedFlow<ByteArray> = _incoming.asSharedFlow()

    private val lifecycleMutex = Mutex()
    private val writeMutex = Mutex()
    private val closing = AtomicBoolean(false)

    @Volatile private var usbPort: UsbSerialPort? = null
    @Volatile private var usbConnection: UsbDeviceConnection? = null
    @Volatile private var ioManager: SerialInputOutputManager? = null
    @Volatile private var ioExecutor: ExecutorService? = null

    override suspend fun connect() {
        lifecycleMutex.withLock {
            if (_state.value == TransportState.CONNECTED || _state.value == TransportState.CONNECTING) {
                return
            }
            closing.set(false)
            _state.value = TransportState.CONNECTING

            val opened = withContext(dispatcher) {
                openFirstAvailableDevice()
            }
            if (!opened && !closing.get()) {
                _state.value = TransportState.ERROR
            }
        }
    }

    private fun openFirstAvailableDevice(): Boolean {
        val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val drivers = runCatching {
            UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        }.getOrDefault(emptyList())

        val driver = drivers.firstOrNull() ?: run {
            resolvedLabel = "USB Serial (No Device)"
            return false
        }

        val device = driver.device
        if (!usbManager.hasPermission(device)) {
            resolvedLabel = "USB Permission Needed (${device.deviceName})"
            requestUsbPermission(usbManager, device)
            return false
        }

        val connection = usbManager.openDevice(device) ?: run {
            resolvedLabel = "USB Open Failed (${device.deviceName})"
            return false
        }

        val port = driver.ports.firstOrNull() ?: run {
            connection.close()
            resolvedLabel = "USB No Serial Port"
            return false
        }

        return try {
            port.open(connection)
            port.setParameters(
                baudRate,
                8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE,
            )
            runCatching {
                port.dtr = true
                port.rts = true
            }

            val listener = object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) {
                    if (data.isNotEmpty()) {
                        _incoming.tryEmit(data.copyOf())
                    }
                }

                override fun onRunError(e: Exception) {
                    if (!closing.get()) {
                        _state.value = TransportState.ERROR
                    }
                }
            }

            val manager = SerialInputOutputManager(port, listener)
            val executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "nodedeck-usb-serial-io").apply { isDaemon = true }
            }

            usbConnection = connection
            usbPort = port
            ioManager = manager
            ioExecutor = executor
            resolvedLabel = "USB ${device.productName ?: device.deviceName} @ $baudRate"
            _state.value = TransportState.CONNECTED
            executor.submit(manager)
            true
        } catch (_: IOException) {
            runCatching { port.close() }
            runCatching { connection.close() }
            resolvedLabel = "USB I/O Error"
            false
        } catch (_: Throwable) {
            runCatching { port.close() }
            runCatching { connection.close() }
            resolvedLabel = "USB Error"
            false
        }
    }

    private fun requestUsbPermission(usbManager: UsbManager, device: android.hardware.usb.UsbDevice) {
        runCatching {
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pending = PendingIntent.getBroadcast(appContext, 0, intent, flags)
            usbManager.requestPermission(device, pending)
        }
    }

    override suspend fun disconnect() {
        lifecycleMutex.withLock {
            closing.set(true)
            withContext(dispatcher) {
                val manager = ioManager
                ioManager = null
                runCatching { manager?.stop() }

                val executor = ioExecutor
                ioExecutor = null
                executor?.shutdownNow()

                val port = usbPort
                usbPort = null
                runCatching { port?.close() }

                val conn = usbConnection
                usbConnection = null
                runCatching { conn?.close() }
            }
            _state.value = TransportState.DISCONNECTED
        }
    }

    override suspend fun send(bytes: ByteArray): Boolean {
        val port = usbPort ?: return false
        if (_state.value != TransportState.CONNECTED || closing.get()) return false
        return writeMutex.withLock {
            withContext(dispatcher) {
                try {
                    port.write(bytes, writeTimeoutMs)
                    true
                } catch (_: IOException) {
                    if (!closing.get()) {
                        _state.value = TransportState.ERROR
                    }
                    false
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }

    companion object {
        const val ACTION_USB_PERMISSION = "eu.w0x7ce.nodedeck.USB_PERMISSION"
    }
}
