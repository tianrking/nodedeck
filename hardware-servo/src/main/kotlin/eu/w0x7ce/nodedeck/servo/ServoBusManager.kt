package eu.w0x7ce.nodedeck.servo

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.model.JointCommandMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import eu.w0x7ce.nodedeck.hardware.HardwareTransport
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class ServoProtocolType(val label: String) {
    FEETECH_STS3215("Feetech STS3215 (SCServo)"),
    DYNAMIXEL_P2("Dynamixel Protocol 2.0"),
}

@Serializable
data class ServoStatus(
    val id: Int,
    val name: String,
    val positionRad: Double = 0.0,
    val velocityRadPs: Double = 0.0,
    val effort: Double = 0.0,
    val temperatureC: Float = 0f,
    val voltageV: Float = 0f,
    val torqueEnabled: Boolean = false,
    val online: Boolean = true,
)

/**
 * High-level half-duplex serial bus servo controller bridging Feetech STS3215 / Dynamixel P2
 * directly onto `NodeBus` (`/joint_states` feedback, `/joint_commands` control, and E-STOP torque-off).
 */
class ServoBusManager(
    private val nodeBus: NodeBus,
    @Volatile var protocol: ServoProtocolType = ServoProtocolType.FEETECH_STS3215,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val busMutex = Mutex()
    private val feetechParser = FeetechPacketParser()
    private val dynamixelParser = DynamixelPacketParser()

    private val _servos = MutableStateFlow<List<ServoStatus>>(emptyList())
    val servos: StateFlow<List<ServoStatus>> = _servos.asStateFlow()

    private val _isPolling = MutableStateFlow(false)
    val isPolling: StateFlow<Boolean> = _isPolling.asStateFlow()

    private val statusMap = ConcurrentHashMap<Int, ServoStatus>()
    private val jointNameToId = ConcurrentHashMap<String, Int>()
    private val torqueState = ConcurrentHashMap<Int, Boolean>()

    @Volatile private var transport: HardwareTransport? = null
    @Volatile private var activeIds: List<Int> = emptyList()
    @Volatile private var pendingReply: CompletableDeferred<Any>? = null

    private var rxJob: Job? = null
    private var pollJob: Job? = null
    private var cmdJob: Job? = null
    private var estopJob: Job? = null

    fun attachTransport(newTransport: HardwareTransport) {
        detachTransport()
        transport = newTransport
        feetechParser.reset()
        dynamixelParser.reset()

        rxJob = scope.launch {
            newTransport.incoming.collect { chunk ->
                when (protocol) {
                    ServoProtocolType.FEETECH_STS3215 -> {
                        for (pkt in feetechParser.feed(chunk)) {
                            pendingReply?.complete(pkt)
                        }
                    }
                    ServoProtocolType.DYNAMIXEL_P2 -> {
                        for (pkt in dynamixelParser.feed(chunk)) {
                            pendingReply?.complete(pkt)
                        }
                    }
                }
            }
        }

        cmdJob = scope.launch {
            nodeBus.envelopes.collect { env ->
                if (env.topic == TopicCatalog.JOINT_COMMANDS && !nodeBus.estopActive.value) {
                    val cmd = env.decoded as? JointCommandMsg ?: return@collect
                    val targets = LinkedHashMap<Int, Int>()
                    cmd.joint_names.forEachIndexed { idx, name ->
                        val rad = cmd.target_pos.getOrNull(idx) ?: return@forEachIndexed
                        val id = jointNameToId[name] ?: parseJointId(name) ?: return@forEachIndexed
                        targets[id] = radToTicks(rad)
                    }
                    if (targets.isNotEmpty()) {
                        syncWritePositions(targets)
                    }
                }
            }
        }

        estopJob = scope.launch {
            nodeBus.estopActive.collect { estop ->
                if (estop) {
                    setTorqueAll(false)
                }
            }
        }
    }

    fun detachTransport() {
        stopPolling()
        rxJob?.cancel(); rxJob = null
        cmdJob?.cancel(); cmdJob = null
        estopJob?.cancel(); estopJob = null
        pendingReply?.cancel(); pendingReply = null
        transport = null
    }

    suspend fun scanBus(idRange: IntRange = 1..12, timeoutMsPerId: Long = 35L): List<Int> {
        val tx = transport ?: return emptyList()
        val found = ArrayList<Int>()
        for (id in idRange) {
            val pingFrame = when (protocol) {
                ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.ping(id)
                ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.ping(id)
            }
            val reply = transact(tx, pingFrame, timeoutMsPerId)
            val matched = when (reply) {
                is FeetechSts3215Protocol.Packet -> reply.id == id
                is DynamixelProtocol2.Packet -> reply.id == id
                else -> false
            }
            if (matched) {
                found.add(id)
                val name = "joint_$id"
                jointNameToId[name] = id
                statusMap.putIfAbsent(id, ServoStatus(id = id, name = name, online = true))
            }
        }
        activeIds = found
        publishStatusList()
        return found
    }

    fun startPolling(ids: List<Int> = activeIds, pollHz: Int = 50) {
        stopPolling()
        if (ids.isEmpty()) return
        activeIds = ids
        ids.forEach { id -> jointNameToId.putIfAbsent("joint_$id", id) }
        _isPolling.value = true

        val intervalMs = (1000L / pollHz.coerceIn(1, 200)).coerceAtLeast(5L)
        pollJob = scope.launch {
            while (isActive) {
                val loopStart = System.currentTimeMillis()
                val tx = transport
                if (tx != null) {
                    val names = ArrayList<String>(ids.size)
                    val positions = ArrayList<Double>(ids.size)
                    val velocities = ArrayList<Double>(ids.size)
                    val efforts = ArrayList<Double>(ids.size)
                    val temps = ArrayList<Float>(ids.size)

                    for (id in ids) {
                        val readFrame = when (protocol) {
                            ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.readTelemetryBlock(id)
                            ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.readTelemetryBlock(id)
                        }
                        val reply = transact(tx, readFrame, timeoutMs = 25L)
                        val name = "joint_$id"
                        val updated = when (protocol) {
                            ServoProtocolType.FEETECH_STS3215 -> {
                                val t = (reply as? FeetechSts3215Protocol.Packet)
                                    ?.let { FeetechSts3215Protocol.decodeTelemetryResponse(it) }
                                t?.let {
                                    ServoStatus(
                                        id = id,
                                        name = name,
                                        positionRad = it.positionRad,
                                        velocityRadPs = it.velocityRadPs,
                                        effort = it.loadRatio,
                                        temperatureC = it.temperatureC,
                                        voltageV = it.voltageV,
                                        torqueEnabled = torqueState[id] ?: false,
                                        online = true,
                                    )
                                }
                            }
                            ServoProtocolType.DYNAMIXEL_P2 -> {
                                val t = (reply as? DynamixelProtocol2.Packet)
                                    ?.let { DynamixelProtocol2.decodeTelemetryResponse(it) }
                                t?.let {
                                    ServoStatus(
                                        id = id,
                                        name = name,
                                        positionRad = it.positionRad,
                                        velocityRadPs = it.velocityRadPs,
                                        effort = it.currentMa.toDouble(),
                                        temperatureC = it.temperatureC,
                                        voltageV = it.voltageV,
                                        torqueEnabled = torqueState[id] ?: false,
                                        online = true,
                                    )
                                }
                            }
                        }

                        if (updated != null) {
                            statusMap[id] = updated
                            names.add(updated.name)
                            positions.add(updated.positionRad)
                            velocities.add(updated.velocityRadPs)
                            efforts.add(updated.effort)
                            temps.add(updated.temperatureC)
                        } else {
                            statusMap[id]?.let { prev -> statusMap[id] = prev.copy(online = false) }
                        }
                    }

                    publishStatusList()
                    if (names.isNotEmpty()) {
                        val nowNs = nodeBus.clock.nowBoottimeNs()
                        nodeBus.publishJson(
                            TopicCatalog.JOINT_STATES,
                            JointStateMsg.serializer(),
                            JointStateMsg(
                                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                                name = names,
                                position = positions,
                                velocity = velocities,
                                effort = efforts,
                                temp_c = temps,
                            ),
                            publishTimeNs = nowNs,
                        )
                    }
                }
                val spent = System.currentTimeMillis() - loopStart
                if (spent < intervalMs) delay(intervalMs - spent)
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        _isPolling.value = false
    }

    suspend fun setJointPosition(id: Int, rad: Double, speedTicks: Int = 0): Boolean {
        if (nodeBus.estopActive.value) return false
        val tx = transport ?: return false
        val ticks = radToTicks(rad)
        val frame = when (protocol) {
            ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.writeGoalPosition(id, ticks, speedTicks)
            ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.writeGoalPosition(id, ticks)
        }
        return busMutex.withLock { tx.send(frame) }
    }

    suspend fun setTorqueAll(enabled: Boolean): Boolean {
        val tx = transport ?: return false
        val ids = activeIds.ifEmpty { statusMap.keys().toList() }.ifEmpty { return false }
        var allOk = true
        for (id in ids) {
            val frame = when (protocol) {
                ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.writeTorque(id, enabled)
                ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.writeTorque(id, enabled)
            }
            val ok = busMutex.withLock { tx.send(frame) }
            if (ok) {
                torqueState[id] = enabled
                statusMap[id]?.let { statusMap[id] = it.copy(torqueEnabled = enabled) }
            }
            allOk = allOk && ok
        }
        publishStatusList()
        return allOk
    }

    private suspend fun syncWritePositions(targets: Map<Int, Int>): Boolean {
        val tx = transport ?: return false
        val frame = when (protocol) {
            ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.syncWriteGoalPositions(targets)
            ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.syncWriteGoalPositions(targets)
        }
        return busMutex.withLock { tx.send(frame) }
    }

    private suspend fun transact(tx: HardwareTransport, frame: ByteArray, timeoutMs: Long): Any? =
        busMutex.withLock {
            val deferred = CompletableDeferred<Any>()
            pendingReply = deferred
            try {
                if (!tx.send(frame)) return@withLock null
                withTimeoutOrNull(timeoutMs) { deferred.await() }
            } finally {
                if (pendingReply === deferred) pendingReply = null
            }
        }

    private fun publishStatusList() {
        _servos.value = statusMap.values.sortedBy { it.id }
    }

    private fun radToTicks(rad: Double): Int = when (protocol) {
        ServoProtocolType.FEETECH_STS3215 -> FeetechSts3215Protocol.radToTicks(rad)
        ServoProtocolType.DYNAMIXEL_P2 -> DynamixelProtocol2.radToTicks(rad)
    }

    private fun parseJointId(name: String): Int? =
        Regex("(\\d+)$").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull()
}
