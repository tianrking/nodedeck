package eu.w0x7ce.nodedeck.zenoh

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.bus.ProtocolAdapter
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

data class ZenohStats(
    val txCount: Long = 0L,
    val rxCount: Long = 0L,
    val droppedByRateLimit: Long = 0L,
    val lastError: String? = null,
    val connected: Boolean = false,
)

/**
 * Zenoh protocol adapter implementing [ProtocolAdapter] over three selectable transports:
 * - [ZenohTransportMode.REST_BRIDGE]: HTTP PUT publish + HTTP GET SSE (`event: PUT`) subscription
 * - [ZenohTransportMode.LAN_TCP_BRIDGE]: compact binary framed TCP pub/sub
 * - [ZenohTransportMode.LAN_UDP_BRIDGE]: compact binary framed UDP datagrams
 */
class ZenohProtocolAdapter(
    private val nodeBus: NodeBus,
    val config: ZenohConfig = ZenohConfig(),
    private val okHttpClient: OkHttpClient? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val autoCollectBus: Boolean = false,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) : ProtocolAdapter {

    override val name: String = "zenoh"

    val mapper: ZenohKeyExprMapper = ZenohKeyExprMapper(
        profile = config.namespaceProfile,
        robotId = config.robotId,
    )

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _stats = MutableStateFlow(ZenohStats())
    val stats: StateFlow<ZenohStats> = _stats.asStateFlow()

    private val lifecycleLock = Any()
    private val tcpConnectLock = Any()
    private val tcpWriteLock = Any()
    private val udpLock = Any()

    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var coalescer: TopicRateCoalescer? = null

    @Volatile private var httpClient: OkHttpClient? = null
    @Volatile private var sseClient: OkHttpClient? = null
    private val activeSseCalls = mutableListOf<Call>()

    @Volatile private var tcpSocket: Socket? = null
    @Volatile private var tcpOutput: BufferedOutputStream? = null

    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var udpRemoteAddress: InetAddress? = null

    // Tracks the most recent inbound cmd_vel emitted into NodeBus to suppress loopback echoes.
    private data class InboundEchoGuard(val cmd: CmdVelMsg, val atMs: Long)
    @Volatile private var lastInboundCmd: InboundEchoGuard? = null

    override fun start() {
        synchronized(lifecycleLock) {
            if (_isRunning.value) return
            _isRunning.value = true

            val adapterScope = CoroutineScope(SupervisorJob() + dispatcher)
            scope = adapterScope

            coalescer = TopicRateCoalescer(
                minIntervalProvider = { topic -> config.minIntervalMsFor(topic) },
                scope = adapterScope,
                onDropped = {
                    _stats.update { it.copy(droppedByRateLimit = it.droppedByRateLimit + 1L) }
                },
                onEmit = { env ->
                    transmitEnvelope(env)
                },
                nowMs = nowMs,
            )

            when (config.mode) {
                ZenohTransportMode.REST_BRIDGE -> startRestBridge(adapterScope)
                ZenohTransportMode.LAN_TCP_BRIDGE -> startTcpBridge(adapterScope)
                ZenohTransportMode.LAN_UDP_BRIDGE -> startUdpBridge(adapterScope)
            }

            if (autoCollectBus) {
                adapterScope.launch {
                    nodeBus.envelopes.collect { envelope ->
                        onEnvelope(envelope)
                    }
                }
            }
        }
    }

    override fun stop() {
        synchronized(lifecycleLock) {
            if (!_isRunning.value) return
            _isRunning.value = false

            coalescer?.cancelAll()
            coalescer = null

            synchronized(activeSseCalls) {
                activeSseCalls.forEach { runCatching { it.cancel() } }
                activeSseCalls.clear()
            }

            closeTcpSocket()
            closeUdpSocket()

            scope?.cancel()
            scope = null

            if (okHttpClient == null) {
                httpClient?.connectionPool?.evictAll()
                sseClient?.connectionPool?.evictAll()
                httpClient = null
                sseClient = null
            }

            _stats.update { it.copy(connected = false) }
        }
    }

    override suspend fun onEnvelope(envelope: NodeEnvelope) {
        if (!_isRunning.value) return
        if (isInboundCmdVelEcho(envelope)) return
        val activeCoalescer = coalescer ?: return
        activeCoalescer.submit(envelope)
    }

    private fun isInboundCmdVelEcho(envelope: NodeEnvelope): Boolean {
        if (envelope.topic != TopicCatalog.CMD_VEL) return false
        val guard = lastInboundCmd ?: return false
        val decoded = envelope.decoded as? CmdVelMsg ?: return false
        val ageMs = nowMs() - guard.atMs
        return ageMs in 0..ECHO_SUPPRESSION_WINDOW_MS && decoded == guard.cmd
    }

    private suspend fun transmitEnvelope(envelope: NodeEnvelope) {
        if (!_isRunning.value) return
        val keyExpr = try {
            mapper.toKeyExpr(envelope.topic)
        } catch (e: IllegalArgumentException) {
            recordError("Invalid topic '${envelope.topic}': ${e.message}")
            return
        }

        when (config.mode) {
            ZenohTransportMode.REST_BRIDGE -> sendRestPut(keyExpr, envelope)
            ZenohTransportMode.LAN_TCP_BRIDGE -> sendTcpPut(keyExpr, envelope)
            ZenohTransportMode.LAN_UDP_BRIDGE -> sendUdpPut(keyExpr, envelope)
        }
    }

    // -------------------------------------------------------------------------
    // REST_BRIDGE (zenohd + zenoh-plugin-rest)
    // -------------------------------------------------------------------------

    private fun startRestBridge(adapterScope: CoroutineScope) {
        val base = okHttpClient ?: OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(config.readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()

        httpClient = base
        sseClient = base.newBuilder()
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .build()

        val subscribeTopics = buildSubscribeTopics()
        for (topic in subscribeTopics) {
            val keyExpr = mapper.toKeyExpr(topic)
            adapterScope.launch {
                runRestSseLoop(keyExpr)
            }
        }
    }

    private suspend fun sendRestPut(keyExpr: String, envelope: NodeEnvelope) {
        val client = httpClient ?: return
        val url = "${config.restBaseUrl}/$keyExpr"
        val mediaType = if (envelope.encoding.equals("json", ignoreCase = true)) {
            JSON_MEDIA_TYPE
        } else {
            OCTET_MEDIA_TYPE
        }

        val request = Request.Builder()
            .url(url)
            .put(envelope.payload.toRequestBody(mediaType))
            .header(HEADER_TIMESTAMP_NS, envelope.publishTimeNs.toString())
            .header(HEADER_SCHEMA, envelope.schemaName)
            .build()

        withContext(dispatcher) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        _stats.update {
                            it.copy(
                                txCount = it.txCount + 1L,
                                connected = true,
                                lastError = null,
                            )
                        }
                    } else {
                        recordError("REST PUT $keyExpr failed with HTTP ${response.code}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (_isRunning.value) {
                    recordError("REST PUT $keyExpr error: ${e.message}")
                }
            }
        }
    }

    private suspend fun runRestSseLoop(keyExpr: String) {
        val url = "${config.restBaseUrl}/$keyExpr"
        while (_isRunning.value) {
            val client = sseClient ?: return
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-cache")
                .build()

            val call = client.newCall(request)
            synchronized(activeSseCalls) {
                activeSseCalls.add(call)
            }

            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        recordError("REST SSE $keyExpr failed with HTTP ${response.code}", markDisconnected = true)
                    } else {
                        _stats.update { it.copy(connected = true, lastError = null) }
                        val body = response.body
                        if (body != null) {
                            BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                                readSseStream(reader, keyExpr)
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (_isRunning.value) {
                    recordError("REST SSE $keyExpr error: ${e.message}", markDisconnected = true)
                }
            } finally {
                synchronized(activeSseCalls) {
                    activeSseCalls.remove(call)
                }
            }

            if (_isRunning.value) {
                delay(config.reconnectDelayMs)
            }
        }
    }

    private fun readSseStream(reader: BufferedReader, defaultKeyExpr: String) {
        var eventType: String? = null
        val dataLines = StringBuilder()

        while (_isRunning.value) {
            val line = reader.readLine() ?: break
            when {
                line.isEmpty() -> {
                    if (dataLines.isNotEmpty()) {
                        dispatchSseEvent(eventType, dataLines.toString(), defaultKeyExpr)
                        dataLines.setLength(0)
                    }
                    eventType = null
                }

                line.startsWith(':') -> {
                    // SSE keepalive/comment line; ignore
                }

                line.startsWith("event:") -> {
                    eventType = line.substring(6).removePrefix(" ").trim()
                }

                line.startsWith("data:") -> {
                    if (dataLines.isNotEmpty()) {
                        dataLines.append('\n')
                    }
                    dataLines.append(line.substring(5).removePrefix(" "))
                }
            }
        }
    }

    private fun dispatchSseEvent(eventType: String?, rawData: String, defaultKeyExpr: String) {
        // Zenoh REST emits `event: PUT` (also tolerate missing `event:` field for simple SSE servers)
        if (eventType != null && !eventType.equals("PUT", ignoreCase = true)) {
            return
        }

        val parsed = runCatching { nodeBus.json.parseToJsonElement(rawData) }.getOrNull()
        if (parsed is JsonObject && parsed.containsKey("value")) {
            val keyExpr = (parsed["key"] as? JsonPrimitive)?.contentOrNull ?: defaultKeyExpr
            val valueElem = parsed["value"] ?: return
            handleInboundJsonElement(keyExpr, valueElem)
        } else if (parsed != null) {
            handleInboundJsonElement(defaultKeyExpr, parsed)
        } else {
            handleInboundRawPayload(
                keyExpr = defaultKeyExpr,
                payload = rawData.encodeToByteArray(),
                timestampNs = nodeBus.clock.nowBoottimeNs(),
            )
        }
    }

    // -------------------------------------------------------------------------
    // LAN_TCP_BRIDGE (compact binary framed TCP)
    // -------------------------------------------------------------------------

    private fun startTcpBridge(adapterScope: CoroutineScope) {
        adapterScope.launch {
            while (isActive && _isRunning.value) {
                try {
                    val socket = ensureTcpSocket()
                    val input = BufferedInputStream(socket.getInputStream())
                    while (isActive && _isRunning.value) {
                        val frame = ZenohBridgeCodec.readFrom(input) ?: break
                        if (frame.op == ZenohBridgeOp.PUT) {
                            handleInboundRawPayload(
                                keyExpr = frame.keyExpr,
                                payload = frame.payload,
                                timestampNs = frame.timestampNs,
                            )
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (_isRunning.value) {
                        recordError("TCP bridge error: ${e.message}", markDisconnected = true)
                    }
                } finally {
                    closeTcpSocket()
                }

                if (_isRunning.value) {
                    _stats.update { it.copy(connected = false) }
                    delay(config.reconnectDelayMs)
                }
            }
        }
    }

    private fun ensureTcpSocket(): Socket {
        val existing = tcpSocket
        if (existing != null && !existing.isClosed && existing.isConnected) {
            return existing
        }

        return synchronized(tcpConnectLock) {
            val recheck = tcpSocket
            if (recheck != null && !recheck.isClosed && recheck.isConnected) {
                return@synchronized recheck
            }

            val socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(
                InetSocketAddress(config.endpointHost, config.endpointPort),
                config.connectTimeoutMs.toInt(),
            )
            if (!_isRunning.value) {
                runCatching { socket.close() }
                throw IOException("Adapter stopped during TCP connect")
            }
            val output = BufferedOutputStream(socket.getOutputStream())
            tcpSocket = socket
            tcpOutput = output

            synchronized(tcpWriteLock) {
                for (topic in buildSubscribeTopics()) {
                    val subFrame = ZenohBridgeFrame(
                        op = ZenohBridgeOp.SUB,
                        keyExpr = mapper.toKeyExpr(topic),
                        timestampNs = nodeBus.clock.nowBoottimeNs(),
                        payload = ByteArray(0),
                    )
                    ZenohBridgeCodec.writeTo(output, subFrame)
                }
            }

            _stats.update { it.copy(connected = true, lastError = null) }
            socket
        }
    }

    private suspend fun sendTcpPut(keyExpr: String, envelope: NodeEnvelope) {
        val frame = ZenohBridgeFrame(
            op = ZenohBridgeOp.PUT,
            keyExpr = keyExpr,
            timestampNs = envelope.publishTimeNs,
            payload = envelope.payload,
        )

        withContext(dispatcher) {
            try {
                ensureTcpSocket()
                val out = tcpOutput ?: throw IOException("TCP output stream not available")
                synchronized(tcpWriteLock) {
                    ZenohBridgeCodec.writeTo(out, frame)
                }
                _stats.update {
                    it.copy(
                        txCount = it.txCount + 1L,
                        connected = true,
                        lastError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                closeTcpSocket()
                if (_isRunning.value) {
                    recordError("TCP PUT $keyExpr error: ${e.message}", markDisconnected = true)
                }
            }
        }
    }

    private fun closeTcpSocket() {
        synchronized(tcpConnectLock) {
            runCatching { tcpOutput?.close() }
            runCatching { tcpSocket?.close() }
            tcpOutput = null
            tcpSocket = null
        }
    }

    // -------------------------------------------------------------------------
    // LAN_UDP_BRIDGE (compact binary framed UDP datagrams)
    // -------------------------------------------------------------------------

    private fun startUdpBridge(adapterScope: CoroutineScope) {
        adapterScope.launch {
            try {
                val socket = ensureUdpSocket()
                val remoteAddr = udpRemoteAddress ?: InetAddress.getByName(config.endpointHost)

                for (topic in buildSubscribeTopics()) {
                    val subBytes = ZenohBridgeCodec.encode(
                        ZenohBridgeFrame(
                            op = ZenohBridgeOp.SUB,
                            keyExpr = mapper.toKeyExpr(topic),
                            timestampNs = nodeBus.clock.nowBoottimeNs(),
                            payload = ByteArray(0),
                        ),
                    )
                    val packet = DatagramPacket(subBytes, subBytes.size, remoteAddr, config.endpointPort)
                    synchronized(udpLock) {
                        socket.send(packet)
                    }
                }

                val rxBuf = ByteArray(MAX_UDP_DATAGRAM_BYTES)
                while (isActive && _isRunning.value) {
                    val packet = DatagramPacket(rxBuf, rxBuf.size)
                    socket.receive(packet)
                    val frame = runCatching {
                        ZenohBridgeCodec.decode(packet.data, packet.offset, packet.length)
                    }.getOrNull() ?: continue

                    if (frame.op == ZenohBridgeOp.PUT) {
                        handleInboundRawPayload(
                            keyExpr = frame.keyExpr,
                            payload = frame.payload,
                            timestampNs = frame.timestampNs,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (_isRunning.value) {
                    recordError("UDP bridge error: ${e.message}", markDisconnected = true)
                }
            }
        }
    }

    private fun ensureUdpSocket(): DatagramSocket {
        val existing = udpSocket
        if (existing != null && !existing.isClosed) {
            return existing
        }

        return synchronized(udpLock) {
            val recheck = udpSocket
            if (recheck != null && !recheck.isClosed) {
                return@synchronized recheck
            }
            val socket = DatagramSocket()
            udpRemoteAddress = InetAddress.getByName(config.endpointHost)
            udpSocket = socket
            _stats.update { it.copy(connected = true, lastError = null) }
            socket
        }
    }

    private suspend fun sendUdpPut(keyExpr: String, envelope: NodeEnvelope) {
        val frame = ZenohBridgeFrame(
            op = ZenohBridgeOp.PUT,
            keyExpr = keyExpr,
            timestampNs = envelope.publishTimeNs,
            payload = envelope.payload,
        )
        val encoded = ZenohBridgeCodec.encode(frame)
        if (encoded.size > MAX_UDP_DATAGRAM_BYTES) {
            recordError("UDP payload too large (${encoded.size} > $MAX_UDP_DATAGRAM_BYTES bytes) for $keyExpr")
            return
        }

        withContext(dispatcher) {
            try {
                val socket = ensureUdpSocket()
                val remoteAddr = udpRemoteAddress ?: InetAddress.getByName(config.endpointHost)
                val packet = DatagramPacket(encoded, encoded.size, remoteAddr, config.endpointPort)
                synchronized(udpLock) {
                    socket.send(packet)
                }
                _stats.update {
                    it.copy(
                        txCount = it.txCount + 1L,
                        connected = true,
                        lastError = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (_isRunning.value) {
                    recordError("UDP PUT $keyExpr error: ${e.message}")
                }
            }
        }
    }

    private fun closeUdpSocket() {
        synchronized(udpLock) {
            runCatching { udpSocket?.close() }
            udpSocket = null
            udpRemoteAddress = null
        }
    }

    // -------------------------------------------------------------------------
    // Inbound routing & CmdVel decoding
    // -------------------------------------------------------------------------

    private fun buildSubscribeTopics(): List<String> {
        val topics = LinkedHashSet<String>()
        if (config.subscribeCmdVel) {
            topics.add(TopicCatalog.CMD_VEL)
        }
        topics.addAll(config.additionalSubscribeTopics)
        return topics.toList()
    }

    private fun handleInboundJsonElement(keyExpr: String, valueElem: JsonElement) {
        val resolvedElem = if (valueElem is JsonPrimitive && valueElem.isString) {
            runCatching { nodeBus.json.parseToJsonElement(valueElem.content) }.getOrElse { valueElem }
        } else {
            valueElem
        }

        val topic = mapper.toTopic(keyExpr)
        val isCmdVel = topic == TopicCatalog.CMD_VEL || keyExpr == mapper.cmdVelKeyExpr()
        if (isCmdVel) {
            val cmd = parseCmdVel(resolvedElem)
            if (cmd != null) {
                emitCmdVelFromZenoh(cmd)
            } else {
                recordError("Failed to parse inbound Zenoh cmd_vel payload on $keyExpr")
            }
            return
        }

        val bytes = resolvedElem.toString().encodeToByteArray()
        handleInboundRawPayload(
            keyExpr = keyExpr,
            payload = bytes,
            timestampNs = nodeBus.clock.nowBoottimeNs(),
        )
    }

    private fun handleInboundRawPayload(keyExpr: String, payload: ByteArray, timestampNs: Long) {
        val topic = mapper.toTopic(keyExpr)
        val isCmdVel = topic == TopicCatalog.CMD_VEL || keyExpr == mapper.cmdVelKeyExpr()
        if (isCmdVel) {
            val element = runCatching {
                nodeBus.json.parseToJsonElement(payload.decodeToString())
            }.getOrNull()
            val cmd = element?.let { parseCmdVel(it) }
            if (cmd != null) {
                emitCmdVelFromZenoh(cmd)
            } else {
                recordError("Failed to decode inbound Zenoh cmd_vel bytes on $keyExpr")
            }
            return
        }

        _stats.update { it.copy(rxCount = it.rxCount + 1L) }
        if (topic != null) {
            val spec = TopicCatalog.specFor(topic)
            nodeBus.publishRaw(
                topic = topic,
                schemaName = spec.schemaName,
                encoding = spec.encoding,
                payload = payload,
                publishTimeNs = if (timestampNs > 0L) timestampNs else nodeBus.clock.nowBoottimeNs(),
            )
        }
    }

    private fun emitCmdVelFromZenoh(cmd: CmdVelMsg) {
        _stats.update { it.copy(rxCount = it.rxCount + 1L) }
        lastInboundCmd = InboundEchoGuard(cmd, nowMs())
        nodeBus.emitInboundCmdVel(cmd)
    }

    private fun parseCmdVel(element: JsonElement): CmdVelMsg? {
        val obj = when (element) {
            is JsonObject -> element
            is JsonPrimitive -> if (element.isString) {
                runCatching { nodeBus.json.parseToJsonElement(element.content).jsonObject }.getOrNull()
            } else {
                null
            }
            else -> null
        } ?: return null

        // Unwrap nested Zenoh REST envelope if present
        if (obj.containsKey("value") && !obj.containsKey("linear_x") && !obj.containsKey("linear")) {
            return obj["value"]?.let { parseCmdVel(it) }
        }

        // 1. Canonical NodeDeck CmdVelMsg JSON
        if (obj.containsKey("timestamp")) {
            runCatching {
                return nodeBus.json.decodeFromJsonElement(CmdVelMsg.serializer(), obj)
            }
        }

        val nowTs = TimeSyncClock.toFoxgloveTime(nodeBus.clock.nowBoottimeNs())

        // 2. ROS 2 geometry_msgs/Twist JSON: {"linear":{"x":...,"y":...},"angular":{"z":...}}
        val linearObj = obj["linear"] as? JsonObject
        val angularObj = obj["angular"] as? JsonObject
        if (linearObj != null || angularObj != null) {
            return CmdVelMsg(
                timestamp = nowTs,
                linear_x = (linearObj?.get("x") as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                linear_y = (linearObj?.get("y") as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                angular_z = (angularObj?.get("z") as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                timeout_ms = (obj["timeout_ms"] as? JsonPrimitive)?.longOrNull ?: 500L,
                source = (obj["source"] as? JsonPrimitive)?.contentOrNull ?: "zenoh_ros2",
            )
        }

        // 3. Partial NodeDeck CmdVelMsg JSON without timestamp
        if (obj.containsKey("linear_x") || obj.containsKey("linear_y") || obj.containsKey("angular_z")) {
            return CmdVelMsg(
                timestamp = nowTs,
                linear_x = (obj["linear_x"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                linear_y = (obj["linear_y"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                angular_z = (obj["angular_z"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                timeout_ms = (obj["timeout_ms"] as? JsonPrimitive)?.longOrNull ?: 500L,
                source = (obj["source"] as? JsonPrimitive)?.contentOrNull ?: "zenoh",
            )
        }

        return null
    }

    private fun recordError(message: String, markDisconnected: Boolean = false) {
        _stats.update { current ->
            current.copy(
                lastError = message,
                connected = if (markDisconnected) false else current.connected,
            )
        }
    }

    companion object {
        const val HEADER_TIMESTAMP_NS: String = "X-NodeDeck-Timestamp-Ns"
        const val HEADER_SCHEMA: String = "X-NodeDeck-Schema"
        private const val MAX_UDP_DATAGRAM_BYTES: Int = 65_507
        private const val ECHO_SUPPRESSION_WINDOW_MS: Long = 250L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}
