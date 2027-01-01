package eu.w0x7ce.nodedeck.servo

import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Feetech SCS / STS (e.g. STS3215 used in SO-ARM100 / LeRobot) binary half-duplex UART protocol.
 * Packet format: `[0xFF, 0xFF, id, length, instruction/error, params..., checksum]`
 * Checksum: `(~(id + length + inst + sum(params))) & 0xFF`
 */
object FeetechSts3215Protocol {
    const val BROADCAST_ID = 0xFE
    const val INST_PING = 0x01
    const val INST_READ = 0x02
    const val INST_WRITE = 0x03
    const val INST_SYNC_READ = 0x82
    const val INST_SYNC_WRITE = 0x83

    // STS3215 SRAM control table
    const val REG_TORQUE_ENABLE = 40
    const val REG_GOAL_POSITION_L = 42
    const val REG_GOAL_TIME_L = 44
    const val REG_GOAL_SPEED_L = 46
    const val REG_PRESENT_POSITION_L = 56
    const val REG_PRESENT_SPEED_L = 58
    const val REG_PRESENT_LOAD_L = 60
    const val REG_PRESENT_VOLTAGE = 62
    const val REG_PRESENT_TEMPERATURE = 63
    const val REG_PRESENT_CURRENT_L = 69
    const val TELEMETRY_BLOCK_LENGTH = 15 // regs 56..70 inclusive

    const val CENTER_TICK = 2048
    const val TICKS_PER_REV = 4096.0
    const val RAD_PER_TICK = (2.0 * PI) / TICKS_PER_REV

    data class Packet(
        val id: Int,
        val errorOrInst: Int,
        val params: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Packet) return false
            return id == other.id && errorOrInst == other.errorOrInst && params.contentEquals(other.params)
        }

        override fun hashCode(): Int = 31 * (31 * id + errorOrInst) + params.contentHashCode()
    }

    data class Telemetry(
        val id: Int,
        val positionTicks: Int,
        val positionRad: Double,
        val speedTicksPerSec: Int,
        val velocityRadPs: Double,
        val loadRatio: Double,
        val voltageV: Float,
        val temperatureC: Float,
        val currentMa: Float,
    )

    fun ticksToRad(ticks: Int): Double = (ticks - CENTER_TICK) * RAD_PER_TICK

    fun radToTicks(rad: Double): Int =
        (CENTER_TICK + rad / RAD_PER_TICK).roundToInt().coerceIn(0, 4095)

    /** STS3215 sign-magnitude speed (bit 15 = negative direction). */
    fun decodeSignedSpeed(raw: Int): Int {
        val mag = raw and 0x7FFF
        return if ((raw and 0x8000) != 0) -mag else mag
    }

    /** STS3215 sign-magnitude load (bit 10 = negative direction, mag 0..1000). */
    fun decodeSignedLoad(raw: Int): Int {
        val mag = raw and 0x03FF
        return if ((raw and 0x0400) != 0) -mag else mag
    }

    fun checksum(id: Int, length: Int, instOrErr: Int, params: ByteArray): Int {
        var sum = (id and 0xFF) + (length and 0xFF) + (instOrErr and 0xFF)
        for (b in params) sum += (b.toInt() and 0xFF)
        return sum.inv() and 0xFF
    }

    fun encodePacket(id: Int, instruction: Int, params: ByteArray = ByteArray(0)): ByteArray {
        val length = params.size + 2
        val out = ByteArray(params.size + 6)
        out[0] = 0xFF.toByte()
        out[1] = 0xFF.toByte()
        out[2] = (id and 0xFF).toByte()
        out[3] = (length and 0xFF).toByte()
        out[4] = (instruction and 0xFF).toByte()
        params.copyInto(out, destinationOffset = 5)
        out[out.lastIndex] = checksum(id, length, instruction, params).toByte()
        return out
    }

    fun ping(id: Int): ByteArray = encodePacket(id, INST_PING)

    fun writeTorque(id: Int, enable: Boolean): ByteArray =
        encodePacket(id, INST_WRITE, byteArrayOf(REG_TORQUE_ENABLE.toByte(), if (enable) 1 else 0))

    fun writeGoalPosition(id: Int, posTicks: Int, speedTicks: Int = 0): ByteArray {
        val p = posTicks.coerceIn(0, 4095)
        val s = speedTicks.coerceIn(0, 0x7FFF)
        return if (speedTicks == 0) {
            encodePacket(
                id,
                INST_WRITE,
                byteArrayOf(
                    REG_GOAL_POSITION_L.toByte(),
                    (p and 0xFF).toByte(),
                    ((p ushr 8) and 0xFF).toByte(),
                ),
            )
        } else {
            encodePacket(
                id,
                INST_WRITE,
                byteArrayOf(
                    REG_GOAL_POSITION_L.toByte(),
                    (p and 0xFF).toByte(),
                    ((p ushr 8) and 0xFF).toByte(),
                    0, 0, // goal time = 0
                    (s and 0xFF).toByte(),
                    ((s ushr 8) and 0xFF).toByte(),
                ),
            )
        }
    }

    fun syncWriteGoalPositions(targets: Map<Int, Int>): ByteArray {
        val dataLen = 2 // uint16 LE goal position
        val params = ByteArray(2 + targets.size * (1 + dataLen))
        params[0] = REG_GOAL_POSITION_L.toByte()
        params[1] = dataLen.toByte()
        var off = 2
        for ((id, rawPos) in targets) {
            val p = rawPos.coerceIn(0, 4095)
            params[off++] = (id and 0xFF).toByte()
            params[off++] = (p and 0xFF).toByte()
            params[off++] = ((p ushr 8) and 0xFF).toByte()
        }
        return encodePacket(BROADCAST_ID, INST_SYNC_WRITE, params)
    }

    fun readTelemetryBlock(id: Int): ByteArray = encodePacket(
        id,
        INST_READ,
        byteArrayOf(REG_PRESENT_POSITION_L.toByte(), TELEMETRY_BLOCK_LENGTH.toByte()),
    )

    fun decodeTelemetryResponse(packet: Packet): Telemetry? {
        if (packet.params.size < TELEMETRY_BLOCK_LENGTH) return null
        val p = packet.params
        fun u16(i: Int): Int = (p[i].toInt() and 0xFF) or ((p[i + 1].toInt() and 0xFF) shl 8)
        val pos = u16(0)
        val spd = decodeSignedSpeed(u16(2))
        val load = decodeSignedLoad(u16(4))
        val voltageRaw = p[6].toInt() and 0xFF // 0.1 V units
        val tempC = (p[7].toInt() and 0xFF).toFloat()
        val currentRaw = u16(13) // reg 69 - 56 = 13 (6.5 mA per unit)
        return Telemetry(
            id = packet.id,
            positionTicks = pos,
            positionRad = ticksToRad(pos),
            speedTicksPerSec = spd,
            velocityRadPs = spd * RAD_PER_TICK,
            loadRatio = load / 1000.0,
            voltageV = voltageRaw * 0.1f,
            temperatureC = tempC,
            currentMa = currentRaw * 6.5f,
        )
    }

    /** Encodes a valid STS3215 status reply packet (used for simulation/testing). */
    fun encodeStatusPacket(id: Int, error: Int, params: ByteArray): ByteArray =
        encodePacket(id, error, params)
}

