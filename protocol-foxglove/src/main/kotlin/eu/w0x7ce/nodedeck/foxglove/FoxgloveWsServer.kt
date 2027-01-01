package eu.w0x7ce.nodedeck.foxglove

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.extensions.IExtension
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.protocols.IProtocol
import org.java_websocket.protocols.Protocol
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foxglove WebSocket v1 server compatible with Foxglove Studio and Lichtblick.
 *
 * Negotiates the `foxglove.websocket.v1` subprotocol (with empty-protocol fallback),
 * advertises channels dynamically as topics appear, streams binary Message Data frames
 * to subscribed clients, and supports bidirectional `clientPublish` for `/cmd_vel`.
 */
class FoxgloveWsServer(
    private val nodeBus: NodeBus,
    port: Int = DEFAULT_PORT,
    private val serverName: String = "NodeDeck",
    private val sessionId: String = UUID.randomUUID().toString(),
    private val metadata: Map<String, String> = mapOf(
        "server" to "NodeDeck",
        "protocol" to FoxgloveWireProtocol.SUBPROTOCOL,
    ),
    bindAddress: InetSocketAddress = InetSocketAddress(port),
    private val onClientMessage: ((topic: String, schemaName: String, encoding: String, payload: ByteArray) -> Unit)? = null,
    private val onClientCountChanged: ((Int) -> Unit)? = null,
    private val onRunningChanged: ((Boolean) -> Unit)? = null,
) : WebSocketServer(
    bindAddress,
    listOf<Draft>(
        Draft_6455(
            emptyList<IExtension>(),
            listOf<IProtocol>(
                Protocol(FoxgloveWireProtocol.SUBPROTOCOL),
                Protocol(""),
            ),
        ),
    ),
) {
    private val wireJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private class ClientState {
        // subscriptionId -> serverChannelId
        val subscriptions = ConcurrentHashMap<Int, Int>()

        // clientChannelId -> advertised ClientChannel
        val clientChannels = ConcurrentHashMap<Int, ClientChannel>()
    }

    private val stateLock = Any()
    private val nextChannelId = AtomicInteger(0)
    private val channelsByTopic = ConcurrentHashMap<String, FoxgloveChannel>()
    private val channelsById = ConcurrentHashMap<Int, FoxgloveChannel>()
    private val clients = ConcurrentHashMap<WebSocket, ClientState>()

    private val startedLatch = CountDownLatch(1)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _clientCount = MutableStateFlow(0)
    val clientCount: StateFlow<Int> = _clientCount.asStateFlow()

    init {
        isReuseAddr = true
    }

    /**
     * Starts the server and blocks until the listening socket is bound (useful for ephemeral port `0`).
     * Returns the bound local port.
     */
    fun startAndAwait(timeoutMs: Long = 5_000L): Int {
        start()
        if (!awaitStarted(timeoutMs)) {
            throw IllegalStateException("FoxgloveWsServer failed to bind within ${timeoutMs}ms")
        }
        return port
    }

    fun awaitStarted(timeoutMs: Long = 5_000L): Boolean =
        startedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

    fun advertisedChannels(): List<FoxgloveChannel> =
        channelsById.values.sortedBy { it.id }

    /**
     * Ensures a channel exists for [topic] and advertises it to all connected clients if newly created.
     */
    fun advertiseTopic(
        topic: String,
        schemaName: String? = null,
        encoding: String? = null,
        schema: String? = null,
        schemaEncoding: String? = null,
    ): FoxgloveChannel {
        channelsByTopic[topic]?.let { return it }

        val spec = TopicCatalog.specFor(topic)
        val resolvedEncoding = encoding?.ifBlank { spec.encoding } ?: spec.encoding
        val resolvedSchemaName = schemaName?.ifBlank { spec.schemaName } ?: spec.schemaName
        val resolvedSchema = schema?.ifBlank { spec.schemaJson } ?: spec.schemaJson
        val resolvedSchemaEncoding = schemaEncoding ?: spec.schemaEncoding

        var created: FoxgloveChannel? = null
        var activeConns: List<WebSocket> = emptyList()

        val channel = synchronized(stateLock) {
            channelsByTopic[topic]?.let { return@synchronized it }
            val ch = FoxgloveChannel(
                id = nextChannelId.incrementAndGet(),
                topic = topic,
                encoding = resolvedEncoding,
                schemaName = resolvedSchemaName,
                schema = resolvedSchema,
                schemaEncoding = resolvedSchemaEncoding,
            )
            channelsByTopic[topic] = ch
            channelsById[ch.id] = ch
            created = ch
            activeConns = clients.keys.toList()
            ch
        }

        created?.let { newChannel ->
            if (activeConns.isNotEmpty()) {
                val payload = wireJson.encodeToString(AdvertiseMessage(channels = listOf(newChannel)))
                for (conn in activeConns) {
                    safeSendText(conn, payload)
                }
            }
        }

        return channel
    }

    /**
     * Publishes a [NodeEnvelope] to all clients subscribed to its topic.
     * Dynamically advertises the channel on first sight of the topic.
     */
    fun publish(envelope: NodeEnvelope) {
        val channel = advertiseTopic(
            topic = envelope.topic,
            schemaName = envelope.schemaName,
            encoding = envelope.encoding,
        )

        if (clients.isEmpty()) return

        for ((conn, state) in clients) {
            if (!conn.isOpen) continue
            for ((subId, subscribedChannelId) in state.subscriptions) {
                if (subscribedChannelId == channel.id) {
                    val frame = FoxgloveWireProtocol.encodeServerMessageData(
                        subscriptionId = subId,
                        timestampNs = envelope.publishTimeNs,
                        payload = envelope.payload,
                    )
                    safeSendBinary(conn, frame)
                }
            }
        }
    }

    override fun onStart() {
        _isRunning.value = true
        onRunningChanged?.invoke(true)
        startedLatch.countDown()
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        val serverInfoJson = wireJson.encodeToString(
            ServerInfoMessage(
                name = serverName,
                capabilities = listOf("clientPublish"),
                supportedEncodings = listOf("json"),
                metadata = metadata,
                sessionId = sessionId,
            ),
        )

        val existingChannels: List<FoxgloveChannel>
        val newCount: Int
        synchronized(stateLock) {
            clients[conn] = ClientState()
            newCount = clients.size
            existingChannels = channelsById.values.sortedBy { it.id }
        }

        updateClientCount(newCount)
        safeSendText(conn, serverInfoJson)

        if (existingChannels.isNotEmpty()) {
            val advertiseJson = wireJson.encodeToString(AdvertiseMessage(channels = existingChannels))
            safeSendText(conn, advertiseJson)
        }
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
        val newCount = synchronized(stateLock) {
            clients.remove(conn)
            clients.size
        }
        updateClientCount(newCount)
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        if (conn != null && !conn.isOpen) {
            val newCount = synchronized(stateLock) {
                clients.remove(conn)
                clients.size
            }
            updateClientCount(newCount)
        }
    }

    override fun onMessage(conn: WebSocket, message: String) {
        val root = runCatching { wireJson.parseToJsonElement(message).jsonObject }.getOrNull() ?: return
        val op = root["op"]?.jsonPrimitive?.contentOrNull ?: return
        val state = clients[conn] ?: return

        when (op) {
            "subscribe" -> {
                val msg = runCatching { wireJson.decodeFromString<SubscribeMessage>(message) }.getOrNull() ?: return
                for (sub in msg.subscriptions) {
                    state.subscriptions[sub.id] = sub.channelId
                }
            }

            "unsubscribe" -> {
                val msg = runCatching { wireJson.decodeFromString<UnsubscribeMessage>(message) }.getOrNull() ?: return
                for (subId in msg.subscriptionIds) {
                    state.subscriptions.remove(subId)
                }
            }

            "clientAdvertise" -> {
                val msg = runCatching { wireJson.decodeFromString<ClientAdvertiseMessage>(message) }.getOrNull() ?: return
                for (ch in msg.channels) {
                    state.clientChannels[ch.id] = ch
                }
            }

            "clientUnadvertise" -> {
                val msg = runCatching { wireJson.decodeFromString<ClientUnadvertiseMessage>(message) }.getOrNull() ?: return
                for (channelId in msg.channelIds) {
                    state.clientChannels.remove(channelId)
                }
            }
        }
    }

    override fun onMessage(conn: WebSocket, message: ByteBuffer) {
        val state = clients[conn] ?: return
        val decoded = FoxgloveWireProtocol.decodeClientMessageData(message) ?: return
        val channel = state.clientChannels[decoded.channelId] ?: return

        if (channel.topic == TopicCatalog.CMD_VEL) {
            val cmdVel = parseInboundCmdVel(decoded.payload)
            if (cmdVel != null) {
                nodeBus.emitInboundCmdVel(cmdVel)
            }
        }

        onClientMessage?.invoke(channel.topic, channel.schemaName, channel.encoding, decoded.payload)
    }

    override fun stop(timeout: Int) {
        try {
            super.stop(timeout)
        } finally {
            synchronized(stateLock) {
                clients.clear()
            }
            updateClientCount(0)
            _isRunning.value = false
            onRunningChanged?.invoke(false)
        }
    }

    /**
     * Parses either a ROS `geometry_msgs/Twist` JSON object (`{linear:{x,y,z}, angular:{x,y,z}}`)
     * or a NodeDeck `CmdVelMsg` JSON object (`{linear_x, linear_y, angular_z, ...}`).
     */
    internal fun parseInboundCmdVel(payload: ByteArray): CmdVelMsg? {
        val text = payload.toString(StandardCharsets.UTF_8)
        val obj = runCatching { wireJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null

        val timestamp = parseOptionalTimestamp(obj)
            ?: TimeSyncClock.toFoxgloveTime(nodeBus.clock.nowBoottimeNs())
        val timeoutMs = obj["timeout_ms"]?.jsonPrimitive?.longOrNull ?: 500L
        val source = obj["source"]?.jsonPrimitive?.contentOrNull ?: "foxglove"

        val hasRosTwist = obj["linear"] is JsonObject || obj["angular"] is JsonObject
        return if (hasRosTwist) {
            val linear = obj["linear"] as? JsonObject
            val angular = obj["angular"] as? JsonObject
            CmdVelMsg(
                timestamp = timestamp,
                linear_x = linear?.get("x")?.jsonPrimitive?.doubleOrNull ?: 0.0,
                linear_y = linear?.get("y")?.jsonPrimitive?.doubleOrNull ?: 0.0,
                angular_z = angular?.get("z")?.jsonPrimitive?.doubleOrNull ?: 0.0,
                timeout_ms = timeoutMs,
                source = source,
            )
        } else {
            CmdVelMsg(
                timestamp = timestamp,
                linear_x = obj["linear_x"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                linear_y = obj["linear_y"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                angular_z = obj["angular_z"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
                timeout_ms = timeoutMs,
                source = source,
            )
        }
    }

    private fun parseOptionalTimestamp(obj: JsonObject): FoxgloveTime? {
        val ts = obj["timestamp"] as? JsonObject ?: return null
        val sec = ts["sec"]?.jsonPrimitive?.longOrNull ?: return null
        val nsec = ts["nsec"]?.jsonPrimitive?.longOrNull ?: 0L
        return FoxgloveTime(sec = sec, nsec = nsec)
    }

    private fun updateClientCount(count: Int) {
        _clientCount.value = count
        onClientCountChanged?.invoke(count)
    }

    private fun safeSendText(conn: WebSocket, text: String) {
        if (!conn.isOpen) return
        runCatching { conn.send(text) }
    }

    private fun safeSendBinary(conn: WebSocket, bytes: ByteArray) {
        if (!conn.isOpen) return
        runCatching { conn.send(bytes) }
    }

    companion object {
        const val DEFAULT_PORT = 8765
    }
}
