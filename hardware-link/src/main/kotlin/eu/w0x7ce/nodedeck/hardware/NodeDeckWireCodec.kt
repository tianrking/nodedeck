package eu.w0x7ce.nodedeck.hardware

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.JointCommandMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.Pose3D
import eu.w0x7ce.nodedeck.core.model.RobotTelemetryMsg
import eu.w0x7ce.nodedeck.core.model.TrackingState
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs

enum class WireProtocolMode {
    JSON_LINES,
    BINARY_CRC16,
}

sealed interface DecodedWireMessage {
    data class Odometry(val msg: OdometryMsg) : DecodedWireMessage
    data class JointState(val msg: JointStateMsg) : DecodedWireMessage
    data class Telemetry(val msg: RobotTelemetryMsg) : DecodedWireMessage
}

data class BinaryFrame(
    val msgType: Byte,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BinaryFrame) return false
        return msgType == other.msgType && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * msgType.hashCode() + payload.contentHashCode()
}

/**
 * Dual-mode MCU wire codec supporting:
 * 1. [WireProtocolMode.JSON_LINES] (human-readable newline-delimited JSON for ESP32 / Arduino).
 * 2. [WireProtocolMode.BINARY_CRC16] (compact little-endian binary frames with CRC16-CCITT for STM32 / RTOS).
 *
 * Binary frame format:
 * `[0xAA, 0x55, msgType(1B), payloadLen(1B), payload(N), crc16_lo, crc16_hi]`
 * CRC16-CCITT (poly `0x1021`, init `0xFFFF`) is computed over `[msgType, payloadLen, payload...]`.
 */
object NodeDeckWireCodec {
    const val SYNC_0: Byte = 0xAA.toByte()
    const val SYNC_1: Byte = 0x55.toByte()

    const val MSG_TYPE_CMD_VEL: Byte = 0x01
    const val MSG_TYPE_WHEEL_ODOM: Byte = 0x02
    const val MSG_TYPE_TELEMETRY: Byte = 0x03

    const val CMD_VEL_BINARY_PAYLOAD_LEN: Int = 13 // 3x Float32 LE + uint8 estop
    const val WHEEL_ODOM_BINARY_PAYLOAD_LEN: Int = 20 // 5x Float32 LE (x, y, yaw, vx, wz)

    private val wireJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Serializable
    private data class WireJointCmdJson(
        val t: String = "jcmd",
        val pos: List<Double>,
    )

    // -------------------------------------------------------------------------
    // Unified encoders
    // -------------------------------------------------------------------------

    fun encodeCmdVel(
        cmd: CmdVelMsg,
        mode: WireProtocolMode,
        estop: Boolean = false,
    ): ByteArray = when (mode) {
        WireProtocolMode.JSON_LINES -> encodeCmdVelJson(cmd, estop)
        WireProtocolMode.BINARY_CRC16 -> encodeCmdVelBinary(cmd, estop)
    }

    // -------------------------------------------------------------------------
    // JSON-Lines mode
    // -------------------------------------------------------------------------

    fun encodeCmdVelJsonString(cmd: CmdVelMsg, estop: Boolean = false): String {
        val vx = sanitizeDecimal3(cmd.linear_x)
        val vy = sanitizeDecimal3(cmd.linear_y)
        val wz = sanitizeDecimal3(cmd.angular_z)
        val estopInt = if (estop) 1 else 0
        return String.format(
            Locale.US,
            """{"t":"cmd","vx":%.3f,"vy":%.3f,"wz":%.3f,"estop":%d}""" + "\n",
            vx,
            vy,
            wz,
            estopInt,
        )
    }

    fun encodeCmdVelJson(cmd: CmdVelMsg, estop: Boolean = false): ByteArray =
        encodeCmdVelJsonString(cmd, estop).encodeToByteArray()

    fun encodeJointCommandJsonString(cmd: JointCommandMsg): String {
        val sanitized = cmd.target_pos.map { if (it.isFinite()) it else 0.0 }
        return wireJson.encodeToString(WireJointCmdJson.serializer(), WireJointCmdJson(pos = sanitized)) + "\n"
    }

    fun encodeJointCommandJson(cmd: JointCommandMsg): ByteArray =
        encodeJointCommandJsonString(cmd).encodeToByteArray()

    fun decodeJsonLine(line: String, timestampNs: Long): DecodedWireMessage? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null

