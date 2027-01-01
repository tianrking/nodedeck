package eu.w0x7ce.nodedeck.mavlink

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.bus.ProtocolAdapter
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.ImuFusedMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.model.TrackingState
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class MavlinkTransportMode {
    /** Sends MAVLink v2 UDP datagrams to remoteHost:remotePort and listens on localUdpPort. */
    UDP,

    /** Connects as a TCP client to SITL / companion bridge at remoteHost:remotePort. */
    TCP,

    /** Pluggable byte callback transport (for USB-OTG Serial, BLE UART, or in-memory bridging). */
    CALLBACK,
}

data class MavlinkConfig(
    val transportMode: MavlinkTransportMode = MavlinkTransportMode.UDP,
    val remoteHost: String = "127.0.0.1",
    val remotePort: Int = 14550,
    val localUdpPort: Int = 14540,
    val systemId: Int = 1,
    val componentId: Int = MavlinkConstants.MAV_COMP_ID_ONBOARD_COMPUTER,
    val targetSystemId: Int = 1,
    val targetComponentId: Int = MavlinkConstants.MAV_COMP_ID_AUTOPILOT1,
    val imuMaxHz: Double = 50.0,
    val attitudeMaxHz: Double = 50.0,
    val odomMaxHz: Double = 30.0,
    val heartbeatIntervalMs: Long = 1000L,
    val maxLinearSpeedMps: Double = 2.0,
    val maxAngularSpeedRadPerSec: Double = 2.0,
    val tcpReconnectDelayMs: Long = 1500L,
)

/**
 * NodeDeck [ProtocolAdapter] bridging [NodeBus] topics to/from MAVLink v2 over UDP, TCP, or pluggable callbacks.
 */
