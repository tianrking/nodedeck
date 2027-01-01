package eu.w0x7ce.nodedeck.foxglove

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.java_websocket.client.WebSocketClient
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.extensions.IExtension
import org.java_websocket.handshake.ServerHandshake
import org.java_websocket.protocols.IProtocol
import org.java_websocket.protocols.Protocol
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FoxgloveProtocolTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun foxgloveWsServerEndToEndSubscribeAndClientPublish() = runBlocking {
        val bus = NodeBus()
        val server = FoxgloveWsServer(nodeBus = bus, port = 0)
        val boundPort = server.startAndAwait(timeoutMs = 5_000L)
        assertTrue(boundPort > 0, "Expected ephemeral bound port > 0")
        assertTrue(server.isRunning.value)

        // Pre-publish a topic before the client connects so we verify immediate advertise-on-open
        val prePayload = """{"timestamp":{"sec":1,"nsec":0},"pressure_hpa":1013.25,"relative_altitude_m":0.0}"""
            .encodeToByteArray()
        server.publish(
            NodeEnvelope(
                topic = TopicCatalog.ENV_BAROMETER,
                schemaName = "nodedeck.Barometer",
                encoding = "json",
                publishTimeNs = 1_000_000_000L,
                logTimeNs = 1_000_000_000L,
                payload = prePayload,
            ),
        )

        val textMessages = LinkedBlockingQueue<String>()
        val binaryMessages = LinkedBlockingQueue<ByteArray>()
        var negotiatedProtocol: String? = null

        val client = object : WebSocketClient(
            URI("ws://127.0.0.1:$boundPort"),
            Draft_6455(
                emptyList<IExtension>(),
                listOf<IProtocol>(Protocol(FoxgloveWireProtocol.SUBPROTOCOL)),
            ),
        ) {
            override fun onOpen(handshakedata: ServerHandshake) {
                negotiatedProtocol = handshakedata.getFieldValue("Sec-WebSocket-Protocol")
            }

            override fun onMessage(message: String) {
                textMessages.offer(message)
            }

            override fun onMessage(bytes: ByteBuffer) {
                val arr = ByteArray(bytes.remaining())
                bytes.get(arr)
                binaryMessages.offer(arr)
            }

            override fun onClose(code: Int, reason: String, remote: Boolean) = Unit
            override fun onError(ex: Exception) = Unit
        }

        try {
            assertTrue(client.connectBlocking(5, TimeUnit.SECONDS), "Client failed to connect")
            assertEquals(FoxgloveWireProtocol.SUBPROTOCOL, negotiatedProtocol)

            // 1. Verify serverInfo
            val serverInfoRaw = assertNotNull(textMessages.poll(3, TimeUnit.SECONDS), "Missing serverInfo")
            val serverInfoObj = json.parseToJsonElement(serverInfoRaw).jsonObject
            assertEquals("serverInfo", serverInfoObj["op"]?.jsonPrimitive?.content)
            val capabilities = serverInfoObj["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content }
            val encodings = serverInfoObj["supportedEncodings"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertTrue("clientPublish" in capabilities)
            assertTrue("json" in encodings)
            assertFalse(serverInfoObj["sessionId"]?.jsonPrimitive?.content.isNullOrBlank())

            // 2. Verify initial advertise for pre-existing channel
            val initialAdvRaw = assertNotNull(textMessages.poll(3, TimeUnit.SECONDS), "Missing initial advertise")
            val initialAdvObj = json.parseToJsonElement(initialAdvRaw).jsonObject
            assertEquals("advertise", initialAdvObj["op"]?.jsonPrimitive?.content)
            val initialChannels = initialAdvObj["channels"]!!.jsonArray
            assertEquals(1, initialChannels.size)
            assertEquals(TopicCatalog.ENV_BAROMETER, initialChannels[0].jsonObject["topic"]?.jsonPrimitive?.content)

            // 3. Publish a brand new topic and verify dynamic advertise
            val imuPayload1 = """{"timestamp":{"sec":2,"nsec":500},"frame_id":"base_link"}""".encodeToByteArray()
            server.publish(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_FUSED,
                    schemaName = "nodedeck.ImuFused",
                    encoding = "json",
                    publishTimeNs = 2_000_000_500L,
                    logTimeNs = 2_000_000_600L,
                    payload = imuPayload1,
                ),
            )

            val dynAdvRaw = assertNotNull(textMessages.poll(3, TimeUnit.SECONDS), "Missing dynamic advertise")
            val dynAdvObj = json.parseToJsonElement(dynAdvRaw).jsonObject
            assertEquals("advertise", dynAdvObj["op"]?.jsonPrimitive?.content)
            val imuChannelObj = dynAdvObj["channels"]!!.jsonArray[0].jsonObject
            assertEquals(TopicCatalog.IMU_FUSED, imuChannelObj["topic"]?.jsonPrimitive?.content)
            val imuChannelId = imuChannelObj["id"]!!.jsonPrimitive.int

            // 4. Send subscribe and verify binary Message Data frame header & payload
            val subscriptionId = 42
            client.send(
                json.encodeToString(
                    SubscribeMessage(
                        subscriptions = listOf(ClientSubscription(id = subscriptionId, channelId = imuChannelId)),
                    ),
                ),
            )

            // Give server a brief moment to register subscription, then publish envelope
            Thread.sleep(100)
            val expectedTimestampNs = 123_456_789_012_345L
            val expectedPayload = """{"timestamp":{"sec":123456,"nsec":789012345},"frame_id":"base_link","ok":true}"""
                .encodeToByteArray()
            server.publish(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_FUSED,
                    schemaName = "nodedeck.ImuFused",
                    encoding = "json",
                    publishTimeNs = expectedTimestampNs,
                    logTimeNs = expectedTimestampNs + 10L,
                    payload = expectedPayload,
                ),
            )

            val receivedBinary = assertNotNull(binaryMessages.poll(3, TimeUnit.SECONDS), "Missing binary data frame")
            assertEquals(13 + expectedPayload.size, receivedBinary.size)
            val bb = ByteBuffer.wrap(receivedBinary).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(0x01.toByte(), bb.get(), "Opcode must be 0x01")
            assertEquals(subscriptionId, bb.int, "Subscription ID mismatch")
            assertEquals(expectedTimestampNs, bb.long, "TimestampNs mismatch")
            val actualPayload = ByteArray(bb.remaining())
            bb.get(actualPayload)
            assertContentEquals(expectedPayload, actualPayload)

            // 5. Bidirectional clientAdvertise + binary ROS Twist /cmd_vel -> NodeBus.inboundCmdVel
            val receivedTwist = CompletableDeferred<CmdVelMsg>()
            val twistCollector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                receivedTwist.complete(bus.inboundCmdVel.first())
            }

            val clientChannelId = 7
            client.send(
                json.encodeToString(
                    ClientAdvertiseMessage(
                        channels = listOf(
                            ClientChannel(
                                id = clientChannelId,
                                topic = TopicCatalog.CMD_VEL,
                                encoding = "json",
                                schemaName = "geometry_msgs/Twist",
                            ),
                        ),
                    ),
                ),
            )
            Thread.sleep(80)

            val twistPayload = """{"linear":{"x":0.75,"y":-0.15,"z":0.0},"angular":{"x":0.0,"y":0.0,"z":1.25}}"""
                .encodeToByteArray()
            client.send(FoxgloveWireProtocol.encodeClientMessageData(clientChannelId, twistPayload))

            val cmdVel = withTimeout(3_000L) { receivedTwist.await() }
            twistCollector.cancel()
            assertEquals(0.75, cmdVel.linear_x, 1e-6)
            assertEquals(-0.15, cmdVel.linear_y, 1e-6)
            assertEquals(1.25, cmdVel.angular_z, 1e-6)
            assertEquals("foxglove", cmdVel.source)

            // 6. Also verify NodeDeck CmdVelMsg JSON format over clientPublish
            val receivedNative = CompletableDeferred<CmdVelMsg>()
            val nativeCollector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                receivedNative.complete(bus.inboundCmdVel.first())
            }

            val nativePayload = """{"linear_x":-0.4,"linear_y":0.2,"angular_z":-0.9,"timeout_ms":250,"source":"lichtblick"}"""
                .encodeToByteArray()
            client.send(FoxgloveWireProtocol.encodeClientMessageData(clientChannelId, nativePayload))

            val nativeCmd = withTimeout(3_000L) { receivedNative.await() }
            nativeCollector.cancel()
            assertEquals(-0.4, nativeCmd.linear_x, 1e-6)
            assertEquals(0.2, nativeCmd.linear_y, 1e-6)
            assertEquals(-0.9, nativeCmd.angular_z, 1e-6)
            assertEquals(250L, nativeCmd.timeout_ms)
            assertEquals("lichtblick", nativeCmd.source)

            assertEquals(1, server.clientCount.value)
        } finally {
            runCatching { client.closeBlocking() }
            server.stop(1_000)
        }

        assertFalse(server.isRunning.value)
        assertEquals(0, server.clientCount.value)
    }

    @Test
    fun foxgloveProtocolAdapterLifecycleAndUrl() = runBlocking {
        val bus = NodeBus()
        val adapter = FoxgloveProtocolAdapter(nodeBus = bus, configuredPort = 0)
        try {
            val boundPort = adapter.startAndAwait(timeoutMs = 5_000L)
            assertTrue(boundPort > 0)
            assertTrue(adapter.isRunning.value)
            assertEquals(boundPort, adapter.port)
            assertEquals("ws://192.168.1.50:$boundPort", adapter.wsUrl("192.168.1.50"))

            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.DEVICE_STATUS,
                    schemaName = "nodedeck.DeviceStatus",
                    encoding = "json",
                    publishTimeNs = 100L,
                    logTimeNs = 100L,
                    payload = "{}".encodeToByteArray(),
                ),
            )
            assertEquals(1, adapter.advertisedChannels().size)
            assertEquals(TopicCatalog.DEVICE_STATUS, adapter.advertisedChannels().first().topic)
        } finally {
            adapter.stop()
        }
        assertFalse(adapter.isRunning.value)
        assertEquals(0, adapter.clientCount.value)
    }

    @Test
    fun lanFileHttpServerServesMcapAndBlocksPathTraversal() {
        val parentDir = Files.createTempDirectory("nodedeck-http-test-").toFile()
        val recordingsDir = File(parentDir, "recordings").apply { mkdirs() }
        val secretFile = File(parentDir, "secret.txt").apply { writeText("TOP_SECRET_DATA") }
        val mcapBytes = byteArrayOf(0x89.toByte(), 0x4D, 0x43, 0x41, 0x50, 0x30, 0x0D, 0x0A, 1, 2, 3, 4)
        val mcapFile = File(recordingsDir, "session_01.mcap").apply { writeBytes(mcapBytes) }
        val metaFile = File(recordingsDir, "session_01.json").apply { writeText("""{"ok":true}""") }

        val server = LanFileHttpServer(rootDir = recordingsDir, configuredPort = 0)
        val boundPort = server.start()
        assertTrue(boundPort > 0)
        assertTrue(server.isRunning.value)

        try {
            // 1. GET / returns dark HTML listing files and curl commands
            val indexConn = (URI("http://127.0.0.1:$boundPort/").toURL().openConnection() as HttpURLConnection)
            assertEquals(200, indexConn.responseCode)
            assertTrue(indexConn.contentType.startsWith("text/html"))
            val html = indexConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(html.contains("session_01.mcap"))
            assertTrue(html.contains("session_01.json"))
            assertTrue(html.contains("curl -fLO"))
            assertFalse(html.contains(secretFile.name))
            indexConn.disconnect()

            // 2. GET /api/files returns JSON array
            val apiConn = (URI("http://127.0.0.1:$boundPort/api/files").toURL().openConnection() as HttpURLConnection)
            assertEquals(200, apiConn.responseCode)
            assertTrue(apiConn.contentType.startsWith("application/json"))
            val apiBody = apiConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            val listed = json.decodeFromString<List<ServedFileInfo>>(apiBody)
            assertEquals(setOf(mcapFile.name, metaFile.name), listed.map { it.name }.toSet())
            val mcapEntry = listed.first { it.name == mcapFile.name }
            assertEquals(mcapBytes.size.toLong(), mcapEntry.sizeBytes)
            assertEquals("/files/session_01.mcap", mcapEntry.downloadPath)
            apiConn.disconnect()

            // 3. GET /files/session_01.mcap streams exact bytes with headers
            val fileConn = (URI("http://127.0.0.1:$boundPort/files/session_01.mcap").toURL().openConnection() as HttpURLConnection)
            assertEquals(200, fileConn.responseCode)
            assertEquals("application/octet-stream", fileConn.contentType)
            assertEquals(mcapBytes.size, fileConn.contentLength)
            val downloaded = fileConn.inputStream.readBytes()
            assertContentEquals(mcapBytes, downloaded)
            fileConn.disconnect()

            // 4. Raw socket requests attempting path traversal must be blocked with 403
            val rawTraversalResponse = sendRawHttpGet(boundPort, "/files/../secret.txt")
            assertTrue(
                rawTraversalResponse.startsWith("HTTP/1.1 403"),
                "Expected 403 for ../ traversal, got: $rawTraversalResponse",
            )
            assertFalse(rawTraversalResponse.contains("TOP_SECRET_DATA"))

            val encodedTraversalResponse = sendRawHttpGet(boundPort, "/files/%2e%2e%2fsecret.txt")
            assertTrue(
                encodedTraversalResponse.startsWith("HTTP/1.1 403"),
                "Expected 403 for percent-encoded traversal, got: $encodedTraversalResponse",
            )
            assertFalse(encodedTraversalResponse.contains("TOP_SECRET_DATA"))
        } finally {
            server.stop()
            parentDir.deleteRecursively()
        }

        assertFalse(server.isRunning.value)
    }

    private fun sendRawHttpGet(port: Int, rawPath: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            val out = socket.getOutputStream()
            out.write("GET $rawPath HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            return BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readText()
        }
    }
}
