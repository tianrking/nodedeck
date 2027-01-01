package eu.w0x7ce.nodedeck.hardware

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class TransportType(val wireTag: String) {
    USB_SERIAL("usb"),
    BLE_NUS("ble"),
    WIFI_TCP("tcp"),
    WIFI_UDP("udp"),
    LOOPBACK("loopback"),
}

enum class TransportState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

/**
 * Abstract byte-stream / datagram transport connecting NodeDeck to an MCU or robot controller.
 * Implementations are pure JVM (compatible with Android & desktop) except platform-specific
 * USB OTG / BLE GATT adapters implemented in `:app`.
 */
interface HardwareTransport {
    val type: TransportType
    val state: StateFlow<TransportState>
    val label: String
    val incoming: SharedFlow<ByteArray>

    suspend fun connect()
    suspend fun disconnect()
    suspend fun send(bytes: ByteArray): Boolean
}

/**
 * Pure-JVM TCP client transport with background auto-read loop and clean disconnect.
 */
class WifiTcpTransport(
    val host: String,
    val port: Int,
    private val connectTimeoutMs: Int = 5_000,
    private val readBufferSize: Int = 4096,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HardwareTransport {

    override val type: TransportType = TransportType.WIFI_TCP
    override val label: String = "TCP $host:$port"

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
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val closing = AtomicBoolean(false)

    @Volatile
    private var socket: Socket? = null
    @Volatile
    var lastError: String? = null
        private set
    private var readJob: Job? = null

    override suspend fun connect() {
        lifecycleMutex.withLock {
            if (_state.value == TransportState.CONNECTED || _state.value == TransportState.CONNECTING) {
                return
            }
            closing.set(false)
            lastError = null
            _state.value = TransportState.CONNECTING
            try {
                val targetAddress = InetSocketAddress(host, port)
                val sock = withContext(dispatcher) {
                    Socket(java.net.Proxy.NO_PROXY).apply {
                        connect(targetAddress, connectTimeoutMs)
                        tcpNoDelay = true
                        keepAlive = true
                    }
                }
                socket = sock
                _state.value = TransportState.CONNECTED
                readJob = scope.launch {
                    readLoop(sock)
                }
            } catch (ce: CancellationException) {
                _state.value = TransportState.DISCONNECTED
                throw ce
            } catch (e: IOException) {
                lastError = "${e::class.java.simpleName}: ${e.message}"
                closeSocketQuietly()
                _state.value = TransportState.ERROR
            }
        }
    }

    private fun readLoop(sock: Socket) {
        val buf = ByteArray(readBufferSize)
        try {
            val input = sock.getInputStream()
            while (scope.isActive && !closing.get() && !sock.isClosed) {
                val n = input.read(buf)
                if (n < 0) {
                    break
                }
                if (n > 0) {
                    _incoming.tryEmit(buf.copyOf(n))
                }
            }
            if (!closing.get()) {
                _state.value = TransportState.DISCONNECTED
            }
        } catch (_: IOException) {
            if (!closing.get()) {
                _state.value = TransportState.ERROR
            }
        } finally {
            try {
                sock.close()
            } catch (_: IOException) {
                // Ignore close errors.
            }
        }
    }

    override suspend fun disconnect() {
        lifecycleMutex.withLock {
            closing.set(true)
            closeSocketQuietly()
            val job = readJob
            readJob = null
            if (job != null) {
                try {
                    job.cancelAndJoin()
                } catch (_: CancellationException) {
                    // Ignore cancellation during cleanup.
                }
            }
            _state.value = TransportState.DISCONNECTED
        }
    }

    override suspend fun send(bytes: ByteArray): Boolean {
        val sock = socket ?: return false
        if (_state.value != TransportState.CONNECTED || sock.isClosed) return false
        return writeMutex.withLock {
            withContext(dispatcher) {
                try {
                    val out = sock.getOutputStream()
                    out.write(bytes)
                    out.flush()
                    true
                } catch (_: IOException) {
                    if (!closing.get()) {
                        _state.value = TransportState.ERROR
                    }
                    false
                }
            }
        }
    }

    private fun closeSocketQuietly() {
        val s = socket
        socket = null
        if (s != null) {
            try {
                s.close()
            } catch (_: IOException) {
                // Ignore close errors.
            }
        }
    }
}

/**
 * Pure-JVM UDP datagram transport for low-latency Wi-Fi links (ESP32 / companion SBC).
 * Pass [localPort] = 0 to bind an ephemeral local port; inspect [boundLocalPort] after [connect].
 */
class WifiUdpTransport(
    val remoteHost: String,
    val remotePort: Int,
    val localPort: Int = 0,
    private val readBufferSize: Int = 4096,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HardwareTransport {

    override val type: TransportType = TransportType.WIFI_UDP
    override val label: String = "UDP $remoteHost:$remotePort"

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
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val closing = AtomicBoolean(false)

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var remoteAddress: InetAddress? = null
    private var readJob: Job? = null

    /** Actual local UDP port bound by the socket (useful when [localPort] == 0). */
    val boundLocalPort: Int
        get() = socket?.localPort ?: localPort

    override suspend fun connect() {
        lifecycleMutex.withLock {
            if (_state.value == TransportState.CONNECTED || _state.value == TransportState.CONNECTING) {
                return
            }
            closing.set(false)
            _state.value = TransportState.CONNECTING
            try {
                val (ds, addr) = withContext(dispatcher) {
                    val resolved = InetAddress.getByName(remoteHost)
                    val bound = DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(localPort))
                    }
                    bound to resolved
                }
                socket = ds
                remoteAddress = addr
                _state.value = TransportState.CONNECTED
                readJob = scope.launch {
                    readLoop(ds)
                }
            } catch (ce: CancellationException) {
                _state.value = TransportState.DISCONNECTED
                throw ce
            } catch (_: IOException) {
                closeSocketQuietly()
                _state.value = TransportState.ERROR
            }
        }
    }

    private fun readLoop(ds: DatagramSocket) {
        val buf = ByteArray(readBufferSize)
        val packet = DatagramPacket(buf, buf.size)
        try {
            while (scope.isActive && !closing.get() && !ds.isClosed) {
                packet.length = buf.size
                ds.receive(packet)
                val len = packet.length
                if (len > 0) {
                    _incoming.tryEmit(buf.copyOfRange(packet.offset, packet.offset + len))
                }
            }
            if (!closing.get()) {
                _state.value = TransportState.DISCONNECTED
            }
        } catch (_: SocketException) {
            if (!closing.get()) {
                _state.value = TransportState.ERROR
            }
        } catch (_: IOException) {
            if (!closing.get()) {
                _state.value = TransportState.ERROR
            }
        } finally {
            if (!ds.isClosed) {
                ds.close()
            }
        }
    }

    override suspend fun disconnect() {
        lifecycleMutex.withLock {
            closing.set(true)
            closeSocketQuietly()
            val job = readJob
            readJob = null
            if (job != null) {
                try {
                    job.cancelAndJoin()
                } catch (_: CancellationException) {
                    // Ignore cancellation during cleanup.
                }
            }
            remoteAddress = null
            _state.value = TransportState.DISCONNECTED
        }
    }

    override suspend fun send(bytes: ByteArray): Boolean {
        val ds = socket ?: return false
        val addr = remoteAddress ?: return false
        if (_state.value != TransportState.CONNECTED || ds.isClosed) return false
        return writeMutex.withLock {
            withContext(dispatcher) {
                try {
                    val packet = DatagramPacket(bytes, bytes.size, addr, remotePort)
                    ds.send(packet)
                    true
                } catch (_: IOException) {
                    if (!closing.get()) {
                        _state.value = TransportState.ERROR
                    }
                    false
                }
            }
        }
    }

    private fun closeSocketQuietly() {
        val ds = socket
        socket = null
        if (ds != null && !ds.isClosed) {
            ds.close()
        }
    }
}