        val root = try {
            wireJson.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null

        val type = root.stringField("t") ?: return null
        val ts = TimeSyncClock.toFoxgloveTime(timestampNs)

        return when (type) {
            "odom" -> {
                val x = root.doubleField("x") ?: 0.0
                val y = root.doubleField("y") ?: 0.0
                val yaw = root.doubleField("yaw") ?: 0.0
                val vx = root.doubleField("vx") ?: 0.0
                val vy = root.doubleField("vy") ?: 0.0
                val wz = root.doubleField("wz") ?: 0.0
                DecodedWireMessage.Odometry(
                    OdometryMsg(
                        timestamp = ts,
                        frame_id = "odom",
                        child_frame_id = "base_link",
                        pose = Pose3D(
                            position = Vec3(x, y, 0.0),
                            orientation = Quaternion.fromEulerRpy(0.0, 0.0, yaw),
                        ),
                        linear_velocity = Vec3(vx, vy, 0.0),
                        angular_velocity = Vec3(0.0, 0.0, wz),
                        tracking_state = TrackingState.TRACKING,
                    ),
                )
            }

            "joints" -> {
                val names = root.stringListField("name")
                val pos = root.doubleListField("pos")
                val vel = root.doubleListField("vel")
                val eff = root.doubleListField("eff")
                val temp = root.floatListField("temp")
                DecodedWireMessage.JointState(
                    JointStateMsg(
                        timestamp = ts,
                        name = names,
                        position = pos,
                        velocity = vel,
                        effort = eff,
                        temp_c = temp,
                    ),
                )
            }

            "telem" -> {
                val vbat = root.floatField("vbat") ?: 0f
                val estop = root.boolField("estop") ?: false
                val ranges = root.floatListField("ranges")
                val limits = root.boolListField("limits")
                DecodedWireMessage.Telemetry(
                    RobotTelemetryMsg(
                        timestamp = ts,
                        battery_voltage = vbat,
                        estop_active = estop,
                        limit_switches = limits,
                        range_m = ranges,
                    ),
                )
            }

            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // Binary CRC16-CCITT mode
    // -------------------------------------------------------------------------

    /**
     * Computes CRC16-CCITT (polynomial `0x1021`, initial value `0xFFFF`, MSB-first, no final XOR).
     */
    fun computeCrc16Ccitt(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): Int {
        var crc = 0xFFFF
        val end = offset + length
        for (i in offset until end) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x8000) != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    fun packBinaryFrame(msgType: Byte, payload: ByteArray): ByteArray {
        require(payload.size <= 255) { "Binary payload exceeds 255 bytes: ${payload.size}" }
        val frame = ByteArray(4 + payload.size + 2)
        frame[0] = SYNC_0
        frame[1] = SYNC_1
        frame[2] = msgType
        frame[3] = payload.size.toByte()
        payload.copyInto(frame, destinationOffset = 4)

        val crc = computeCrc16Ccitt(frame, offset = 2, length = 2 + payload.size)
        frame[4 + payload.size] = (crc and 0xFF).toByte()
        frame[5 + payload.size] = ((crc ushr 8) and 0xFF).toByte()
        return frame
    }

    fun encodeCmdVelBinary(cmd: CmdVelMsg, estop: Boolean = false): ByteArray {
        val payload = ByteBuffer.allocate(CMD_VEL_BINARY_PAYLOAD_LEN)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(sanitizeFloat(cmd.linear_x))
            .putFloat(sanitizeFloat(cmd.linear_y))
            .putFloat(sanitizeFloat(cmd.angular_z))
            .put(if (estop) 1.toByte() else 0.toByte())
            .array()
        return packBinaryFrame(MSG_TYPE_CMD_VEL, payload)
    }

    fun encodeWheelOdomBinary(
        x: Float,
        y: Float,
        yaw: Float,
        vx: Float,
        wz: Float,
    ): ByteArray {
        val payload = ByteBuffer.allocate(WHEEL_ODOM_BINARY_PAYLOAD_LEN)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(x)
            .putFloat(y)
            .putFloat(yaw)
            .putFloat(vx)
            .putFloat(wz)
            .array()
        return packBinaryFrame(MSG_TYPE_WHEEL_ODOM, payload)
    }

    fun encodeTelemetryBinary(
        vbat: Float,
        estop: Boolean,
        ranges: List<Float> = emptyList(),
    ): ByteArray {
        require(ranges.size <= 62) { "Too many range readings for 1-byte payloadLen: ${ranges.size}" }
        val payload = ByteBuffer.allocate(6 + 4 * ranges.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(vbat)
            .put(if (estop) 1.toByte() else 0.toByte())
            .put(ranges.size.toByte())
            .apply {
                for (r in ranges) {
                    putFloat(r)
                }
            }
            .array()
        return packBinaryFrame(MSG_TYPE_TELEMETRY, payload)
    }

    fun decodeBinaryFrame(frame: BinaryFrame, timestampNs: Long): DecodedWireMessage? {
        val ts = TimeSyncClock.toFoxgloveTime(timestampNs)
        return when (frame.msgType) {
            MSG_TYPE_WHEEL_ODOM -> {
                if (frame.payload.size != WHEEL_ODOM_BINARY_PAYLOAD_LEN) return null
                val bb = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN)
                val x = bb.float.toDouble()
                val y = bb.float.toDouble()
                val yaw = bb.float.toDouble()
                val vx = bb.float.toDouble()
                val wz = bb.float.toDouble()
                DecodedWireMessage.Odometry(
                    OdometryMsg(
                        timestamp = ts,
                        frame_id = "odom",
                        child_frame_id = "base_link",
                        pose = Pose3D(
                            position = Vec3(x, y, 0.0),
                            orientation = Quaternion.fromEulerRpy(0.0, 0.0, yaw),
                        ),
                        linear_velocity = Vec3(vx, 0.0, 0.0),
                        angular_velocity = Vec3(0.0, 0.0, wz),
                        tracking_state = TrackingState.TRACKING,
                    ),
                )
            }

            MSG_TYPE_TELEMETRY -> {
                if (frame.payload.size < 6) return null
                val bb = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN)
                val vbat = bb.float
                val estop = bb.get().toInt() != 0
                val rangeCount = bb.get().toInt() and 0xFF
                if (frame.payload.size != 6 + 4 * rangeCount) return null
                val ranges = ArrayList<Float>(rangeCount)
                repeat(rangeCount) {
                    ranges.add(bb.float)
                }
                DecodedWireMessage.Telemetry(
                    RobotTelemetryMsg(
                        timestamp = ts,
                        battery_voltage = vbat,
                        estop_active = estop,
                        range_m = ranges,
                    ),
                )
            }

            else -> null
        }
    }

    /**
     * Decodes a `MSG_TYPE_CMD_VEL` binary frame back into `(CmdVelMsg, estopFlag)` for testing or loopback inspection.
     */
    fun decodeCmdVelBinaryFrame(frame: BinaryFrame, timestampNs: Long): Pair<CmdVelMsg, Boolean>? {
        if (frame.msgType != MSG_TYPE_CMD_VEL || frame.payload.size != CMD_VEL_BINARY_PAYLOAD_LEN) {
            return null
        }
        val bb = ByteBuffer.wrap(frame.payload).order(ByteOrder.LITTLE_ENDIAN)
        val vx = bb.float.toDouble()
        val vy = bb.float.toDouble()
        val wz = bb.float.toDouble()
        val estop = bb.get().toInt() != 0
        val cmd = CmdVelMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(timestampNs),
            linear_x = vx,
            linear_y = vy,
            angular_z = wz,
            source = "binary_rx",
        )
        return cmd to estop
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun sanitizeDecimal3(v: Double): Double {
        if (!v.isFinite()) return 0.0
        return if (abs(v) < 5e-4) 0.0 else v
    }

    private fun sanitizeFloat(v: Double): Float {
        if (!v.isFinite()) return 0f
        val f = v.toFloat()
        return if (f == 0f) 0f else f
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.doubleField(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.floatField(key: String): Float? =
        (this[key] as? JsonPrimitive)?.floatOrNull

    private fun JsonObject.boolField(key: String): Boolean? {
        val prim = this[key] as? JsonPrimitive ?: return null
        prim.booleanOrNull?.let { return it }
        prim.intOrNull?.let { return it != 0 }
        return null
    }

    private fun JsonObject.stringListField(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()

    private fun JsonObject.doubleListField(key: String): List<Double> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: emptyList()

    private fun JsonObject.floatListField(key: String): List<Float> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.floatOrNull } ?: emptyList()

    private fun JsonObject.boolListField(key: String): List<Boolean> =
        (this[key] as? JsonArray)?.mapNotNull { el: JsonElement ->
            val p = el as? JsonPrimitive ?: return@mapNotNull null
            p.booleanOrNull ?: p.intOrNull?.let { it != 0 }
        } ?: emptyList()
}

/**
 * Stateful line-buffered JSON-Lines parser handling arbitrary chunk boundaries (`\n` and `\r\n`).
 */
class JsonLineParser(
    private val maxLineBytes: Int = 16 * 1024,
) {
    private val lineBuf = StringBuilder()

    @Synchronized
    fun reset() {
        lineBuf.setLength(0)
    }

    @Synchronized
    fun feedLines(chunk: ByteArray): List<String> {
        if (chunk.isEmpty()) return emptyList()
        val text = chunk.decodeToString()
        val lines = mutableListOf<String>()
        for (ch in text) {
            if (ch == '\n') {
                val line = lineBuf.toString().trimEnd('\r')
                lineBuf.setLength(0)
                if (line.isNotBlank()) {
                    lines.add(line)
                }
            } else {
                if (lineBuf.length < maxLineBytes) {
                    lineBuf.append(ch)
                } else {
                    // Discard runaway unterminated line to bound memory usage.
                    lineBuf.setLength(0)
                }
            }
        }
        return lines
    }

    @Synchronized
    fun feed(chunk: ByteArray, timestampNs: Long): List<DecodedWireMessage> {
        val lines = feedLines(chunk)
        if (lines.isEmpty()) return emptyList()
        return lines.mapNotNull { NodeDeckWireCodec.decodeJsonLine(it, timestampNs) }
    }
}

/**
 * Stateful framing parser for [WireProtocolMode.BINARY_CRC16].
 * Handles arbitrary byte splits, garbage prefix bytes, false sync preambles, and CRC16-CCITT validation.
 */
class BinaryFrameParser(
    private val maxBufferSize: Int = 8192,
) {
    private var buf = ByteArray(1024)
    private var size = 0

    var validFrameCount: Long = 0L
        private set

    var badCrcCount: Long = 0L
        private set

    var droppedGarbageBytes: Long = 0L
        private set

    @Synchronized
    fun reset() {
        size = 0
        validFrameCount = 0L
        badCrcCount = 0L
        droppedGarbageBytes = 0L
    }

    @Synchronized
    fun feed(chunk: ByteArray): List<BinaryFrame> {
        if (chunk.isEmpty()) return emptyList()
        append(chunk)

        val frames = mutableListOf<BinaryFrame>()
        var cursor = 0

        while (size - cursor >= 2) {
            if (buf[cursor] != NodeDeckWireCodec.SYNC_0 || buf[cursor + 1] != NodeDeckWireCodec.SYNC_1) {
                cursor++
                droppedGarbageBytes++
                continue
            }

            // Have sync [0xAA, 0x55]; need at least msgType + payloadLen.
            if (size - cursor < 4) {
                break
            }

            val msgType = buf[cursor + 2]
            val payloadLen = buf[cursor + 3].toInt() and 0xFF
            val frameLen = 4 + payloadLen + 2

            if (size - cursor < frameLen) {
                break
            }

            val computedCrc = NodeDeckWireCodec.computeCrc16Ccitt(
                data = buf,
                offset = cursor + 2,
                length = 2 + payloadLen,
            )
            val crcLo = buf[cursor + 4 + payloadLen].toInt() and 0xFF
            val crcHi = buf[cursor + 5 + payloadLen].toInt() and 0xFF
            val expectedCrc = crcLo or (crcHi shl 8)

            if (computedCrc == expectedCrc) {
                val payload = buf.copyOfRange(cursor + 4, cursor + 4 + payloadLen)
                frames.add(BinaryFrame(msgType, payload))
                validFrameCount++
                cursor += frameLen
            } else {
                // Corrupt frame or false sync preamble: advance by 1 byte so an embedded sync is never missed.
                badCrcCount++
                cursor++
            }
        }

        compact(cursor)
        return frames
    }

    private fun append(chunk: ByteArray) {
        if (size + chunk.size > maxBufferSize) {
            // Retain only the tail to cap memory if fed continuous garbage.
            val keep = (maxBufferSize - chunk.size).coerceAtLeast(0)
            if (keep == 0) {
                droppedGarbageBytes += size
                size = 0
                val start = (chunk.size - maxBufferSize).coerceAtLeast(0)
                val copyLen = chunk.size - start
                ensureCapacity(copyLen)
                chunk.copyInto(buf, destinationOffset = 0, startIndex = start, endIndex = chunk.size)
                size = copyLen
                return
            } else if (size > keep) {
                val drop = size - keep
                buf.copyInto(buf, destinationOffset = 0, startIndex = drop, endIndex = size)
                droppedGarbageBytes += drop
                size = keep
            }
        }
        ensureCapacity(size + chunk.size)
        chunk.copyInto(buf, destinationOffset = size)
        size += chunk.size
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buf.size) return
        var newCap = buf.size
        while (newCap < required) {
            newCap = (newCap * 2).coerceAtMost(maxBufferSize)
            if (newCap < required && newCap == maxBufferSize) {
                newCap = required
            }
        }
        buf = buf.copyOf(newCap)
    }

    private fun compact(consumed: Int) {
        if (consumed <= 0) return
        val remaining = size - consumed
        if (remaining > 0) {
            buf.copyInto(buf, destinationOffset = 0, startIndex = consumed, endIndex = size)
        }
        size = remaining
    }
}