class MavlinkAdapter(
    private val nodeBus: NodeBus,
    val config: MavlinkConfig = MavlinkConfig(),
    private val onTxBytes: ((ByteArray) -> Unit)? = null,
    private val onInboundMessage: ((MavlinkFrame, MavlinkMessage?) -> Unit)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : ProtocolAdapter {

    override val name: String = "mavlink-v2"

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val seqCounter = AtomicInteger(0)
    private val _txPackets = AtomicLong(0L)
    private val _rxPackets = AtomicLong(0L)
    val txPacketCount: Long get() = _txPackets.get()
    val rxPacketCount: Long get() = _rxPackets.get()
    val crcErrorCount: Long get() = synchronized(rxLock) { parser.crcErrors }

    @Volatile
    var boundLocalUdpPort: Int = -1
        private set

    private val txLock = Any()
    private val rxLock = Any()
    private val parser = MavlinkV2Parser()

    private var heartbeatJob: Job? = null
    private var transportRxJob: Job? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    @Volatile
    private var udpRemoteAddress: InetAddress? = null

    @Volatile
    private var tcpSocket: Socket? = null

    @Volatile
    private var tcpOutputStream: OutputStream? = null

    private val lastImuRawNs = AtomicLong(Long.MIN_VALUE)
    private val lastAttitudeNs = AtomicLong(Long.MIN_VALUE)
    private val lastOdomNs = AtomicLong(Long.MIN_VALUE)
    private val odomResetCounter = AtomicInteger(0)
    @Volatile
    private var lastOdomTrackingLost: Boolean = false

    override fun start() {
        if (!_isRunning.compareAndSet(false, true)) return

        synchronized(rxLock) {
            parser.reset()
        }

        when (config.transportMode) {
            MavlinkTransportMode.UDP -> startUdp()
            MavlinkTransportMode.TCP -> startTcp()
            MavlinkTransportMode.CALLBACK -> Unit
        }

        if (config.heartbeatIntervalMs > 0L) {
            heartbeatJob = scope.launch(Dispatchers.IO) {
                while (isActive && _isRunning.value) {
                    sendHeartbeat()
                    delay(config.heartbeatIntervalMs)
                }
            }
        }
    }

    override fun stop() {
        if (!_isRunning.compareAndSet(true, false)) return

        heartbeatJob?.cancel()
        heartbeatJob = null
        transportRxJob?.cancel()
        transportRxJob = null

        synchronized(txLock) {
            try {
                udpSocket?.close()
            } catch (_: Exception) {
            }
            udpSocket = null
            boundLocalUdpPort = -1

            try {
                tcpOutputStream?.close()
            } catch (_: Exception) {
            }
            tcpOutputStream = null
            try {
                tcpSocket?.close()
            } catch (_: Exception) {
            }
            tcpSocket = null
        }
    }

    override suspend fun onEnvelope(envelope: NodeEnvelope) {
        if (!_isRunning.value) return

        when (envelope.topic) {
            TopicCatalog.IMU_RAW -> handleImuRaw(envelope)
            TopicCatalog.IMU_FUSED -> handleImuFused(envelope)
            TopicCatalog.ARCORE_ODOM -> handleOdom(envelope)
            TopicCatalog.CMD_VEL -> handleCmdVel(envelope)
        }
    }

    /**
     * Feeds raw inbound MAVLink v2 bytes from USB-OTG serial, BLE, UDP, or TCP into the streaming parser.
     * Parsed control/safety commands are dispatched directly to [nodeBus].
     */
    fun feedRxBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<MavlinkFrame> {
        val frames = synchronized(rxLock) {
            parser.feed(bytes, offset, length)
        }
        for (frame in frames) {
            _rxPackets.incrementAndGet()
            val message = MavlinkV2Codec.decode(frame)
            onInboundMessage?.invoke(frame, message)
            if (message != null) {
                handleInboundMessage(message)
            }
        }
        return frames
    }

    /** Encodes and transmits a [MavlinkMessage] over the active transport. */
    fun sendMessage(message: MavlinkMessage): ByteArray {
        val seq = seqCounter.getAndIncrement() and 0xFF
        val packet = MavlinkV2Codec.encode(
            message = message,
            seq = seq,
            sysId = config.systemId,
            compId = config.componentId,
        )
        sendRawPacket(packet)
        return packet
    }

    fun sendHeartbeat(): ByteArray = sendMessage(
        MavlinkHeartbeat(
            customMode = 0L,
            type = MavlinkConstants.MAV_TYPE_ONBOARD_CONTROLLER,
            autopilot = MavlinkConstants.MAV_AUTOPILOT_INVALID,
            baseMode = 0,
            systemStatus = MavlinkConstants.MAV_STATE_ACTIVE,
            mavlinkVersion = MavlinkConstants.PROTOCOL_VERSION,
        ),
    )

    private suspend fun handleImuRaw(envelope: NodeEnvelope) {
        if (!allowByRateLimit(lastImuRawNs, envelope.publishTimeNs, config.imuMaxHz)) return
        val msg = decodeAs<ImuRawMsg>(envelope) ?: return
        val accelFrd = MavlinkCoordinates.fluToFrd(msg.accel)
        val gyroFrd = MavlinkCoordinates.fluToFrd(msg.gyro)
        val mav = MavlinkHighresImu(
            timeUsec = toUsec(envelope.publishTimeNs),
            xacc = accelFrd.x.toFloat(),
            yacc = accelFrd.y.toFloat(),
            zacc = accelFrd.z.toFloat(),
            xgyro = gyroFrd.x.toFloat(),
            ygyro = gyroFrd.y.toFloat(),
            zgyro = gyroFrd.z.toFloat(),
            fieldsUpdated = MavlinkConstants.HIGHRES_IMU_FIELDS_ACCEL_GYRO,
        )
        transmitAsync(mav)
    }

    private suspend fun handleImuFused(envelope: NodeEnvelope) {
        if (!allowByRateLimit(lastAttitudeNs, envelope.publishTimeNs, config.attitudeMaxHz)) return
        val msg = decodeAs<ImuFusedMsg>(envelope) ?: return
        val quatFrd = MavlinkCoordinates.fluQuatToFrd(msg.orientation)
        val rpyFrd = quatFrd.toEulerRpy()
        val omegaFrd = MavlinkCoordinates.fluToFrd(msg.angular_velocity)
        val mav = MavlinkAttitude(
            timeBootMs = toBootMs(envelope.publishTimeNs),
            roll = rpyFrd.x.toFloat(),
            pitch = rpyFrd.y.toFloat(),
            yaw = rpyFrd.z.toFloat(),
            rollspeed = omegaFrd.x.toFloat(),
            pitchspeed = omegaFrd.y.toFloat(),
            yawspeed = omegaFrd.z.toFloat(),
        )
        transmitAsync(mav)
    }

    private suspend fun handleOdom(envelope: NodeEnvelope) {
        val msg = decodeAs<OdometryMsg>(envelope) ?: return
        if (msg.tracking_state != TrackingState.TRACKING) {
            lastOdomTrackingLost = true
            return
        }
        if (!allowByRateLimit(lastOdomNs, envelope.publishTimeNs, config.odomMaxHz)) return

        if (lastOdomTrackingLost) {
            odomResetCounter.incrementAndGet()
            lastOdomTrackingLost = false
        }

        val timeUsec = toUsec(envelope.publishTimeNs)
        val posFrd = MavlinkCoordinates.fluToFrd(msg.pose.position)
        val quatFrd = MavlinkCoordinates.fluQuatToFrd(msg.pose.orientation)
        val rpyFrd = quatFrd.toEulerRpy()
        val linVelFrd = MavlinkCoordinates.fluToFrd(msg.linear_velocity)
        val angVelFrd = MavlinkCoordinates.fluToFrd(msg.angular_velocity)

        val vpe = MavlinkVisionPositionEstimate(
            usec = timeUsec,
            x = posFrd.x.toFloat(),
            y = posFrd.y.toFloat(),
            z = posFrd.z.toFloat(),
            roll = rpyFrd.x.toFloat(),
            pitch = rpyFrd.y.toFloat(),
            yaw = rpyFrd.z.toFloat(),
        )
        val odom = MavlinkOdometry(
            timeUsec = timeUsec,
            x = posFrd.x.toFloat(),
            y = posFrd.y.toFloat(),
            z = posFrd.z.toFloat(),
            q = MavlinkCoordinates.toMavlinkQuatArray(quatFrd),
            vx = linVelFrd.x.toFloat(),
            vy = linVelFrd.y.toFloat(),
            vz = linVelFrd.z.toFloat(),
            rollspeed = angVelFrd.x.toFloat(),
            pitchspeed = angVelFrd.y.toFloat(),
            yawspeed = angVelFrd.z.toFloat(),
            frameId = MavlinkConstants.MAV_FRAME_LOCAL_FRD,
            childFrameId = MavlinkConstants.MAV_FRAME_BODY_FRD,
            resetCounter = odomResetCounter.get() and 0xFF,
            estimatorType = MavlinkConstants.MAV_ESTIMATOR_TYPE_VIO,
        )
        transmitAsync(vpe)
        transmitAsync(odom)
    }

    private suspend fun handleCmdVel(envelope: NodeEnvelope) {
        val msg = decodeAs<CmdVelMsg>(envelope) ?: return
        // Prevent echoing inbound MAVLink commands back over MAVLink
        if (msg.source.startsWith("mavlink")) return

        val mav = MavlinkSetPositionTargetLocalNed(
            timeBootMs = toBootMs(envelope.publishTimeNs),
            vx = msg.linear_x.toFloat(),
            vy = (-msg.linear_y).toFloat(), // REP-103 +Y left -> MAVLink FRD +Y right
            vz = 0f,
            yawRate = (-msg.angular_z).toFloat(), // REP-103 +Z CCW -> MAVLink FRD +Z CW
            typeMask = MavlinkConstants.POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY,
            targetSystem = config.targetSystemId,
            targetComponent = config.targetComponentId,
            coordinateFrame = MavlinkConstants.MAV_FRAME_BODY_NED,
        )
        transmitAsync(mav)
    }

    private fun handleInboundMessage(message: MavlinkMessage) {
        when (message) {
            is MavlinkManualControl -> {
                val now = TimeSyncClock.toFoxgloveTime(nodeBus.clock.nowBoottimeNs())
                val linearX = if (message.x == Short.MAX_VALUE) {
                    0.0
                } else {
                    (message.x.toInt().coerceIn(-1000, 1000) / 1000.0) * config.maxLinearSpeedMps
                }
                val linearY = if (message.y == Short.MAX_VALUE) {
                    0.0
                } else {
                    -(message.y.toInt().coerceIn(-1000, 1000) / 1000.0) * config.maxLinearSpeedMps
                }
                val angularZ = if (message.r == Short.MAX_VALUE) {
                    0.0
                } else {
                    -(message.r.toInt().coerceIn(-1000, 1000) / 1000.0) * config.maxAngularSpeedRadPerSec
                }
                nodeBus.emitInboundCmdVel(
                    CmdVelMsg(
                        timestamp = now,
                        linear_x = linearX,
                        linear_y = linearY,
                        angular_z = angularZ,
                        source = "mavlink_manual",
                    ),
                )
            }

            is MavlinkSetPositionTargetLocalNed -> {
                val vxIgnored = (message.typeMask and MavlinkConstants.POSITION_TARGET_TYPEMASK_VX_IGNORE) != 0
                val vyIgnored = (message.typeMask and MavlinkConstants.POSITION_TARGET_TYPEMASK_VY_IGNORE) != 0
                val yawRateIgnored = (message.typeMask and MavlinkConstants.POSITION_TARGET_TYPEMASK_YAW_RATE_IGNORE) != 0
                if (!vxIgnored || !vyIgnored || !yawRateIgnored) {
                    val now = TimeSyncClock.toFoxgloveTime(nodeBus.clock.nowBoottimeNs())
                    nodeBus.emitInboundCmdVel(
                        CmdVelMsg(
                            timestamp = now,
                            linear_x = if (vxIgnored) 0.0 else message.vx.toDouble(),
                            linear_y = if (vyIgnored) 0.0 else -message.vy.toDouble(),
                            angular_z = if (yawRateIgnored) 0.0 else -message.yawRate.toDouble(),
                            source = "mavlink_target",
                        ),
                    )
                }
            }

            is MavlinkCommandLong -> {
                val isDisarm = message.command == MavlinkConstants.MAV_CMD_COMPONENT_ARM_DISARM &&
                    message.param1 == 0f
                val isFlightTermination = message.command == MavlinkConstants.MAV_CMD_DO_FLIGHTTERMINATION &&
                    message.param1 >= 0.5f
                if (isDisarm || isFlightTermination) {
                    nodeBus.setEstop(true)
                }
            }

            else -> Unit
        }
    }

    private suspend fun transmitAsync(message: MavlinkMessage) {
        if (config.transportMode == MavlinkTransportMode.CALLBACK) {
            sendMessage(message)
        } else {
            withContext(Dispatchers.IO) {
                sendMessage(message)
            }
        }
    }

    private fun sendRawPacket(packet: ByteArray) {
        if (!_isRunning.value) return
        when (config.transportMode) {
            MavlinkTransportMode.CALLBACK -> {
                onTxBytes?.invoke(packet)
                _txPackets.incrementAndGet()
            }

            MavlinkTransportMode.UDP -> {
                val sock = udpSocket ?: return
                val addr = udpRemoteAddress ?: return
                try {
                    val dgram = DatagramPacket(packet, packet.size, addr, config.remotePort)
                    synchronized(txLock) {
                        if (!sock.isClosed) {
                            sock.send(dgram)
                            _txPackets.incrementAndGet()
                        }
                    }
                } catch (_: IOException) {
                    // Best-effort UDP send; ignore transient network/shutdown errors
                }
            }

            MavlinkTransportMode.TCP -> {
                synchronized(txLock) {
                    val out = tcpOutputStream ?: return
                    try {
                        out.write(packet)
                        out.flush()
                        _txPackets.incrementAndGet()
                    } catch (_: IOException) {
                        try {
                            tcpSocket?.close()
                        } catch (_: Exception) {
                        }
                        tcpOutputStream = null
                        tcpSocket = null
                    }
                }
            }
        }
    }

    private fun startUdp() {
        val sock = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(config.localUdpPort))
        }
        udpSocket = sock
        boundLocalUdpPort = sock.localPort
        udpRemoteAddress = InetAddress.getByName(config.remoteHost)

        transportRxJob = scope.launch(Dispatchers.IO) {
            val rxBuf = ByteArray(2048)
            val dgram = DatagramPacket(rxBuf, rxBuf.size)
            while (isActive && _isRunning.value && !sock.isClosed) {
                try {
                    dgram.length = rxBuf.size
                    sock.receive(dgram)
                    if (dgram.length > 0) {
                        feedRxBytes(rxBuf, 0, dgram.length)
                    }
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (!_isRunning.value || sock.isClosed) break
                }
            }
        }
    }

    private fun startTcp() {
        transportRxJob = scope.launch(Dispatchers.IO) {
            val rxBuf = ByteArray(2048)
            while (isActive && _isRunning.value) {
                var sock: Socket? = null
                try {
                    sock = Socket()
                    sock.tcpNoDelay = true
                    sock.connect(InetSocketAddress(config.remoteHost, config.remotePort), 3000)
                    synchronized(txLock) {
                        tcpSocket = sock
                        tcpOutputStream = sock.getOutputStream()
                    }
                    val input = sock.getInputStream()
                    while (isActive && _isRunning.value && !sock.isClosed) {
                        val read = input.read(rxBuf)
                        if (read < 0) break
                        if (read > 0) {
                            feedRxBytes(rxBuf, 0, read)
                        }
                    }
                } catch (_: IOException) {
                    // Retry connection until stopped
                } finally {
                    synchronized(txLock) {
                        if (tcpSocket === sock) {
                            tcpOutputStream = null
                            tcpSocket = null
                        }
                    }
                    try {
                        sock?.close()
                    } catch (_: Exception) {
                    }
                }
                if (_isRunning.value && config.tcpReconnectDelayMs > 0L) {
                    delay(config.tcpReconnectDelayMs)
                }
            }
        }
    }

    private inline fun <reified T> decodeAs(envelope: NodeEnvelope): T? {
        val decoded = envelope.decoded
        if (decoded is T) return decoded
        return try {
            nodeBus.json.decodeFromString<T>(envelope.payload.decodeToString())
        } catch (_: Exception) {
            null
        }
    }

    private fun allowByRateLimit(lastNsRef: AtomicLong, nowNs: Long, maxHz: Double): Boolean {
        if (maxHz <= 0.0) return true
        val minIntervalNs = (1_000_000_000.0 / maxHz).toLong()
        while (true) {
            val prev = lastNsRef.get()
            if (prev != Long.MIN_VALUE && (nowNs - prev) in 0 until minIntervalNs) {
                return false
            }
            if (lastNsRef.compareAndSet(prev, nowNs)) {
                return true
            }
        }
    }

    private fun toUsec(timeNs: Long): Long = if (timeNs >= 0L) timeNs / 1_000L else 0L

    private fun toBootMs(timeNs: Long): Long = if (timeNs >= 0L) (timeNs / 1_000_000L) and 0xFFFF_FFFFL else 0L
}
