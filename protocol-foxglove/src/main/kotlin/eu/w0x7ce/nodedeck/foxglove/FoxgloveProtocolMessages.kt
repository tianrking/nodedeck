package eu.w0x7ce.nodedeck.foxglove

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Foxglove WebSocket v1 wire-protocol message definitions and binary frame codecs.
 * Spec: https://github.com/foxglove/ws-protocol/blob/main/docs/spec.md
 */
object FoxgloveWireProtocol {
    const val SUBPROTOCOL = "foxglove.websocket.v1"

    // Server -> Client binary opcodes
    const val SERVER_OP_MESSAGE_DATA: Byte = 0x01

    // Client -> Server binary opcodes
    const val CLIENT_OP_MESSAGE_DATA: Int = 0x01

    /**
     * Encodes a Server -> Client binary Message Data frame:
     * `[opcode=0x01 (1B)] [subscriptionId (uint32 LE)] [timestampNs (uint64 LE)] [payload bytes]`
     */
    fun encodeServerMessageData(
        subscriptionId: Int,
        timestampNs: Long,
        payload: ByteArray,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(1 + 4 + 8 + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(SERVER_OP_MESSAGE_DATA)
        buffer.putInt(subscriptionId)
        buffer.putLong(timestampNs)
        buffer.put(payload)
        return buffer.array()
    }

    /**
     * Encodes a Client -> Server binary Client Message Data frame:
     * `[opcode=0x01 (1B)] [channelId (uint32 LE)] [payload bytes]`
     */
    fun encodeClientMessageData(
        channelId: Int,
        payload: ByteArray,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(1 + 4 + payload.size)
            .order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(CLIENT_OP_MESSAGE_DATA.toByte())
        buffer.putInt(channelId)
        buffer.put(payload)
        return buffer.array()
    }

    data class ClientBinaryMessage(
        val channelId: Int,
        val payload: ByteArray,
    )

    /**
     * Decodes a Client -> Server binary Message Data frame, returning null if opcode != 0x01 or truncated.
     */
    fun decodeClientMessageData(buffer: ByteBuffer): ClientBinaryMessage? {
        val view = buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        if (view.remaining() < 5) return null
        val opcode = view.get().toInt() and 0xFF
        if (opcode != CLIENT_OP_MESSAGE_DATA) return null
        val channelId = view.int
        val payload = ByteArray(view.remaining())
        view.get(payload)
        return ClientBinaryMessage(channelId = channelId, payload = payload)
    }
}

@Serializable
data class ServerInfoMessage(
    val op: String = "serverInfo",
    val name: String,
    val capabilities: List<String>,
    val supportedEncodings: List<String>,
    val metadata: Map<String, String> = emptyMap(),
    val sessionId: String,
)

@Serializable
data class FoxgloveChannel(
    val id: Int,
    val topic: String,
    val encoding: String,
    val schemaName: String,
    val schema: String,
    val schemaEncoding: String = "jsonschema",
)

@Serializable
data class AdvertiseMessage(
    val op: String = "advertise",
    val channels: List<FoxgloveChannel>,
)

@Serializable
data class UnadvertiseMessage(
    val op: String = "unadvertise",
    val channelIds: List<Int>,
)

@Serializable
data class ClientSubscription(
    val id: Int,
    val channelId: Int,
)

@Serializable
data class SubscribeMessage(
    val op: String = "subscribe",
    val subscriptions: List<ClientSubscription>,
)

@Serializable
data class UnsubscribeMessage(
    val op: String = "unsubscribe",
    val subscriptionIds: List<Int>,
)

@Serializable
data class ClientChannel(
    val id: Int,
    val topic: String,
    val encoding: String = "json",
    val schemaName: String = "",
)

@Serializable
data class ClientAdvertiseMessage(
    val op: String = "clientAdvertise",
    val channels: List<ClientChannel>,
)

@Serializable
data class ClientUnadvertiseMessage(
    val op: String = "clientUnadvertise",
    val channelIds: List<Int>,
)
