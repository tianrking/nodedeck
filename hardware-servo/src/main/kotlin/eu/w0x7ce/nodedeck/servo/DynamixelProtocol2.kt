package eu.w0x7ce.nodedeck.servo

import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Robotis Dynamixel Protocol 2.0 implementation (X-Series: XL330 / XL430 / XM430 / XC430).
 * Packet format: `[0xFF, 0xFF, 0xFD, 0x00, id, lenL, lenH, inst, params..., crcL, crcH]`
 * Includes official 256-entry CRC-16 (poly 0x8005, init 0x0000) and byte-stuffing/unstuffing.
 */
object DynamixelProtocol2 {
    const val BROADCAST_ID = 0xFE
    const val INST_PING = 0x01
    const val INST_READ = 0x02
    const val INST_WRITE = 0x03
    const val INST_STATUS = 0x55
    const val INST_SYNC_WRITE = 0x83

    // X-Series RAM control table
    const val REG_TORQUE_ENABLE = 64
    const val REG_GOAL_POSITION = 116      // int32
    const val REG_PRESENT_CURRENT = 126    // int16
    const val REG_PRESENT_VELOCITY = 128   // int32
    const val REG_PRESENT_POSITION = 132   // int32
    const val REG_PRESENT_VOLTAGE = 144    // uint16 (0.1 V)
    const val REG_PRESENT_TEMPERATURE = 146 // uint8 (°C)
    const val TELEMETRY_BLOCK_LENGTH = 21  // regs 126..146 inclusive

    const val CENTER_TICK = 2048
    const val TICKS_PER_REV = 4096.0
    const val RAD_PER_TICK = (2.0 * PI) / TICKS_PER_REV
    const val VELOCITY_UNIT_RAD_PS = 0.229 * (2.0 * PI) / 60.0 // 0.229 rpm per unit