/**
 * Stateful streaming parser for Feetech SCS/STS binary packets.
 * Safely handles fragmented chunks, leading noise bytes, and bad checksum rejection.
 */
class FeetechPacketParser {
    private var buf = ByteArray(256)
    private var size = 0

    @Synchronized
    fun feed(chunk: ByteArray): List<FeetechSts3215Protocol.Packet> {
        if (chunk.isEmpty()) return emptyList()
        ensureCapacity(size + chunk.size)
        chunk.copyInto(buf, destinationOffset = size)
        size += chunk.size

        val out = ArrayList<FeetechSts3215Protocol.Packet>()
        var offset = 0
        while (size - offset >= 6) {
            if ((buf[offset].toInt() and 0xFF) != 0xFF || (buf[offset + 1].toInt() and 0xFF) != 0xFF) {
                offset++
                continue
            }
            val id = buf[offset + 2].toInt() and 0xFF
            val len = buf[offset + 3].toInt() and 0xFF
            if (len < 2 || len > 128) {
                offset++
                continue
            }
            val totalLen = len + 4 // FF FF ID LEN + len bytes
            if (size - offset < totalLen) break

            val instOrErr = buf[offset + 4].toInt() and 0xFF
            val paramLen = len - 2
            val params = buf.copyOfRange(offset + 5, offset + 5 + paramLen)
            val rxChecksum = buf[offset + totalLen - 1].toInt() and 0xFF
            val expected = FeetechSts3215Protocol.checksum(id, len, instOrErr, params)
            if (rxChecksum == expected) {
                out.add(FeetechSts3215Protocol.Packet(id = id, errorOrInst = instOrErr, params = params))
                offset += totalLen
            } else {
                offset++
            }
        }

        if (offset > 0) {
            val rem = size - offset
            if (rem > 0) buf.copyInto(buf, destinationOffset = 0, startIndex = offset, endIndex = size)
            size = rem
        }
        return out
    }

    @Synchronized
    fun reset() {
        size = 0
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= buf.size) return
        var newCap = buf.size * 2
        while (newCap < needed) newCap *= 2
        buf = buf.copyOf(newCap)
    }
}