/**
 * In-memory loopback transport for unit tests and offline dry-run debugging.
 * When [echoToIncoming] is true, every transmitted payload is echoed back into [incoming].
 */
class LoopbackTransport(
    override val label: String = "Loopback",
    private val echoToIncoming: Boolean = true,
    private val onSend: ((ByteArray) -> Unit)? = null,
) : HardwareTransport {

    override val type: TransportType = TransportType.LOOPBACK

    private val _state = MutableStateFlow(TransportState.DISCONNECTED)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    private val _incoming = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val incoming: SharedFlow<ByteArray> = _incoming.asSharedFlow()

    private val _sentHistory = CopyOnWriteArrayList<ByteArray>()
    val sentHistory: List<ByteArray>
        get() = _sentHistory.toList()

    fun clearHistory() {
        _sentHistory.clear()
    }

    override suspend fun connect() {
        _state.value = TransportState.CONNECTED
    }

    override suspend fun disconnect() {
        _state.value = TransportState.DISCONNECTED
    }

    override suspend fun send(bytes: ByteArray): Boolean {
        if (_state.value != TransportState.CONNECTED) return false
        val copy = bytes.copyOf()
        _sentHistory.add(copy)
        onSend?.invoke(copy)
        if (echoToIncoming) {
            _incoming.tryEmit(copy.copyOf())
        }
        return true
    }

    /** Injects synthetic inbound bytes (e.g. simulated MCU telemetry) into [incoming]. */
    fun injectIncoming(bytes: ByteArray): Boolean {
        if (_state.value != TransportState.CONNECTED) return false
        return _incoming.tryEmit(bytes.copyOf())
    }
}
