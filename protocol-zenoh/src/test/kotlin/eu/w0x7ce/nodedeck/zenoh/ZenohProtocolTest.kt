package eu.w0x7ce.nodedeck.zenoh

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZenohProtocolTest {

    @Test
    fun `key expression mapper supports NODEDECK_STANDARD and ROS2_ZENOH_BRIDGE profiles`() {
        val standard = ZenohKeyExprMapper(
            profile = ZenohNamespaceProfile.NODEDECK_STANDARD,
            robotId = "rover01",
        )
        assertEquals("nodedeck/rover01/imu/data_raw", standard.toKeyExpr(TopicCatalog.IMU_RAW))
        assertEquals("nodedeck/rover01/imu/data_raw", standard.toKeyExpr("imu/data_raw"))
        assertEquals("nodedeck/rover01/cmd_vel", standard.cmdVelKeyExpr())
        assertEquals(TopicCatalog.IMU_RAW, standard.toTopic("nodedeck/rover01/imu/data_raw"))
        assertEquals(TopicCatalog.CMD_VEL, standard.toTopic("nodedeck/rover01/cmd_vel"))
        assertNull(standard.toTopic("nodedeck/rover02/imu/data_raw"))
        assertNull(standard.toTopic("rt/imu/data_raw"))

        val ros2 = ZenohKeyExprMapper(
            profile = ZenohNamespaceProfile.ROS2_ZENOH_BRIDGE,
            robotId = "rover01",
        )
        assertEquals("rt/imu/data_raw", ros2.toKeyExpr(TopicCatalog.IMU_RAW))
        assertEquals("rt/cmd_vel", ros2.cmdVelKeyExpr())
        assertEquals(TopicCatalog.IMU_RAW, ros2.toTopic("rt/imu/data_raw"))
        assertEquals(TopicCatalog.CMD_VEL, ros2.toTopic("rt/cmd_vel"))
        assertNull(ros2.toTopic("nodedeck/rover01/imu/data_raw"))
    }

    @Test
    fun `key expression validation rejects malformed key expressions and segments`() {
        assertTrue(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/imu/data_raw"))
        assertTrue(ZenohKeyExprMapper.isValidKeyExpr("rt/cmd_vel"))

        assertFalse(ZenohKeyExprMapper.isValidKeyExpr(""))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("/nodedeck/rover01/imu"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/imu/"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck//imu"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover 01/imu"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/imu?raw"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/imu#frag"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/*"))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/../imu"))

        assertTrue(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/rover01/*", allowWildcards = true))
        assertTrue(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/**", allowWildcards = true))
        assertFalse(ZenohKeyExprMapper.isValidKeyExpr("nodedeck/**/**", allowWildcards = true))

        assertFailsWith<IllegalArgumentException> {
            ZenohKeyExprMapper(robotId = "bad/id")
        }
        val mapper = ZenohKeyExprMapper()
        assertFailsWith<IllegalArgumentException> {
            mapper.toKeyExpr("/imu//bad")
        }
    }

    @Test
    fun `REST_BRIDGE end-to-end PUT publish and SSE cmd_vel subscription with local ServerSocket`() = runBlocking {
        val bus = NodeBus()
        val capturedPuts = CopyOnWriteArrayList<CapturedHttpPut>()
        val sseSubscribed = CountDownLatch(1)
        val serverRunning = AtomicBoolean(true)
        val serverSockets = CopyOnWriteArrayList<Socket>()

        val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort

        val expectedCmd = CmdVelMsg(
            timestamp = FoxgloveTime(sec = 42L, nsec = 123_456L),
            linear_x = 0.75,
            linear_y = -0.1,
            angular_z = 0.35,
            timeout_ms = 400L,
            source = "zenoh_rest_test",
        )
        val expectedCmdJson = bus.json.encodeToString(CmdVelMsg.serializer(), expectedCmd)

        val acceptThread = thread(isDaemon = true, name = "mock-zenoh-rest-accept") {
            while (serverRunning.get() && !serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                serverSockets.add(client)
                thread(isDaemon = true, name = "mock-zenoh-rest-worker") {
                    handleMockRestClient(
                        socket = client,
                        capturedPuts = capturedPuts,
                        sseSubscribed = sseSubscribed,
                        sseCmdKeyExpr = "nodedeck/rover01/cmd_vel",
                        sseCmdJson = expectedCmdJson,
                        serverRunning = serverRunning,
                    )
                }
            }
        }

        val collectorReady = CompletableDeferred<Unit>()
        val receivedCmd = CompletableDeferred<CmdVelMsg>()
        val collectorJob = launch(Dispatchers.Default) {
            bus.inboundCmdVel
                .onSubscription { collectorReady.complete(Unit) }
                .collect { cmd ->
                    if (!receivedCmd.isCompleted) {
                        receivedCmd.complete(cmd)
                    }
                }
        }
        collectorReady.await()

        val adapter = ZenohProtocolAdapter(
            nodeBus = bus,
            config = ZenohConfig(
                mode = ZenohTransportMode.REST_BRIDGE,
                endpointHost = "127.0.0.1",
                endpointPort = port,
                robotId = "rover01",
                namespaceProfile = ZenohNamespaceProfile.NODEDECK_STANDARD,
                perTopicMinIntervalMs = emptyMap(),
                reconnectDelayMs = 100L,
            ),
        )

        try {
            adapter.start()
            assertTrue(adapter.isRunning.value)
            assertTrue(sseSubscribed.await(5, TimeUnit.SECONDS), "SSE client did not subscribe in time")

            // Verify inbound SSE cmd_vel reached NodeBus.inboundCmdVel
            val inbound = withTimeout(5_000L) { receivedCmd.await() }
            assertEquals(expectedCmd.linear_x, inbound.linear_x, 1e-9)
            assertEquals(expectedCmd.linear_y, inbound.linear_y, 1e-9)
            assertEquals(expectedCmd.angular_z, inbound.angular_z, 1e-9)
            assertEquals(expectedCmd.timeout_ms, inbound.timeout_ms)
            assertEquals(expectedCmd.source, inbound.source)

            // Publish an IMU envelope via adapter.onEnvelope(...) and verify HTTP PUT
            val imu = ImuRawMsg(
                timestamp = FoxgloveTime(sec = 100L, nsec = 500L),
                accel = Vec3(0.1, -0.2, 9.81),
                gyro = Vec3(0.01, 0.02, -0.03),
            )
            val imuBytes = bus.json.encodeToString(ImuRawMsg.serializer(), imu).encodeToByteArray()
            val publishTsNs = 100_000_000_500L
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_RAW,
                    schemaName = "nodedeck.ImuRaw",
                    encoding = "json",
                    publishTimeNs = publishTsNs,
                    logTimeNs = publishTsNs + 1000L,
                    payload = imuBytes,
                    decoded = imu,
                ),
            )

            assertEquals(1, capturedPuts.size)
            val put = capturedPuts.first()
            assertEquals("PUT", put.method)
            assertEquals("/nodedeck/rover01/imu/data_raw", put.path)
            assertTrue(
                put.headers["content-type"]?.startsWith("application/json") == true,
                "Expected application/json Content-Type, got ${put.headers["content-type"]}",
            )
            assertEquals(publishTsNs.toString(), put.headers["x-nodedeck-timestamp-ns"])
            assertEquals("nodedeck.ImuRaw", put.headers["x-nodedeck-schema"])

            val decodedImu = bus.json.decodeFromString(ImuRawMsg.serializer(), put.body.decodeToString())
            assertEquals(imu, decodedImu)

            val stats = adapter.stats.value
            assertEquals(1L, stats.txCount)
            assertEquals(1L, stats.rxCount)
            assertEquals(0L, stats.droppedByRateLimit)
            assertTrue(stats.connected)
            assertNull(stats.lastError)
        } finally {
            adapter.stop()
            collectorJob.cancel()
            serverRunning.set(false)
            serverSockets.forEach { runCatching { it.close() } }
            runCatching { serverSocket.close() }
            acceptThread.join(2_000L)
        }
    }

    @Test
    fun `LAN_TCP_BRIDGE binary frame codec matches exact wire format and round-trips`() {
        val payload = """{"linear_x":0.42}""".encodeToByteArray()
        val original = ZenohBridgeFrame(
            op = ZenohBridgeOp.PUT,
            keyExpr = "nodedeck/rover01/cmd_vel",
            timestampNs = 0x0102030405060708L,
            payload = payload,
        )

        val encoded = ZenohBridgeCodec.encode(original)
        val keyBytes = original.keyExpr.encodeToByteArray()
        assertEquals(ZenohBridgeCodec.HEADER_SIZE + keyBytes.size + payload.size, encoded.size)

        // Check exact wire header bytes
        assertEquals(0x5A.toByte(), encoded[0]) // 'Z'
        assertEquals(0x4E.toByte(), encoded[1]) // 'N'
        assertEquals(0x01.toByte(), encoded[2]) // PUT

        val headerBuf = ByteBuffer.wrap(encoded, 3, 14).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(keyBytes.size, headerBuf.short.toInt() and 0xFFFF)
        assertEquals(0x0102030405060708L, headerBuf.long)
        assertEquals(payload.size, headerBuf.int)

        // Byte-array decode round-trip
        val decoded = ZenohBridgeCodec.decode(encoded)
        assertEquals(original, decoded)

        // Stream writeTo / readFrom with multiple back-to-back frames + clean EOF
        val subFrame = ZenohBridgeFrame(
            op = ZenohBridgeOp.SUB,
            keyExpr = "rt/cmd_vel",
            timestampNs = 999_999L,
            payload = ByteArray(0),
        )
        val baos = ByteArrayOutputStream()
        ZenohBridgeCodec.writeTo(baos, subFrame)
        ZenohBridgeCodec.writeTo(baos, original)

        val bais = ByteArrayInputStream(baos.toByteArray())
        assertEquals(subFrame, ZenohBridgeCodec.readFrom(bais))
        assertEquals(original, ZenohBridgeCodec.readFrom(bais))
        assertNull(ZenohBridgeCodec.readFrom(bais))

        // Invalid magic fails fast
        val corrupted = encoded.copyOf()
        corrupted[0] = 0x00
        assertFailsWith<IllegalArgumentException> {
            ZenohBridgeCodec.decode(corrupted)
        }
    }

    @Test
    fun `LAN_TCP_BRIDGE end-to-end streaming and rate-limit coalescing`() = runBlocking {
        val bus = NodeBus()
        val serverFrames = CopyOnWriteArrayList<ZenohBridgeFrame>()
        val subReceivedLatch = CountDownLatch(1)
        val serverRunning = AtomicBoolean(true)

        val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort

        val serverThread = thread(isDaemon = true, name = "mock-zenoh-tcp-bridge") {
            try {
                val client = serverSocket.accept()
                client.use { sock ->
                    val input = BufferedInputStream(sock.getInputStream())
                    val output = BufferedOutputStream(sock.getOutputStream())
                    while (serverRunning.get() && !sock.isClosed) {
                        val frame = try {
                            ZenohBridgeCodec.readFrom(input) ?: break
                        } catch (_: Exception) {
                            break
                        }
                        serverFrames.add(frame)
                        if (frame.op == ZenohBridgeOp.SUB) {
                            subReceivedLatch.countDown()
                            // Immediately push an inbound ROS2 Twist JSON cmd_vel back over TCP
                            val twistJson = """{"linear":{"x":0.6,"y":0.0,"z":0.0},"angular":{"x":0.0,"y":0.0,"z":-0.4}}"""
                            ZenohBridgeCodec.writeTo(
                                output,
                                ZenohBridgeFrame(
                                    op = ZenohBridgeOp.PUT,
                                    keyExpr = frame.keyExpr,
                                    timestampNs = 12345L,
                                    payload = twistJson.encodeToByteArray(),
                                ),
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // Server closed
            }
        }

        val collectorReady = CompletableDeferred<Unit>()
        val receivedCmd = CompletableDeferred<CmdVelMsg>()
        val collectorJob = launch(Dispatchers.Default) {
            bus.inboundCmdVel
                .onSubscription { collectorReady.complete(Unit) }
                .collect { cmd ->
                    if (!receivedCmd.isCompleted) {
                        receivedCmd.complete(cmd)
                    }
                }
        }
        collectorReady.await()

        val adapter = ZenohProtocolAdapter(
            nodeBus = bus,
            config = ZenohConfig(
                mode = ZenohTransportMode.LAN_TCP_BRIDGE,
                endpointHost = "127.0.0.1",
                endpointPort = port,
                namespaceProfile = ZenohNamespaceProfile.ROS2_ZENOH_BRIDGE,
                perTopicMinIntervalMs = mapOf(TopicCatalog.IMU_RAW to 150L),
                reconnectDelayMs = 100L,
            ),
        )

        try {
            adapter.start()
            assertTrue(subReceivedLatch.await(5, TimeUnit.SECONDS), "TCP bridge did not receive SUB frame")

            // Verify inbound cmd_vel decoded from ROS2 Twist over TCP
            val cmd = withTimeout(5_000L) { receivedCmd.await() }
            assertEquals(0.6, cmd.linear_x, 1e-9)
            assertEquals(-0.4, cmd.angular_z, 1e-9)
            assertEquals("zenoh_ros2", cmd.source)

            // Burst 10 IMU messages rapidly (simulating 200Hz IMU under 80ms coalescer)
            for (seq in 0 until 10) {
                adapter.onEnvelope(
                    NodeEnvelope(
                        topic = TopicCatalog.IMU_RAW,
                        schemaName = "nodedeck.ImuRaw",
                        encoding = "json",
                        publishTimeNs = (seq + 1) * 1_000_000L,
                        logTimeNs = (seq + 1) * 1_000_000L,
                        payload = """{"seq":$seq}""".encodeToByteArray(),
                    ),
                )
            }

            // Immediately after burst: seq=0 emitted, seq=1..8 superseded (8 dropped), seq=9 coalesced pending
            assertEquals(1L, adapter.stats.value.txCount)
            assertEquals(8L, adapter.stats.value.droppedByRateLimit)

            // Wait for the coalesced trailing frame (seq=9) to flush after 80ms
            withTimeout(3_000L) {
                while (adapter.stats.value.txCount < 2L) {
                    delay(10L)
                }
            }

            // Wait briefly for server socket reader to append both PUT frames
            withTimeout(3_000L) {
                while (serverFrames.count { it.op == ZenohBridgeOp.PUT } < 2) {
                    delay(10L)
                }
            }

            val subFrame = serverFrames.first { it.op == ZenohBridgeOp.SUB }
            assertEquals("rt/cmd_vel", subFrame.keyExpr)

            val putFrames = serverFrames.filter { it.op == ZenohBridgeOp.PUT }
            assertEquals(2, putFrames.size)
            assertEquals("rt/imu/data_raw", putFrames[0].keyExpr)
            assertEquals("""{"seq":0}""", putFrames[0].payload.decodeToString())
            assertEquals("rt/imu/data_raw", putFrames[1].keyExpr)
            assertEquals("""{"seq":9}""", putFrames[1].payload.decodeToString())

            assertEquals(2L, adapter.stats.value.txCount)
            assertEquals(8L, adapter.stats.value.droppedByRateLimit)
            assertEquals(1L, adapter.stats.value.rxCount)
        } finally {
            adapter.stop()
            collectorJob.cancel()
            serverRunning.set(false)
            runCatching { serverSocket.close() }
            serverThread.join(2_000L)
        }
    }

    @Test
    fun `LAN_UDP_BRIDGE sends framed datagrams and receives cmd_vel`() = runBlocking {
        val bus = NodeBus()
        val udpServer = DatagramSocket(0, InetAddress.getLoopbackAddress())
        val port = udpServer.localPort
        val receivedPut = CompletableDeferred<ZenohBridgeFrame>()
        val serverRunning = AtomicBoolean(true)

        val serverThread = thread(isDaemon = true, name = "mock-zenoh-udp-bridge") {
            val buf = ByteArray(65_507)
            while (serverRunning.get() && !udpServer.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    udpServer.receive(packet)
                } catch (_: Exception) {
                    break
                }
                val frame = ZenohBridgeCodec.decode(packet.data, packet.offset, packet.length)
                if (frame.op == ZenohBridgeOp.SUB) {
                    val reply = ZenohBridgeCodec.encode(
                        ZenohBridgeFrame(
                            op = ZenohBridgeOp.PUT,
                            keyExpr = frame.keyExpr,
                            timestampNs = 77_000L,
                            payload = """{"linear_x":0.3,"angular_z":0.15,"source":"udp_peer"}""".encodeToByteArray(),
                        ),
                    )
                    udpServer.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                } else if (frame.op == ZenohBridgeOp.PUT && !receivedPut.isCompleted) {
                    receivedPut.complete(frame)
                }
            }
        }

        val collectorReady = CompletableDeferred<Unit>()
        val receivedCmd = CompletableDeferred<CmdVelMsg>()
        val collectorJob = launch(Dispatchers.Default) {
            bus.inboundCmdVel
                .onSubscription { collectorReady.complete(Unit) }
                .collect { cmd ->
                    if (!receivedCmd.isCompleted) {
                        receivedCmd.complete(cmd)
                    }
                }
        }
        collectorReady.await()

        val adapter = ZenohProtocolAdapter(
            nodeBus = bus,
            config = ZenohConfig(
                mode = ZenohTransportMode.LAN_UDP_BRIDGE,
                endpointHost = "127.0.0.1",
                endpointPort = port,
                robotId = "drone02",
            ),
        )

        try {
            adapter.start()

            val cmd = withTimeout(5_000L) { receivedCmd.await() }
            assertEquals(0.3, cmd.linear_x, 1e-9)
            assertEquals(0.15, cmd.angular_z, 1e-9)
            assertEquals("udp_peer", cmd.source)

            val payload = """{"ok":true}""".encodeToByteArray()
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.ARCORE_ODOM,
                    schemaName = "nodedeck.Odometry",
                    encoding = "json",
                    publishTimeNs = 555_000L,
                    logTimeNs = 555_000L,
                    payload = payload,
                ),
            )

            val put = withTimeout(5_000L) { receivedPut.await() }
            assertEquals("nodedeck/drone02/arcore/odom", put.keyExpr)
            assertEquals(555_000L, put.timestampNs)
            assertContentEquals(payload, put.payload)
            assertEquals(1L, adapter.stats.value.txCount)
            assertEquals(1L, adapter.stats.value.rxCount)
        } finally {
            adapter.stop()
            collectorJob.cancel()
            serverRunning.set(false)
            runCatching { udpServer.close() }
            serverThread.join(2_000L)
        }
    }

    @Test
    fun `ZenohConfig applies mode-specific default ports and REST rate limits`() {
        val restCfg = ZenohConfig(mode = ZenohTransportMode.REST_BRIDGE)
        assertEquals(8000, restCfg.endpointPort)
        assertTrue(restCfg.minIntervalMsFor(TopicCatalog.IMU_RAW) > 0L)

        val tcpCfg = ZenohConfig(mode = ZenohTransportMode.LAN_TCP_BRIDGE)
        assertEquals(7447, tcpCfg.endpointPort)
        assertEquals(0L, tcpCfg.minIntervalMsFor(TopicCatalog.IMU_RAW))

        val udpCfg = ZenohConfig(mode = ZenohTransportMode.LAN_UDP_BRIDGE)
        assertEquals(7448, udpCfg.endpointPort)
        assertEquals(0L, udpCfg.minIntervalMsFor(TopicCatalog.IMU_RAW))
    }

    private data class CapturedHttpPut(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    private fun handleMockRestClient(
        socket: Socket,
        capturedPuts: CopyOnWriteArrayList<CapturedHttpPut>,
        sseSubscribed: CountDownLatch,
        sseCmdKeyExpr: String,
        sseCmdJson: String,
        serverRunning: AtomicBoolean,
    ) {
        socket.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1]

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: return
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            if (method == "GET" && headers["accept"]?.contains("text/event-stream") == true) {
                val sseHeaders = buildString {
                    append("HTTP/1.1 200 OK\r\n")
                    append("Content-Type: text/event-stream\r\n")
                    append("Cache-Control: no-cache\r\n")
                    append("Connection: keep-alive\r\n")
                    append("\r\n")
                }
                output.write(sseHeaders.toByteArray(Charsets.US_ASCII))
                output.flush()
                sseSubscribed.countDown()

                val ssePayload = """{"key":"$sseCmdKeyExpr","value":$sseCmdJson,"encoding":"application/json"}"""
                val sseEvent = "event: PUT\ndata: $ssePayload\n\n"
                output.write(sseEvent.toByteArray(Charsets.UTF_8))
                output.flush()

                // Keep SSE stream alive until closed by client or test teardown
                while (serverRunning.get() && !sock.isClosed) {
                    try {
                        if (input.read() == -1) break
                    } catch (_: Exception) {
                        break
                    }
                }
            } else if (method == "PUT") {
                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                val body = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(body, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                capturedPuts.add(CapturedHttpPut(method, path, headers, body))

                val resp = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                output.write(resp.toByteArray(Charsets.US_ASCII))
                output.flush()
            } else {
                val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                output.write(resp.toByteArray(Charsets.US_ASCII))
                output.flush()
            }
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                sb.append(b.toChar())
            }
            b = input.read()
        }
        return sb.toString()
    }
}
