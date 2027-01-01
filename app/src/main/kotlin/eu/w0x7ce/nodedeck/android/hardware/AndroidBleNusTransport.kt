package eu.w0x7ce.nodedeck.android.hardware

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import eu.w0x7ce.nodedeck.hardware.HardwareTransport
import eu.w0x7ce.nodedeck.hardware.TransportState
import eu.w0x7ce.nodedeck.hardware.TransportType
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android BLE Nordic UART Service (NUS) [HardwareTransport].
 *
 * Connects to a BLE peripheral exposing:
 * - Service UUID: `6E400001-B5A3-F393-E0A9-E50E24DCCA9E`
 * - RX Write Characteristic: `6E400002-B5A3-F393-E0A9-E50E24DCCA9E`
 * - TX Notify Characteristic: `6E400003-B5A3-F393-E0A9-E50E24DCCA9E`
 */
class AndroidBleNusTransport(
    private val context: Context,
    val deviceAddress: String,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HardwareTransport {

    private val appContext = context.applicationContext

    override val type: TransportType = TransportType.BLE_NUS

    @Volatile
    private var resolvedLabel: String = if (deviceAddress.isNotBlank()) {
        "BLE NUS ($deviceAddress)"
    } else {
        "BLE NUS (No Address)"
    }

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

    @Volatile private var bluetoothGatt: BluetoothGatt? = null
    @Volatile private var rxCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var txCharacteristic: BluetoothGattCharacteristic? = null
    @Volatile private var maxPayloadBytes: Int = DEFAULT_MTU_PAYLOAD
    @Volatile private var pendingWriteResult: CompletableDeferred<Boolean>? = null

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                closeGattQuietly(gatt)
                if (!closing.get()) {
                    resolvedLabel = "BLE Error (status=$status)"
                    _state.value = TransportState.ERROR
                }
                return
            }

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (!hasBluetoothConnectPermission()) {
                        closeGattQuietly(gatt)
                        _state.value = TransportState.ERROR
                        return
                    }
                    val mtuRequested = runCatching { gatt.requestMtu(REQUESTED_MTU) }.getOrDefault(false)
                    if (!mtuRequested) {
                        runCatching { gatt.discoverServices() }
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    closeGattQuietly(gatt)
                    pendingWriteResult?.complete(false)
                    _state.value = if (closing.get()) {
                        TransportState.DISCONNECTED
                    } else {
                        TransportState.ERROR
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                maxPayloadBytes = (mtu - 3).coerceIn(DEFAULT_MTU_PAYLOAD, MAX_MTU_PAYLOAD)
            }
            if (hasBluetoothConnectPermission()) {
                runCatching { gatt.discoverServices() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || !hasBluetoothConnectPermission()) {
                resolvedLabel = "BLE Service Discovery Failed"
                _state.value = TransportState.ERROR
                return
            }

            val service = gatt.getService(NUS_SERVICE_UUID)
            if (service == null) {
                resolvedLabel = "BLE Missing NUS Service"
                _state.value = TransportState.ERROR
                return
            }

            val rx = service.getCharacteristic(NUS_RX_CHAR_UUID)
            val tx = service.getCharacteristic(NUS_TX_CHAR_UUID)
            if (rx == null || tx == null) {
                resolvedLabel = "BLE Missing NUS RX/TX"
                _state.value = TransportState.ERROR
                return
            }

            rxCharacteristic = rx
            txCharacteristic = tx

            enableTxNotifications(gatt, tx)
            val name = runCatching { gatt.device?.name }.getOrNull()
            resolvedLabel = if (!name.isNullOrBlank()) {
                "BLE $name ($deviceAddress)"
            } else {
                "BLE NUS ($deviceAddress)"
            }
            _state.value = TransportState.CONNECTED
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (characteristic.uuid == NUS_TX_CHAR_UUID && value.isNotEmpty()) {
                _incoming.tryEmit(value.copyOf())
            }
        }

        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                characteristic.uuid == NUS_TX_CHAR_UUID
            ) {
                val value = characteristic.value
                if (value != null && value.isNotEmpty()) {
                    _incoming.tryEmit(value.copyOf())
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            pendingWriteResult?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    override suspend fun connect() {
        lifecycleMutex.withLock {
            if (_state.value == TransportState.CONNECTED || _state.value == TransportState.CONNECTING) {
                return
            }
            closing.set(false)

            if (!hasBluetoothConnectPermission()) {
                resolvedLabel = "BLE Permission Required"
                _state.value = TransportState.ERROR
                return
            }

            val normalizedAddr = deviceAddress.trim().uppercase()
            if (normalizedAddr.isBlank()) {
                resolvedLabel = "BLE Address Empty"
                _state.value = TransportState.ERROR
                return
            }

            val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btManager?.adapter
            if (adapter == null || !adapter.isEnabled) {
                resolvedLabel = "Bluetooth Disabled"
                _state.value = TransportState.ERROR
                return
            }

            val device = runCatching { adapter.getRemoteDevice(normalizedAddr) }.getOrNull()
            if (device == null) {
                resolvedLabel = "Invalid BLE MAC ($normalizedAddr)"
                _state.value = TransportState.ERROR
                return
            }

            _state.value = TransportState.CONNECTING
            resolvedLabel = "BLE Connecting ($normalizedAddr)"
            connectGatt(device)
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectGatt(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) {
            _state.value = TransportState.ERROR
            return
        }
        val gatt = runCatching {
            device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (gatt == null) {
            resolvedLabel = "BLE GATT Init Failed"
            _state.value = TransportState.ERROR
            return
        }
        bluetoothGatt = gatt
    }

    override suspend fun disconnect() {
        lifecycleMutex.withLock {
            closing.set(true)
            pendingWriteResult?.complete(false)
            pendingWriteResult = null

            val gatt = bluetoothGatt
            bluetoothGatt = null
            rxCharacteristic = null
            txCharacteristic = null

            if (gatt != null) {
                closeGattQuietly(gatt)
            }
            _state.value = TransportState.DISCONNECTED
        }
    }

    override suspend fun send(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        if (_state.value != TransportState.CONNECTED || closing.get()) return false
        if (!hasBluetoothConnectPermission()) return false

        val gatt = bluetoothGatt ?: return false
        val rx = rxCharacteristic ?: return false

        return writeMutex.withLock {
            withContext(dispatcher) {
                val chunkSize = maxPayloadBytes.coerceAtLeast(DEFAULT_MTU_PAYLOAD)
                var offset = 0
                while (offset < bytes.size) {
                    if (_state.value != TransportState.CONNECTED || closing.get()) return@withContext false
                    val end = (offset + chunkSize).coerceAtMost(bytes.size)
                    val chunk = bytes.copyOfRange(offset, end)
                    val ok = writeChunk(gatt, rx, chunk)
                    if (!ok) return@withContext false
                    offset = end
                }
                true
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun writeChunk(
        gatt: BluetoothGatt,
        rx: BluetoothGattCharacteristic,
        chunk: ByteArray,
    ): Boolean {
        if (!hasBluetoothConnectPermission()) return false

        val props = rx.properties
        val writeType = if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        val deferred = CompletableDeferred<Boolean>()
        pendingWriteResult = deferred

        val initiated = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(rx, chunk, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                rx.writeType = writeType
                rx.value = chunk
                gatt.writeCharacteristic(rx)
            }
        }.getOrDefault(false)

        if (!initiated) {
            pendingWriteResult = null
            return false
        }

        val result = withTimeoutOrNull(WRITE_TIMEOUT_MS) { deferred.await() } ?: true
        pendingWriteResult = null
        return result
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun enableTxNotifications(gatt: BluetoothGatt, tx: BluetoothGattCharacteristic) {
        if (!hasBluetoothConnectPermission()) return
        runCatching {
            gatt.setCharacteristicNotification(tx, true)
            val cccd = tx.getDescriptor(CCCD_UUID) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                gatt.writeDescriptor(cccd)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattQuietly(gatt: BluetoothGatt) {
        if (bluetoothGatt === gatt) {
            bluetoothGatt = null
            rxCharacteristic = null
            txCharacteristic = null
        }
        if (hasBluetoothConnectPermission()) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    companion object {
        val NUS_SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX_CHAR_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_TX_CHAR_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val REQUESTED_MTU = 247
        private const val DEFAULT_MTU_PAYLOAD = 20
        private const val MAX_MTU_PAYLOAD = 512
        private const val WRITE_TIMEOUT_MS = 1_000L
    }
}