    private val CRC_TABLE = IntArray(256) { i ->
        var crc = i shl 8
        repeat(8) {
            crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x8005) and 0xFFFF
            else (crc shl 1) and 0xFFFF
        }
        crc
    }

    data class Packet(
        val id: Int,
        val instruction: Int,
        val error: Int = 0,
        val params: ByteArray = ByteArray(0),
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Packet) return false
            return id == other.id && instruction == other.instruction && error == other.error && params.contentEquals(other.params)
        }

        override fun hashCode(): Int = 31 * (31 * (31 * id + instruction) + error) + params.contentHashCode()
    }

    data class Telemetry(
        val id: Int,
        val positionTicks: Int,
        val positionRad: Double,
        val velocityRadPs: Double,
        val currentMa: Float,
        val voltageV: Float,
        val temperatureC: Float,
    )

    fun ticksToRad(ticks: Int): Double = (ticks - CENTER_TICK) * RAD_PER_TICK
    fun radToTicks(rad: Double): Int = (CENTER_TICK + rad / RAD_PER_TICK).roundToInt().coerceIn(0, 4095)

    fun crc16(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0x0000
        for (j in 0 until length) {
            val i = ((crc ushr 8) xor (data[offset + j].toInt() and 0xFF)) and 0xFF
            crc = ((crc shl 8) xor CRC_TABLE[i]) and 0xFFFF
        }
        return crc
    }

    /** Inserts `0xFD` after every `0xFF 0xFF 0xFD` sequence inside instruction+params. */
    fun stuffBytes(raw: ByteArray): ByteArray {
        val out = ArrayList<Byte>(raw.size + 4)
        var i = 0
        while (i < raw.size) {
            val b = raw[i]
            out.add(b)
            if (i >= 2 &&
                (raw[i - 2].toInt() and 0xFF) == 0xFF &&
                (raw[i - 1].toInt() and 0xFF) == 0xFF &&
                (b.toInt() and 0xFF) == 0xFD
            ) {
                out.add(0xFD.toByte())
            }
            i++
        }
        return out.toByteArray()
    }

    /** Removes stuffed `0xFD` after `0xFF 0xFF 0xFD`. */
    fun unstuffBytes(stuffed: ByteArray): ByteArray {
        val out = ArrayList<Byte>(stuffed.size)
        var i = 0
        while (i < stuffed.size) {
            val b = stuffed[i]
            out.add(b)
            if (i >= 2 && i + 1 < stuffed.size &&
                (stuffed[i - 2].toInt() and 0xFF) == 0xFF &&
                (stuffed[i - 1].toInt() and 0xFF) == 0xFF &&
                (b.toInt() and 0xFF) == 0xFD &&
                (stuffed[i + 1].toInt() and 0xFF) == 0xFD
            ) {
                i++ // skip stuffed 0xFD
            }
            i++
        }
        return out.toByteArray()
    }

    fun encodePacket(id: Int, instruction: Int, params: ByteArray = ByteArray(0)): ByteArray {
        val unstuffedBody = ByteArray(1 + params.size)
        unstuffedBody[0] = (instruction and 0xFF).toByte()
        params.copyInto(unstuffedBody, destinationOffset = 1)
        val stuffedBody = stuffBytes(unstuffedBody)

        val packetLen = stuffedBody.size + 2 // body + CRC(2)
        val frame = ByteArray(7 + packetLen)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFF.toByte()
        frame[2] = 0xFD.toByte()
        frame[3] = 0x00
        frame[4] = (id and 0xFF).toByte()
        frame[5] = (packetLen and 0xFF).toByte()
        frame[6] = ((packetLen ushr 8) and 0xFF).toByte()
        stuffedBody.copyInto(frame, destinationOffset = 7)

        val crc = crc16(frame, 0, frame.size - 2)
        frame[frame.size - 2] = (crc and 0xFF).toByte()
        frame[frame.size - 1] = ((crc ushr 8) and 0xFF).toByte()
        return frame
    }

    fun ping(id: Int): ByteArray = encodePacket(id, INST_PING)

    fun writeTorque(id: Int, enable: Boolean): ByteArray = encodePacket(
        id,
        INST_WRITE,
        byteArrayOf(
            (REG_TORQUE_ENABLE and 0xFF).toByte(),
            ((REG_TORQUE_ENABLE ushr 8) and 0xFF).toByte(),
            if (enable) 1 else 0,
        ),
    )

    fun writeGoalPosition(id: Int, posTicks: Int): ByteArray {
        val params = ByteArray(6)
        writeU16LE(params, 0, REG_GOAL_POSITION)
        writeI32LE(params, 2, posTicks)
        return encodePacket(id, INST_WRITE, params)
    }

    fun syncWriteGoalPositions(targets: Map<Int, Int>): ByteArray {
        val params = ByteArray(4 + targets.size * 5)
        writeU16LE(params, 0, REG_GOAL_POSITION)
        writeU16LE(params, 2, 4) // int32 goal position
        var off = 4
        for ((id, pos) in targets) {
            params[off++] = (id and 0xFF).toByte()
            writeI32LE(params, off, pos)
            off += 4
        }
        return encodePacket(BROADCAST_ID, INST_SYNC_WRITE, params)
    }

    fun readTelemetryBlock(id: Int): ByteArray {
        val params = ByteArray(4)
        writeU16LE(params, 0, REG_PRESENT_CURRENT)
        writeU16LE(params, 2, TELEMETRY_BLOCK_LENGTH)
        return encodePacket(id, INST_READ, params)
    }

    fun decodeTelemetryResponse(packet: Packet): Telemetry? {
        if (packet.params.size < TELEMETRY_BLOCK_LENGTH) return null
        val p = packet.params
        val currentRaw = readI16LE(p, 0) // 126..127 (2.69 mA/unit for XM430)
        val velRaw = readI32LE(p, 2)     // 128..131
        val posRaw = readI32LE(p, 6)     // 132..135
        val voltRaw = readU16LE(p, 18)   // 144..145 (0.1 V)
        val tempC = (p[20].toInt() and 0xFF).toFloat() // 146
        return Telemetry(
            id = packet.id,
            positionTicks = posRaw,
            positionRad = ticksToRad(posRaw),
            velocityRadPs = velRaw * VELOCITY_UNIT_RAD_PS,
            currentMa = currentRaw * 2.69f,
            voltageV = voltRaw * 0.1f,
            temperatureC = tempC,
        )
    }

    fun encodeStatusPacket(id: Int, error: Int, params: ByteArray): ByteArray {
        val body = ByteArray(1 + params.size)
        body[0] = (error and 0xFF).toByte()
        params.copyInto(body, destinationOffset = 1)
        return encodePacket(id, INST_STATUS, body)
    }

    private fun writeU16LE(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    }

    private fun writeI32LE(buf: ByteArray, off: Int, v: Int) {
        buf[off] = (v and 0xFF).toByte()
        buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun readU16LE(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun readI16LE(buf: ByteArray, off: Int): Int = readU16LE(buf, off).toShort().toInt()

    private fun readI32LE(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)
}

/**
 * Stateful streaming parser for Dynamixel Protocol 2.0 packets with CRC-16 check and unstuffing.
 */
class DynamixelPacketParser {
    private var buf = ByteArray(512)
    private var size = 0

    @Synchronized
    fun feed(chunk: ByteArray): List<DynamixelProtocol2.Packet> {
        if (chunk.isEmpty()) return emptyList()
        ensureCapacity(size + chunk.size)
        chunk.copyInto(buf, destinationOffset = size)
        size += chunk.size

        val out = ArrayList<DynamixelProtocol2.Packet>()
        var offset = 0
        while (size - offset >= 10) {
            if ((buf[offset].toInt() and 0xFF) != 0xFF ||
                (buf[offset + 1].toInt() and 0xFF) != 0xFF ||
                (buf[offset + 2].toInt() and 0xFF) != 0xFD ||
                (buf[offset + 3].toInt() and 0xFF) != 0x00
            ) {
                offset++
                continue
            }
            val id = buf[offset + 4].toInt() and 0xFF
            val len = (buf[offset + 5].toInt() and 0xFF) or ((buf[offset + 6].toInt() and 0xFF) shl 8)
            if (len < 3 || len > 1024) {
                offset++
                continue
            }
            val totalLen = 7 + len
            if (size - offset < totalLen) break

            val rxCrc = (buf[offset + totalLen - 2].toInt() and 0xFF) or
                ((buf[offset + totalLen - 1].toInt() and 0xFF) shl 8)
            val expectedCrc = DynamixelProtocol2.crc16(buf, offset, totalLen - 2)
            if (rxCrc != expectedCrc) {
                offset++
                continue
            }

            val stuffedBody = buf.copyOfRange(offset + 7, offset + totalLen - 2)
            val body = DynamixelProtocol2.unstuffBytes(stuffedBody)
            val inst = body[0].toInt() and 0xFF
            if (inst == DynamixelProtocol2.INST_STATUS && body.size >= 2) {
                val err = body[1].toInt() and 0xFF
                val params = body.copyOfRange(2, body.size)
                out.add(DynamixelProtocol2.Packet(id = id, instruction = inst, error = err, params = params))
            } else {
                val params = if (body.size > 1) body.copyOfRange(1, body.size) else ByteArray(0)
                out.add(DynamixelProtocol2.Packet(id = id, instruction = inst, error = 0, params = params))
            }
            offset += totalLen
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
