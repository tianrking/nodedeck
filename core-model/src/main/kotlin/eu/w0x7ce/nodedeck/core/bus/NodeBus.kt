package eu.w0x7ce.nodedeck.core.bus

import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class NodeEnvelope(
    val topic: String,
    val schemaName: String,
    val encoding: String,
    val publishTimeNs: Long,
    val logTimeNs: Long,
    val payload: ByteArray,
    val decoded: Any? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NodeEnvelope) return false
        return topic == other.topic &&
            schemaName == other.schemaName &&
            encoding == other.encoding &&
            publishTimeNs == other.publishTimeNs &&
            logTimeNs == other.logTimeNs &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = topic.hashCode()
        result = 31 * result + publishTimeNs.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class TopicStats(
    val topic: String,
    val messageCount: Long,
    val bytesTotal: Long,
    val lastPublishTimeNs: Long,
    val approxHz: Double,
)

/**
 * Common interface for all protocol sinks/bridges (Foxglove WS, MAVLink v2, Zenoh, MCAP Recorder).
 */
interface ProtocolAdapter {
    val name: String
    val isRunning: StateFlow<Boolean>
    fun start()
    fun stop()
    suspend fun onEnvelope(envelope: NodeEnvelope)
}

/**
 * Central high-throughput publish/subscribe bus inside NodeDeck.
 * All sensor producers push into NodeBus; Foxglove, MAVLink, Zenoh, MCAP, and UI observe it.
 */
class NodeBus(
    val clock: TimeSyncClock = TimeSyncClock(),
    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
    extraBufferCapacity: Int = 1024,
) {
    private val _envelopes = MutableSharedFlow<NodeEnvelope>(
        replay = 0,
        extraBufferCapacity = extraBufferCapacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val envelopes: SharedFlow<NodeEnvelope> = _envelopes.asSharedFlow()

    private val _inboundCmdVel = MutableSharedFlow<CmdVelMsg>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val inboundCmdVel: SharedFlow<CmdVelMsg> = _inboundCmdVel.asSharedFlow()

    private val _estopActive = MutableStateFlow(false)
    val estopActive: StateFlow<Boolean> = _estopActive.asStateFlow()

    private class Counter {
        val count = AtomicLong(0)
        val bytes = AtomicLong(0)
        val lastNs = AtomicLong(0)
        val windowStartNs = AtomicLong(0)
        val windowCount = AtomicLong(0)
        @Volatile var hz: Double = 0.0
    }

    private val counters = ConcurrentHashMap<String, Counter>()

    fun setEstop(active: Boolean) {
        _estopActive.value = active
        if (active) {
            val now = clock.nowBoottimeNs()
            val zeroCmd = CmdVelMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(now),
                linear_x = 0.0,
                linear_y = 0.0,
                angular_z = 0.0,
                timeout_ms = 0L,
                source = "estop",
            )
            _inboundCmdVel.tryEmit(zeroCmd)
            publishJson(TopicCatalog.CMD_VEL, CmdVelMsg.serializer(), zeroCmd, publishTimeNs = now)
        }
    }

    fun emitInboundCmdVel(cmd: CmdVelMsg): Boolean {
        val effective = if (_estopActive.value) {
            cmd.copy(linear_x = 0.0, linear_y = 0.0, angular_z = 0.0, source = "estop_clamped")
        } else {
            cmd
        }
        publishJson(TopicCatalog.CMD_VEL, CmdVelMsg.serializer(), effective)
        return _inboundCmdVel.tryEmit(effective)
    }

    fun <T> publishJson(
        topic: String,
        serializer: KSerializer<T>,
        message: T,
        publishTimeNs: Long = clock.nowBoottimeNs(),
    ): Boolean {
        val spec = TopicCatalog.specFor(topic)
        val bytes = json.encodeToString(serializer, message).encodeToByteArray()
        return publishRaw(
            topic = topic,
            schemaName = spec.schemaName,
            encoding = spec.encoding,
            payload = bytes,
            publishTimeNs = publishTimeNs,
            decoded = message,
        )
    }

    fun publishRaw(
        topic: String,
        schemaName: String,
        encoding: String,
        payload: ByteArray,
        publishTimeNs: Long = clock.nowBoottimeNs(),
        decoded: Any? = null,
    ): Boolean {
        val logTimeNs = clock.nowBoottimeNs()
        val env = NodeEnvelope(
            topic = topic,
            schemaName = schemaName,
            encoding = encoding,
            publishTimeNs = publishTimeNs,
            logTimeNs = logTimeNs,
            payload = payload,
            decoded = decoded,
        )
        recordStats(topic, payload.size.toLong(), publishTimeNs)
        return _envelopes.tryEmit(env)
    }

    private fun recordStats(topic: String, byteLen: Long, publishTimeNs: Long) {
        val c = counters.computeIfAbsent(topic) { Counter() }
        c.count.incrementAndGet()
        c.bytes.addAndGet(byteLen)
        c.lastNs.set(publishTimeNs)
        val start = c.windowStartNs.get()
        if (start == 0L) {
            c.windowStartNs.compareAndSet(0L, publishTimeNs)
            c.windowCount.set(1L)
        } else {
            val wCount = c.windowCount.incrementAndGet()
            val dtNs = publishTimeNs - start
            if (dtNs >= 1_000_000_000L) {
                c.hz = wCount * 1e9 / dtNs.toDouble()
                c.windowStartNs.set(publishTimeNs)
                c.windowCount.set(0L)
            }
        }
    }

    fun snapshotStats(): List<TopicStats> = counters.entries
        .map { (topic, c) ->
            TopicStats(
                topic = topic,
                messageCount = c.count.get(),
                bytesTotal = c.bytes.get(),
                lastPublishTimeNs = c.lastNs.get(),
                approxHz = c.hz,
            )
        }
        .sortedBy { it.topic }
}
