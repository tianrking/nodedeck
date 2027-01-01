package eu.w0x7ce.nodedeck.hardware

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.JointCommandMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.RobotTelemetryMsg
import eu.w0x7ce.nodedeck.core.model.SerialRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridges [NodeBus] commands (`inboundCmdVel`, `estopActive`, `/joint_commands`) to a hot-swappable
 * [HardwareTransport], enforces [SafetyController] clamping / E-STOP / watchdog timeouts, logs raw
 * wire traffic to `/serial/tx_raw` and `/serial/rx_raw`, and decodes MCU frames back into
 * `/wheel_odom`, `/joint_states`, and `/robot/telemetry`.
 */
class HardwareLinkManager(
    private val bus: NodeBus,
    val safetyController: SafetyController = SafetyController(
        clockNs = { bus.clock.nowBoottimeNs() },
    ),
    initialProtocolMode: WireProtocolMode = WireProtocolMode.JSON_LINES,
    private val watchdogPollIntervalMs: Long = 50L,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val transportMutex = Mutex()
    private val txMutex = Mutex()

    private val _protocolMode = MutableStateFlow(initialProtocolMode)
    val protocolMode: StateFlow<WireProtocolMode> = _protocolMode.asStateFlow()

    private val _activeTransport = MutableStateFlow<HardwareTransport?>(null)
    val activeTransport: StateFlow<HardwareTransport?> = _activeTransport.asStateFlow()

    private val _transportState = MutableStateFlow(TransportState.DISCONNECTED)
    val transportState: StateFlow<TransportState> = _transportState.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val jsonLineParser = JsonLineParser()
    private val binaryFrameParser = BinaryFrameParser()

    private var cmdVelJob: Job? = null
    private var estopJob: Job? = null
    private var jointCmdJob: Job? = null
    private var watchdogJob: Job? = null

    private var rxJob: Job? = null
    private var stateMirrorJob: Job? = null

    fun setProtocolMode(mode: WireProtocolMode) {
        if (_protocolMode.value != mode) {
            _protocolMode.value = mode
            jsonLineParser.reset()
            binaryFrameParser.reset()
        }
    }

    /**
     * Hot-swaps the active transport (USB Serial, BLE NUS, Wi-Fi TCP, Wi-Fi UDP, or Loopback).
     * Cleanly disconnects any previously attached transport before wiring the new one.
     */
    suspend fun attachTransport(
        transport: HardwareTransport,
        autoConnect: Boolean = true,
    ) {
        transportMutex.withLock {
            detachTransportLocked(disconnect = true)

            jsonLineParser.reset()
            binaryFrameParser.reset()
            _activeTransport.value = transport
            _transportState.value = transport.state.value

            stateMirrorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                transport.state.collect { st ->
                    _transportState.value = st
                }
            }

            rxJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                transport.incoming.collect { chunk ->
                    handleIncomingBytes(transport, chunk)
                }
            }

            if (autoConnect) {
                transport.connect()
            }
        }
    }

    suspend fun detachTransport(disconnect: Boolean = true) {
        transportMutex.withLock {
            detachTransportLocked(disconnect = disconnect)
        }
    }

    private suspend fun detachTransportLocked(disconnect: Boolean) {
        val prev = _activeTransport.value
        _activeTransport.value = null

        rxJob?.cancelAndJoin()
        rxJob = null
        stateMirrorJob?.cancelAndJoin()
        stateMirrorJob = null

        if (prev != null && disconnect) {
            prev.disconnect()
        }
        _transportState.value = TransportState.DISCONNECTED
    }

    /**
     * Starts bridging [NodeBus] outbound commands and running the periodic safety watchdog tick.
     */
    fun start() {
        if (_isRunning.value) return
        _isRunning.value = true

        // Sync initial E-STOP state immediately.
        if (bus.estopActive.value) {
            safetyController.triggerEstop(bus.clock.nowBoottimeNs())
        }

        cmdVelJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            bus.inboundCmdVel.collect { cmd ->
                val nowNs = bus.clock.nowBoottimeNs()
                val safeCmd = safetyController.processCommand(cmd, nowNs)
                sendCmdVel(safeCmd, estop = safetyController.estopLatched.value)
            }
        }

        estopJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var initialized = false
            bus.estopActive.collect { active ->
                if (!initialized) {
                    initialized = true
                    if (active) {
                        val stopCmd = safetyController.triggerEstop(bus.clock.nowBoottimeNs())
                        sendCmdVel(stopCmd, estop = true)
                    }
                    return@collect
                }
                if (active) {
                    val stopCmd = safetyController.triggerEstop(bus.clock.nowBoottimeNs())
                    sendCmdVel(stopCmd, estop = true)
                } else {
                    safetyController.clearEstop()
                }
            }
        }

        jointCmdJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            bus.envelopes
                .filter { it.topic == TopicCatalog.JOINT_COMMANDS }
                .collect { env ->
                    if (safetyController.estopLatched.value) return@collect
                    val jointCmd = env.decoded as? JointCommandMsg
                        ?: runCatching {
                            bus.json.decodeFromString(
                                JointCommandMsg.serializer(),
                                env.payload.decodeToString(),
                            )
                        }.getOrNull()
                        ?: return@collect
                    sendJointCommand(jointCmd)
                }
        }

        watchdogJob = scope.launch {
            while (isActive) {
                delay(watchdogPollIntervalMs)
                val stopCmd = safetyController.checkWatchdog(bus.clock.nowBoottimeNs())
                if (stopCmd != null) {
                    sendCmdVel(stopCmd, estop = safetyController.estopLatched.value)
                }
            }
        }
    }

    /**
     * Stops bus bridges, watchdog loop, and disconnects the active transport.
     */
    suspend fun stop() {
        _isRunning.value = false
        listOfNotNull(cmdVelJob, estopJob, jointCmdJob, watchdogJob).forEach { job ->
            try {
                job.cancelAndJoin()
            } catch (_: CancellationException) {
                // Ignore cancellation on shutdown.
            }
        }
        cmdVelJob = null
        estopJob = null
        jointCmdJob = null
        watchdogJob = null
        detachTransport(disconnect = true)
    }

    /**
     * Sends a velocity command through the active transport using the current [protocolMode].
     */
    suspend fun sendCmdVel(cmd: CmdVelMsg, estop: Boolean = safetyController.estopLatched.value): Boolean {
        val bytes = NodeDeckWireCodec.encodeCmdVel(cmd, _protocolMode.value, estop = estop)
        return transmitRaw(bytes)
    }

    /**
     * Sends a joint command through the active transport (JSON-Lines mode).
     */
    suspend fun sendJointCommand(cmd: JointCommandMsg): Boolean {
        if (_protocolMode.value != WireProtocolMode.JSON_LINES) return false
        val bytes = NodeDeckWireCodec.encodeJointCommandJson(cmd)
        return transmitRaw(bytes)
    }

    /**
     * Transmits raw bytes over the active transport and logs them to `/serial/tx_raw`.
     */
    suspend fun transmitRaw(bytes: ByteArray): Boolean {
        val transport = _activeTransport.value ?: return false
        return txMutex.withLock {
            val sent = transport.send(bytes)
            if (sent) {
                val nowNs = bus.clock.nowBoottimeNs()
                publishSerialRaw(
                    topic = TopicCatalog.SERIAL_TX_RAW,
                    direction = "tx",
                    transport = transport.type,
                    bytes = bytes,
                    timestampNs = nowNs,
                )
            }
            sent
        }
    }

    private fun handleIncomingBytes(transport: HardwareTransport, chunk: ByteArray) {
        if (chunk.isEmpty()) return
        val nowNs = bus.clock.nowBoottimeNs()

        publishSerialRaw(
            topic = TopicCatalog.SERIAL_RX_RAW,
            direction = "rx",
            transport = transport.type,
            bytes = chunk,
            timestampNs = nowNs,
        )

        val decodedMessages: List<DecodedWireMessage> = when (_protocolMode.value) {
            WireProtocolMode.JSON_LINES -> jsonLineParser.feed(chunk, nowNs)
            WireProtocolMode.BINARY_CRC16 -> binaryFrameParser
                .feed(chunk)
                .mapNotNull { frame -> NodeDeckWireCodec.decodeBinaryFrame(frame, nowNs) }
        }

        for (decoded in decodedMessages) {
            when (decoded) {
                is DecodedWireMessage.Odometry -> bus.publishJson(
                    topic = TopicCatalog.WHEEL_ODOM,
                    serializer = OdometryMsg.serializer(),
                    message = decoded.msg,
                    publishTimeNs = nowNs,
                )

                is DecodedWireMessage.JointState -> bus.publishJson(
                    topic = TopicCatalog.JOINT_STATES,
                    serializer = JointStateMsg.serializer(),
                    message = decoded.msg,
                    publishTimeNs = nowNs,
                )

                is DecodedWireMessage.Telemetry -> bus.publishJson(
                    topic = TopicCatalog.ROBOT_TELEMETRY,
                    serializer = RobotTelemetryMsg.serializer(),
                    message = decoded.msg,
                    publishTimeNs = nowNs,
                )
            }
        }
    }

    private fun publishSerialRaw(
        topic: String,
        direction: String,
        transport: TransportType,
        bytes: ByteArray,
        timestampNs: Long,
    ) {
        val msg = SerialRawMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(timestampNs),
            direction = direction,
            transport = transport.wireTag,
            hex = bytes.toHexString(),
            text = bytes.toPrintableAscii(),
        )
        bus.publishJson(
            topic = topic,
            serializer = SerialRawMsg.serializer(),
            message = msg,
            publishTimeNs = timestampNs,
        )
    }

    companion object {
        private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

        internal fun ByteArray.toHexString(): String {
            if (isEmpty()) return ""
            val sb = StringBuilder(size * 3 - 1)
            for (i in indices) {
                if (i > 0) sb.append(' ')
                val v = this[i].toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        internal fun ByteArray.toPrintableAscii(): String {
            val sb = StringBuilder(size)
            for (b in this) {
                val c = b.toInt() and 0xFF
                when {
                    c in 0x20..0x7E -> sb.append(c.toChar())
                    c == '\n'.code || c == '\r'.code || c == '\t'.code -> sb.append(c.toChar())
                    else -> sb.append('.')
                }
            }
            return sb.toString()
        }
    }
}
