package eu.w0x7ce.nodedeck.hardware

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.JointCommandMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.RobotTelemetryMsg
import eu.w0x7ce.nodedeck.core.model.SerialRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI

class HardwareLinkTest {

    // -------------------------------------------------------------------------
    // 1. Binary CRC16-CCITT framing & parser tests
    // -------------------------------------------------------------------------

    @Test
    fun crc16CcittMatchesStandardVector() {
        val vector = "123456789".encodeToByteArray()
        assertEquals(0x29B1, NodeDeckWireCodec.computeCrc16Ccitt(vector))
    }

    @Test
    fun binaryCrc16HandlesFragmentedChunksGarbagePrefixAndCorruptCrc() {
        val cmd = CmdVelMsg(
            timestamp = FoxgloveTime(1L, 0L),
            linear_x = 0.75,
            linear_y = -0.25,
            angular_z = 1.25,
        )
        val cmdFrame = NodeDeckWireCodec.encodeCmdVelBinary(cmd, estop = true)
        assertEquals(2 + 1 + 1 + 13 + 2, cmdFrame.size)

        val odomFrame = NodeDeckWireCodec.encodeWheelOdomBinary(
            x = 2.5f,
            y = -1.25f,
            yaw = (PI / 2.0).toFloat(),
            vx = 0.6f,
            wz = -0.3f,
        )
        assertEquals(2 + 1 + 1 + 20 + 2, odomFrame.size)

        val telemFrame = NodeDeckWireCodec.encodeTelemetryBinary(
            vbat = 12.4f,
            estop = false,
            ranges = listOf(0.5f, 1.2f, 2.75f),
        )
        assertEquals(2 + 1 + 1 + (6 + 12) + 2, telemFrame.size)

        // Corrupt a copy of odomFrame by flipping a payload bit and another copy by flipping a CRC bit.
        val badPayloadFrame = odomFrame.copyOf().apply { this[7] = (this[7].toInt() xor 0x04).toByte() }
        val badCrcFrame = telemFrame.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0x01).toByte() }

        // Build noisy byte stream: garbage + false 0xAA 0xAA 0x55 sync + valid cmd + bad payload + valid odom + bad crc + valid telem
        val garbagePrefix = byteArrayOf(0x00, 0x13, 0xAA.toByte(), 0xAA.toByte(), 0x01, 0xFE.toByte())
        val stream = garbagePrefix + cmdFrame + badPayloadFrame + odomFrame + badCrcFrame + telemFrame

        val parser = BinaryFrameParser()
        val parsed = mutableListOf<BinaryFrame>()

        // Feed in tiny uneven chunks (1, 2, 3, 5 bytes cycling) to stress arbitrary splits.
        val chunkSizes = intArrayOf(1, 2, 3, 5, 1, 4)
        var offset = 0
        var step = 0
        while (offset < stream.size) {
            val len = minOf(chunkSizes[step % chunkSizes.size], stream.size - offset)
            parsed += parser.feed(stream.copyOfRange(offset, offset + len))
            offset += len
            step++
        }

        assertEquals(3, parsed.size)
        assertEquals(3L, parser.validFrameCount)
        assertTrue("Expected at least 2 rejected corrupt frames", parser.badCrcCount >= 2L)

        // Verify frame 0: CMD_VEL
        val decodedCmd = NodeDeckWireCodec.decodeCmdVelBinaryFrame(parsed[0], 1_000_000_000L)
        assertNotNull(decodedCmd)
        assertEquals(0.75, decodedCmd!!.first.linear_x, 1e-5)
        assertEquals(-0.25, decodedCmd.first.linear_y, 1e-5)
        assertEquals(1.25, decodedCmd.first.angular_z, 1e-5)
        assertTrue(decodedCmd.second)

        // Verify frame 1: WHEEL_ODOM
        val decodedOdom = NodeDeckWireCodec.decodeBinaryFrame(parsed[1], 2_000_000_000L)
        assertTrue(decodedOdom is DecodedWireMessage.Odometry)
        val odomMsg = (decodedOdom as DecodedWireMessage.Odometry).msg
        assertEquals(2.5, odomMsg.pose.position.x, 1e-5)
        assertEquals(-1.25, odomMsg.pose.position.y, 1e-5)
        assertEquals(PI / 2.0, odomMsg.pose.orientation.toEulerRpy().z, 1e-4)
        assertEquals(0.6, odomMsg.linear_velocity.x, 1e-5)
        assertEquals(-0.3, odomMsg.angular_velocity.z, 1e-5)

        // Verify frame 2: TELEMETRY
        val decodedTelem = NodeDeckWireCodec.decodeBinaryFrame(parsed[2], 3_000_000_000L)
        assertTrue(decodedTelem is DecodedWireMessage.Telemetry)
        val telemMsg = (decodedTelem as DecodedWireMessage.Telemetry).msg
        assertEquals(12.4f, telemMsg.battery_voltage, 1e-4f)
        assertFalse(telemMsg.estop_active)
        assertEquals(3, telemMsg.range_m.size)
        assertEquals(0.5f, telemMsg.range_m[0], 1e-5f)
        assertEquals(1.2f, telemMsg.range_m[1], 1e-5f)
        assertEquals(2.75f, telemMsg.range_m[2], 1e-5f)
    }

    // -------------------------------------------------------------------------
    // 2. JSON-Lines encode/decode tests
    // -------------------------------------------------------------------------

    @Test
    fun jsonLinesEncodeAndDecodeAllMessageTypes() {
        val cmd = CmdVelMsg(
            timestamp = FoxgloveTime(0L, 0L),
            linear_x = 0.5,
            linear_y = 0.0,
            angular_z = 0.2,
        )
        assertEquals(
            """{"t":"cmd","vx":0.500,"vy":0.000,"wz":0.200,"estop":0}""" + "\n",
            NodeDeckWireCodec.encodeCmdVelJsonString(cmd, estop = false),
        )
        assertEquals(
            """{"t":"cmd","vx":0.000,"vy":0.000,"wz":0.000,"estop":1}""" + "\n",
            NodeDeckWireCodec.encodeCmdVelJsonString(
                cmd.copy(linear_x = -0.0, linear_y = 0.0, angular_z = 0.0),
                estop = true,
            ),
        )

        val jcmd = JointCommandMsg(
            timestamp = FoxgloveTime(0L, 0L),
            joint_names = listOf("shoulder", "elbow"),
            target_pos = listOf(0.1, -0.2),
        )
        assertEquals(
            """{"t":"jcmd","pos":[0.1,-0.2]}""" + "\n",
            NodeDeckWireCodec.encodeJointCommandJsonString(jcmd),
        )

        val parser = JsonLineParser()
        val inbound = buildString {
            append("not valid json line\n")
            append("""{"t":"odom","x":1.2,"y":-0.4,"yaw":0.78539816,"vx":0.35,"wz":-0.15}""" + "\r\n")
            append("""{"t":"joints","name":["left_wheel","right_wheel"],"pos":[1.1,2.2],"vel":[0.5,0.6],"eff":[0.1,0.2]}""" + "\n")
            append("""{"t":"telem","vbat":12.4,"estop":false,"ranges":[0.5,1.2]}""" + "\n")
        }.encodeToByteArray()

        // Split across arbitrary chunks to verify line buffering.
        val messages = mutableListOf<DecodedWireMessage>()
        val split1 = 27
        val split2 = 95
        messages += parser.feed(inbound.copyOfRange(0, split1), 10_000_000_000L)
        messages += parser.feed(inbound.copyOfRange(split1, split2), 10_000_000_000L)
        messages += parser.feed(inbound.copyOfRange(split2, inbound.size), 10_000_000_000L)

        assertEquals(3, messages.size)

        val odom = (messages[0] as DecodedWireMessage.Odometry).msg
        assertEquals(1.2, odom.pose.position.x, 1e-6)
        assertEquals(-0.4, odom.pose.position.y, 1e-6)
        assertEquals(PI / 4.0, odom.pose.orientation.toEulerRpy().z, 1e-5)
        assertEquals(0.35, odom.linear_velocity.x, 1e-6)
        assertEquals(-0.15, odom.angular_velocity.z, 1e-6)

        val joints = (messages[1] as DecodedWireMessage.JointState).msg
        assertEquals(listOf("left_wheel", "right_wheel"), joints.name)
        assertEquals(listOf(1.1, 2.2), joints.position)
        assertEquals(listOf(0.5, 0.6), joints.velocity)
        assertEquals(listOf(0.1, 0.2), joints.effort)

        val telem = (messages[2] as DecodedWireMessage.Telemetry).msg
        assertEquals(12.4f, telem.battery_voltage, 1e-4f)
        assertFalse(telem.estop_active)
        assertEquals(listOf(0.5f, 1.2f), telem.range_m)
    }

    // -------------------------------------------------------------------------
    // 3. SafetyController tests (clamping, E-STOP latch, Watchdog timeout)
    // -------------------------------------------------------------------------

    @Test
    fun safetyControllerEnforcesClampingEstopAndWatchdogTimeout() {
        val fakeTimeNs = AtomicLong(1_000_000_000L)
        val safety = SafetyController(
            initialLimits = SafetyLimits(
                maxLinearMps = 1.5,
                maxAngularRadPs = 2.5,
                defaultWatchdogTimeoutMs = 500L,
            ),
            clockNs = { fakeTimeNs.get() },
        )

        // Speed clamping & non-finite sanitization
        val overSpeed = CmdVelMsg(
            timestamp = FoxgloveTime(1L, 0L),
            linear_x = 5.0,
            linear_y = -3.0,
            angular_z = Double.NaN,
            timeout_ms = 200L,
        )
        val clamped = safety.processCommand(overSpeed)
        assertEquals(1.5, clamped.linear_x, 1e-9)
        assertEquals(-1.5, clamped.linear_y, 1e-9)
        assertEquals(0.0, clamped.angular_z, 1e-9)

        val overSpin = safety.processCommand(
            CmdVelMsg(FoxgloveTime(1L, 0L), linear_x = 0.5, angular_z = -9.0, timeout_ms = 200L),
        )
        assertEquals(0.5, overSpin.linear_x, 1e-9)
        assertEquals(-2.5, overSpin.angular_z, 1e-9)

        // Watchdog does not fire before timeout
        fakeTimeNs.addAndGet(150_000_000L) // +150ms < 200ms
        assertNull(safety.checkWatchdog())
        assertFalse(safety.watchdogTripped.value)

        // Watchdog fires after timeout -> automatic zero-velocity stop command
        fakeTimeNs.addAndGet(100_000_000L) // total +250ms >= 200ms
        val watchdogStop = safety.checkWatchdog()
        assertNotNull(watchdogStop)
        assertEquals(0.0, watchdogStop!!.linear_x, 1e-9)
        assertEquals(0.0, watchdogStop.linear_y, 1e-9)
        assertEquals(0.0, watchdogStop.angular_z, 1e-9)
        assertEquals("watchdog_timeout", watchdogStop.source)
        assertTrue(safety.watchdogTripped.value)

        // Does not re-fire repeatedly once stopped
        fakeTimeNs.addAndGet(500_000_000L)
        assertNull(safety.checkWatchdog())

        // E-STOP latch zeroes immediately and blocks motion until explicitly cleared
        val estopZero = safety.triggerEstop()
        assertTrue(safety.estopLatched.value)
        assertEquals(0.0, estopZero.linear_x, 1e-9)
        assertEquals(0.0, estopZero.angular_z, 1e-9)

        val blocked = safety.processCommand(
            CmdVelMsg(FoxgloveTime(2L, 0L), linear_x = 1.0, angular_z = 1.0),
        )
        assertEquals(0.0, blocked.linear_x, 1e-9)
        assertEquals(0.0, blocked.linear_y, 1e-9)
        assertEquals(0.0, blocked.angular_z, 1e-9)
        assertEquals("estop_clamped", blocked.source)

        // Clearing E-STOP allows fresh commands again
        safety.clearEstop()
        assertFalse(safety.estopLatched.value)
        val resumed = safety.processCommand(
            CmdVelMsg(FoxgloveTime(3L, 0L), linear_x = 0.8, angular_z = -0.4),
        )
        assertEquals(0.8, resumed.linear_x, 1e-9)
        assertEquals(-0.4, resumed.angular_z, 1e-9)
    }

    // -------------------------------------------------------------------------
    // 4. End-to-end real WifiUdpTransport + HardwareLinkManager test
    // -------------------------------------------------------------------------

    @Test
    fun wifiUdpTransportAndHardwareLinkManagerEndToEnd() = runBlocking {
        val bus = NodeBus()
        val manager = HardwareLinkManager(
            bus = bus,
            initialProtocolMode = WireProtocolMode.JSON_LINES,
            watchdogPollIntervalMs = 25L,
        )

        val observedEnvelopes = CopyOnWriteArrayList<NodeEnvelope>()
        val collectorJob = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            bus.envelopes.collect { env ->
                observedEnvelopes.add(env)
            }
        }

        val mcuSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1")).apply {
            soTimeout = 3_000
        }
        val udpTransport = WifiUdpTransport(
            remoteHost = "127.0.0.1",
            remotePort = mcuSocket.localPort,
            localPort = 0,
        )

        try {
            manager.start()
            manager.attachTransport(udpTransport, autoConnect = true)
            assertEquals(TransportState.CONNECTED, udpTransport.state.value)
            assertTrue(udpTransport.boundLocalPort > 0)

            // 1. Emit cmd_vel on NodeBus -> verify MCU receives clamped JSON-Lines packet over real UDP
            bus.emitInboundCmdVel(
                CmdVelMsg(
                    timestamp = FoxgloveTime(1L, 0L),
                    linear_x = 0.5,
                    linear_y = 0.0,
                    angular_z = 0.2,
                    timeout_ms = 120L,
                ),
            )

            val rxBuf = ByteArray(1024)
            val cmdPacket = DatagramPacket(rxBuf, rxBuf.size)
            withContext(Dispatchers.IO) {
                mcuSocket.receive(cmdPacket)
            }
            val cmdWire = cmdPacket.data.decodeToString(cmdPacket.offset, cmdPacket.offset + cmdPacket.length)
            assertEquals("""{"t":"cmd","vx":0.500,"vy":0.000,"wz":0.200,"estop":0}""" + "\n", cmdWire)

            // 2. MCU responds over UDP with odom, joints, and telemetry frames
            val replyAddr = cmdPacket.address
            val replyPort = cmdPacket.port
            val mcuFrames = listOf(
                """{"t":"odom","x":3.0,"y":1.0,"yaw":0.5,"vx":0.5,"wz":0.2}""" + "\n",
                """{"t":"joints","name":["j0","j1"],"pos":[0.25,-0.5],"vel":[0.1,0.0],"eff":[0.4,0.3]}""" + "\n",
                """{"t":"telem","vbat":11.8,"estop":false,"ranges":[0.42,1.85]}""" + "\n",
            )
            withContext(Dispatchers.IO) {
                for (frame in mcuFrames) {
                    val bytes = frame.encodeToByteArray()
                    mcuSocket.send(DatagramPacket(bytes, bytes.size, replyAddr, replyPort))
                }
            }

            // 3. Wait for Watchdog timeout (120ms) to automatically emit a zero-velocity stop packet to MCU
            val stopPacket = DatagramPacket(ByteArray(1024), 1024)
            withContext(Dispatchers.IO) {
                mcuSocket.receive(stopPacket)
            }
            val stopWire = stopPacket.data.decodeToString(stopPacket.offset, stopPacket.offset + stopPacket.length)
            assertEquals("""{"t":"cmd","vx":0.000,"vy":0.000,"wz":0.000,"estop":0}""" + "\n", stopWire)
            assertTrue(manager.safetyController.watchdogTripped.value)

            // 4. Verify NodeBus received /serial/tx_raw, /serial/rx_raw, /wheel_odom, /joint_states, /robot/telemetry
            withTimeout(2_000L) {
                while (
                    observedEnvelopes.none { it.topic == TopicCatalog.WHEEL_ODOM } ||
                    observedEnvelopes.none { it.topic == TopicCatalog.JOINT_STATES } ||
                    observedEnvelopes.none { it.topic == TopicCatalog.ROBOT_TELEMETRY } ||
                    observedEnvelopes.none { it.topic == TopicCatalog.SERIAL_TX_RAW } ||
                    observedEnvelopes.none { it.topic == TopicCatalog.SERIAL_RX_RAW }
                ) {
                    delay(10L)
                }
            }

            val txLogs = observedEnvelopes.filter { it.topic == TopicCatalog.SERIAL_TX_RAW }
            assertTrue("Expected >= 2 TX raw logs (cmd + watchdog stop)", txLogs.size >= 2)
            val txMsg = txLogs.first().decoded as SerialRawMsg
            assertEquals("tx", txMsg.direction)
            assertEquals("udp", txMsg.transport)
            assertTrue(txMsg.text.contains(""""vx":0.500"""))

            val rxLogs = observedEnvelopes.filter { it.topic == TopicCatalog.SERIAL_RX_RAW }
            assertTrue(rxLogs.isNotEmpty())
            val rxMsg = rxLogs.first().decoded as SerialRawMsg
            assertEquals("rx", rxMsg.direction)
            assertEquals("udp", rxMsg.transport)

            val odom = observedEnvelopes.first { it.topic == TopicCatalog.WHEEL_ODOM }.decoded as OdometryMsg
            assertEquals(3.0, odom.pose.position.x, 1e-6)
            assertEquals(1.0, odom.pose.position.y, 1e-6)
            assertEquals(0.5, odom.pose.orientation.toEulerRpy().z, 1e-5)

            val joints = observedEnvelopes.first { it.topic == TopicCatalog.JOINT_STATES }.decoded as JointStateMsg
            assertEquals(listOf("j0", "j1"), joints.name)
            assertEquals(listOf(0.25, -0.5), joints.position)

            val telem = observedEnvelopes.first { it.topic == TopicCatalog.ROBOT_TELEMETRY }.decoded as RobotTelemetryMsg
            assertEquals(11.8f, telem.battery_voltage, 1e-4f)
            assertFalse(telem.estop_active)
            assertEquals(listOf(0.42f, 1.85f), telem.range_m)

            // 5. Verify hot-swap to LoopbackTransport disconnects UDP cleanly
            val loopback = LoopbackTransport(echoToIncoming = false)
            manager.attachTransport(loopback, autoConnect = true)
            assertEquals(TransportState.DISCONNECTED, udpTransport.state.value)
            assertEquals(TransportState.CONNECTED, loopback.state.value)
        } finally {
            manager.stop()
            collectorJob.cancel()
            mcuSocket.close()
        }
    }

    @Test
    fun wifiTcpTransportRoundTripAndCleanDisconnect() = runBlocking {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val receivedOnServer = CopyOnWriteArrayList<ByteArray>()
        val serverJob = launch(Dispatchers.IO) {
            server.accept().use { client ->
                val buf = ByteArray(256)
                val n = client.getInputStream().read(buf)
                if (n > 0) {
                    val req = buf.copyOf(n)
                    receivedOnServer.add(req)
                    client.getOutputStream().write(req)
                    client.getOutputStream().flush()
                }
            }
        }

        val tcp = WifiTcpTransport(host = "127.0.0.1", port = server.localPort)
        val echoed = CopyOnWriteArrayList<ByteArray>()
        val rxCollector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            tcp.incoming.collect { echoed.add(it) }
        }

        try {
            tcp.connect()
            assertEquals("TCP connect failed: ${tcp.lastError}", TransportState.CONNECTED, tcp.state.value)
            val payload = NodeDeckWireCodec.encodeCmdVelBinary(
                CmdVelMsg(FoxgloveTime(0L, 0L), linear_x = 0.25, angular_z = -0.5),
            )
            assertTrue(tcp.send(payload))

            withTimeout(2_000L) {
                while (echoed.isEmpty()) {
                    delay(10L)
                }
            }
            assertEquals(1, receivedOnServer.size)
            assertTrue(payload.contentEquals(echoed.first()))
        } finally {
            tcp.disconnect()
            assertEquals(TransportState.DISCONNECTED, tcp.state.value)
            rxCollector.cancel()
            serverJob.cancel()
            server.close()
        }
    }
}
