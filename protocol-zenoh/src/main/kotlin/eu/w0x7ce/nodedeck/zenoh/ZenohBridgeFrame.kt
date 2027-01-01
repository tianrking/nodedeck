package eu.w0x7ce.nodedeck.zenoh

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Operation code for compact LAN TCP/UDP Zenoh bridge frames.
 */
enum class ZenohBridgeOp(val code: Byte) {
    PUT(0x01),
    SUB(0x02),
    ;

    companion object {
        fun fromCode(code: Byte): ZenohBridgeOp = entries.firstOrNull { it.code == code }
            ?: throw IllegalArgumentException("Unknown Zenoh bridge op code: 0x${(code.toInt() and 0xFF).toString(16)}")
    }
}

/**
 * Compact binary frame for `LAN_TCP_BRIDGE` and `LAN_UDP_BRIDGE`.
 *
 * Wire layout (Little-Endian numeric fields):
 * ```
 * [0..1]   magic      : 0x5A 0x4E ("ZN")
 * [2]      op         : 0x01 = PUT, 0x02 = SUB
 * [3..4]   keyLen     : uint16 LE
 * [5..12]  tsNs       : uint64 LE
 * [13..16] payloadLen : uint32 LE
 * [17..]   key        : UTF-8 bytes (keyLen)
 * [..]     payload    : raw bytes (payloadLen)
 * ```
 */
data class ZenohBridgeFrame(
    val op: ZenohBridgeOp,
    val keyExpr: String,
    val timestampNs: Long,
    val payload: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ZenohBridgeFrame) return false
        return op == other.op &&
            keyExpr == other.keyExpr &&
            timestampNs == other.timestampNs &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = op.hashCode()
        result = 31 * result + keyExpr.hashCode()
        result = 31 * result + timestampNs.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

object ZenohBridgeCodec {
    const val MAGIC_0: Byte = 0x5A // 'Z'
    const val MAGIC_1: Byte = 0x4E // 'N'
    const val HEADER_SIZE: Int = 17
    const val MAX_KEY_BYTES: Int = 0xFFFF
    const val MAX_PAYLOAD_BYTES: Int = 16 * 1024 * 1024

    fun encode(frame: ZenohBridgeFrame): ByteArray {
        val keyBytes = frame.keyExpr.encodeToByteArray()
        require(keyBytes.size <= MAX_KEY_BYTES) {
            "Zenoh keyExpr exceeds uint16 max length (${keyBytes.size} > $MAX_KEY_BYTES)"
        }
        require(frame.payload.size <= MAX_PAYLOAD_BYTES) {
            "Zenoh payload exceeds max allowed length (${frame.payload.size} > $MAX_PAYLOAD_BYTES)"
        }

        val totalSize = HEADER_SIZE + keyBytes.size + frame.payload.size
        val out = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(frame.op.code)
        buf.putShort(keyBytes.size.toShort())
        buf.putLong(frame.timestampNs)
        buf.putInt(frame.payload.size)
        buf.put(keyBytes)
        buf.put(frame.payload)
        return out
    }

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ZenohBridgeFrame {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) {
            "Invalid slice: offset=$offset length=$length size=${bytes.size}"
        }
        require(length >= HEADER_SIZE) {
            "Frame too short: expected at least $HEADER_SIZE bytes, got $length"
        }

        val buf = ByteBuffer.wrap(bytes, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        val m0 = buf.get()
        val m1 = buf.get()
        require(m0 == MAGIC_0 && m1 == MAGIC_1) {
            "Invalid Zenoh bridge frame magic: 0x${(m0.toInt() and 0xFF).toString(16)} 0x${(m1.toInt() and 0xFF).toString(16)}"
        }

        val op = ZenohBridgeOp.fromCode(buf.get())
        val keyLen = buf.short.toInt() and 0xFFFF
        val tsNs = buf.long
        val payloadLenUnsigned = buf.int.toLong() and 0xFFFFFFFFL
        require(payloadLenUnsigned <= MAX_PAYLOAD_BYTES) {
            "Payload length exceeds limit: $payloadLenUnsigned > $MAX_PAYLOAD_BYTES"
        }
        val payloadLen = payloadLenUnsigned.toInt()

        val expectedTotal = HEADER_SIZE + keyLen + payloadLen
        require(length >= expectedTotal) {
            "Truncated frame: expected $expectedTotal bytes, got $length"
        }

        val keyBytes = ByteArray(keyLen)
        buf.get(keyBytes)
        val payload = ByteArray(payloadLen)
        buf.get(payload)

        return ZenohBridgeFrame(
            op = op,
            keyExpr = keyBytes.decodeToString(),
            timestampNs = tsNs,
            payload = payload,
        )
    }

    fun writeTo(output: OutputStream, frame: ZenohBridgeFrame) {
        output.write(encode(frame))
        output.flush()
    }

    /**
     * Reads a single framed message from [input].
     * Returns `null` on clean EOF before the start of a frame; throws [EOFException] if truncated mid-frame.
     */
    fun readFrom(input: InputStream): ZenohBridgeFrame? {
        val first = input.read()
        if (first == -1) return null

        val header = ByteArray(HEADER_SIZE)
        header[0] = first.toByte()
        readFully(input, header, 1, HEADER_SIZE - 1)

        require(header[0] == MAGIC_0 && header[1] == MAGIC_1) {
            "Invalid Zenoh bridge frame magic: 0x${(header[0].toInt() and 0xFF).toString(16)} 0x${(header[1].toInt() and 0xFF).toString(16)}"
        }

        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(2)
        val op = ZenohBridgeOp.fromCode(buf.get())
        val keyLen = buf.short.toInt() and 0xFFFF
        val tsNs = buf.long
        val payloadLenUnsigned = buf.int.toLong() and 0xFFFFFFFFL
        require(payloadLenUnsigned <= MAX_PAYLOAD_BYTES) {
            "Payload length exceeds limit: $payloadLenUnsigned > $MAX_PAYLOAD_BYTES"
        }
        val payloadLen = payloadLenUnsigned.toInt()

        val keyBytes = ByteArray(keyLen)
        readFully(input, keyBytes, 0, keyLen)
        val payload = ByteArray(payloadLen)
        readFully(input, payload, 0, payloadLen)

        return ZenohBridgeFrame(
            op = op,
            keyExpr = keyBytes.decodeToString(),
            timestampNs = tsNs,
            payload = payload,
        )
    }

    private fun readFully(input: InputStream, dest: ByteArray, offset: Int, length: Int) {
        var readSoFar = 0
        while (readSoFar < length) {
            val n = input.read(dest, offset + readSoFar, length - readSoFar)
            if (n < 0) {
                throw EOFException("Unexpected EOF while reading Zenoh bridge frame ($readSoFar/$length bytes)")
            }
            readSoFar += n
        }
    }
}
