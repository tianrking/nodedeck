package eu.w0x7ce.nodedeck.mavlink

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.ImuFusedMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.Pose3D
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI

class MavlinkV2Test {

    @Test
    fun x25Crc16MatchesStandardCheckValueAndHeartbeatExtra() {
        // Standard X.25 / CRC-16-MCRF4XX check value for ASCII "123456789" is 0x6F91
        val checkBytes = "123456789".encodeToByteArray()
        assertEquals(0x6F91, MavlinkV2Codec.crc16Mavlink(checkBytes))

        // Verify MAVLink v2 packet CRC includes CRC_EXTRA
        val hb = MavlinkHeartbeat(
            customMode = 0L,
            type = MavlinkConstants.MAV_TYPE_ONBOARD_CONTROLLER,
            autopilot = MavlinkConstants.MAV_AUTOPILOT_INVALID,
            baseMode = 0,
            systemStatus = MavlinkConstants.MAV_STATE_ACTIVE,
            mavlinkVersion = 3,
        )
        val wire = MavlinkV2Codec.encode(hb, seq = 7, sysId = 42, compId = 191)
        assertEquals(MavlinkConstants.STX_V2, wire[0])

        val payloadLen = wire[1].toInt() and 0xFF
        val wireCrc = (wire[10 + payloadLen].toInt() and 0xFF) or
            ((wire[10 + payloadLen + 1].toInt() and 0xFF) shl 8)
        val recomputed = MavlinkV2Codec.crc16Mavlink(
            data = wire,
            offset = 1,
            length = 9 + payloadLen,
            crcExtra = MavlinkConstants.CRC_EXTRA_HEARTBEAT,
        )
        assertEquals(recomputed, wireCrc)
    }

    @Test
    fun trailingZeroTruncationOnEncodeAndZeroExtensionOnDecode() {
        // HEARTBEAT where trailing fields are zero: customMode=0x11223344, rest=0 -> truncated to 4 bytes!
        val hb = MavlinkHeartbeat(
            customMode = 0x11223344L,
            type = 0,
            autopilot = 0,
            baseMode = 0,
            systemStatus = 0,
            mavlinkVersion = 0,
        )
        val encoded = MavlinkV2Codec.encode(hb, seq = 1, sysId = 1, compId = 1)
        val wirePayloadLen = encoded[1].toInt() and 0xFF
        assertEquals(4, wirePayloadLen)
        assertEquals(10 + 4 + 2, encoded.size)

        val parser = MavlinkV2Parser()
        val frames = parser.feed(encoded)
        assertEquals(1, frames.size)
        val decoded = MavlinkV2Codec.decode(frames[0]) as MavlinkHeartbeat
        assertEquals(hb, decoded)

        // All-zero payload keeps at least 1 byte on wire per MAVLink v2 spec, and decodes back to all zeros
        val allZeroHb = MavlinkHeartbeat(0L, 0, 0, 0, 0, 0)
        val allZeroWire = MavlinkV2Codec.encode(allZeroHb, seq = 2, sysId = 1, compId = 1)
        assertEquals(1, allZeroWire[1].toInt() and 0xFF)
        val decodedAllZero = MavlinkV2Codec.decode(parser.feed(allZeroWire).single()) as MavlinkHeartbeat
        assertEquals(allZeroHb, decodedAllZero)

        // Decoder also gracefully zero-extends an explicit 0-byte payload
        val zeroLenWire = MavlinkV2Codec.encodeRaw(
            msgId = MavlinkConstants.MSG_ID_HEARTBEAT,
            crcExtra = MavlinkConstants.CRC_EXTRA_HEARTBEAT,
            payload = ByteArray(0),
            seq = 3,
            sysId = 1,
            compId = 1,
            truncateZeros = false,
        )
        assertEquals(0, zeroLenWire[1].toInt() and 0xFF)
        assertEquals(allZeroHb, MavlinkV2Codec.decode(parser.feed(zeroLenWire).single()))
    }

    @Test
    fun roundTripAllSupportedMessages() {
        val messages: List<MavlinkMessage> = listOf(
            MavlinkHeartbeat(
                customMode = 0x0001_0002L,
                type = MavlinkConstants.MAV_TYPE_ONBOARD_CONTROLLER,
                autopilot = MavlinkConstants.MAV_AUTOPILOT_INVALID,
                baseMode = 0x81,
                systemStatus = MavlinkConstants.MAV_STATE_ACTIVE,
                mavlinkVersion = 3,
            ),
            MavlinkAttitude(
                timeBootMs = 123_456L,
                roll = 0.12f,
                pitch = -0.34f,
                yaw = 1.57f,
                rollspeed = 0.01f,
                pitchspeed = -0.02f,
                yawspeed = 0.05f,
            ),
            MavlinkHighresImu(
                timeUsec = 9_876_543_210L,
                xacc = 0.1f,
                yacc = -0.2f,
                zacc = -9.81f,
                xgyro = 0.01f,
                ygyro = -0.02f,
                zgyro = 0.03f,
                xmag = 0.25f,
                ymag = -0.15f,
                zmag = 0.45f,
                absPressure = 1013.25f,
                diffPressure = 0.5f,
                pressureAlt = 42.0f,
                temperature = 28.5f,
                fieldsUpdated = 0x1FFF,
            ),
            MavlinkVisionPositionEstimate(
                usec = 5_555_555L,
                x = 1.25f,
                y = -2.5f,
                z = -0.75f,
                roll = 0.05f,
                pitch = -0.08f,
                yaw = 0.9f,
            ),
            MavlinkSetPositionTargetLocalNed(
                timeBootMs = 9999L,
                x = 0f,
                y = 0f,
                z = 0f,
                vx = 1.5f,
                vy = -0.5f,
                vz = 0.0f,
                yawRate = -0.4f,
                typeMask = MavlinkConstants.POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY,
                targetSystem = 1,
                targetComponent = 1,
                coordinateFrame = MavlinkConstants.MAV_FRAME_BODY_NED,
            ),
            MavlinkManualControl(
                x = 750,
                y = -400,
                z = 500,
                r = 250,
                buttons = 0x0005,
                target = 1,
            ),
            MavlinkCommandLong(
                command = MavlinkConstants.MAV_CMD_COMPONENT_ARM_DISARM,
                targetSystem = 1,
                targetComponent = 1,
                confirmation = 1,
                param1 = 0f,
                param2 = 21196f,
            ),
            MavlinkOdometry(
                timeUsec = 42_000_000L,
                x = 3.0f,
                y = -1.0f,
                z = -2.0f,
                q = floatArrayOf(0.70710677f, 0f, 0f, 0.70710677f),
                vx = 0.8f,
                vy = -0.2f,
                vz = 0.0f,
                rollspeed = 0.01f,
                pitchspeed = -0.01f,
                yawspeed = 0.2f,
                poseCovariance = FloatArray(21) { if (it == 0) 0.01f else 0f },
                velocityCovariance = FloatArray(21) { if (it == 0) 0.05f else 0f },
                frameId = MavlinkConstants.MAV_FRAME_LOCAL_FRD,
                childFrameId = MavlinkConstants.MAV_FRAME_BODY_FRD,
                resetCounter = 2,
                estimatorType = MavlinkConstants.MAV_ESTIMATOR_TYPE_VIO,
            ),
        )

        val parser = MavlinkV2Parser()
        messages.forEachIndexed { idx, original ->
            val wire = MavlinkV2Codec.encode(original, seq = idx, sysId = 7, compId = 191)
            val frames = parser.feed(wire)
            assertEquals("Expected 1 frame for ${original::class.simpleName}", 1, frames.size)
            assertEquals(idx, frames[0].seq)
            assertEquals(7, frames[0].sysId)
            assertEquals(191, frames[0].compId)
            val decoded = MavlinkV2Codec.decode(frames[0])
            assertEquals("Round-trip mismatch for ${original::class.simpleName}", original, decoded)
        }
    }

    @Test
    fun streamingParserHandlesByteByByteFragmentationAndNoiseWithFakeStx() {
        val hb = MavlinkHeartbeat(customMode = 99L)
        val att = MavlinkAttitude(
            timeBootMs = 5000L,
            roll = 0.1f,
            pitch = -0.2f,
            yaw = 0.3f,
        )
        val pkt1 = MavlinkV2Codec.encode(hb, seq = 10, sysId = 1, compId = 1)
        val pkt2 = MavlinkV2Codec.encode(att, seq = 11, sysId = 1, compId = 1)

        // Construct noisy stream containing:
        //  - random garbage
        //  - fake 0xFD with corrupted HEARTBEAT (bad CRC) immediately followed by pkt1
        //  - another fake 0xFD followed immediately by pkt2 (tests sliding resync!)
        val corruptedHb = pkt1.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        val stream = byteArrayOf(0x00, 0x55, 0xAA.toByte(), 0xFD.toByte(), 0x05, 0x00, 0x00) +
            corruptedHb.copyOfRange(0, 6) + // truncated fake start containing 0xFD
            pkt1 +
            byteArrayOf(0xFD.toByte(), 0x09, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00, 0x00) + // fake HB header
            pkt2

        val parser = MavlinkV2Parser()
        val parsed = mutableListOf<MavlinkMessage>()
        for (b in stream) {
            val frames = parser.feed(b)
            for (f in frames) {
                MavlinkV2Codec.decode(f)?.let { parsed.add(it) }
            }
        }

        assertEquals(2, parsed.size)
        assertEquals(hb, parsed[0])
        assertEquals(att, parsed[1])
        assertTrue(parser.crcErrors > 0L)
    }

    @Test
    fun rep103ToFrdAndNedCoordinateConversionsAreExactAndInvertible() {
        // FLU (+X fwd, +Y left, +Z up) <-> FRD (+X fwd, +Y right, +Z down)
        val vFlu = Vec3(1.5, 2.0, 9.81)
        val vFrd = MavlinkCoordinates.fluToFrd(vFlu)
        assertEquals(1.5, vFrd.x, 1e-9)
        assertEquals(-2.0, vFrd.y, 1e-9)
        assertEquals(-9.81, vFrd.z, 1e-9)
        assertEquals(vFlu, MavlinkCoordinates.frdToFlu(vFrd))

        // Attitude: +30 deg roll, +15 deg pitch (nose down in FLU), +45 deg yaw (CCW/left in FLU)
        // In FRD: +30 deg roll, -15 deg pitch (nose down in FRD), -45 deg yaw (CCW/left in FRD)
        val roll = PI / 6.0
        val pitch = PI / 12.0
        val yaw = PI / 4.0
        val qFlu = Quaternion.fromEulerRpy(roll, pitch, yaw)
        val qFrd = MavlinkCoordinates.fluQuatToFrd(qFlu)
        val rpyFrd = qFrd.toEulerRpy()
        assertEquals(roll, rpyFrd.x, 1e-6)
        assertEquals(-pitch, rpyFrd.y, 1e-6)
        assertEquals(-yaw, rpyFrd.z, 1e-6)

        val qRoundTrip = MavlinkCoordinates.frdQuatToFlu(qFrd)
        val rpyRoundTrip = qRoundTrip.toEulerRpy()
        assertEquals(roll, rpyRoundTrip.x, 1e-6)
        assertEquals(pitch, rpyRoundTrip.y, 1e-6)
        assertEquals(yaw, rpyRoundTrip.z, 1e-6)

        // ENU <-> NED vector and attitude
        val vEnu = Vec3(10.0, 20.0, 5.0) // 10m East, 20m North, 5m Up
        val vNed = MavlinkCoordinates.enuToNed(vEnu) // 20m North, 10m East, -5m Down
        assertEquals(20.0, vNed.x, 1e-9)
        assertEquals(10.0, vNed.y, 1e-9)
        assertEquals(-5.0, vNed.z, 1e-9)
        assertEquals(vEnu, MavlinkCoordinates.nedToEnu(vNed))

        // Facing North in ENU (yaw = +90 deg) -> facing North in NED (yaw = 0 deg)
        val qFacingNorthEnu = Quaternion.fromEulerRpy(0.0, 0.0, PI / 2.0)
        val qFacingNorthNed = MavlinkCoordinates.enuFluQuatToNedFrd(qFacingNorthEnu)
        val rpyNed = qFacingNorthNed.toEulerRpy()
        assertEquals(0.0, rpyNed.x, 1e-6)
        assertEquals(0.0, rpyNed.y, 1e-6)
        assertEquals(0.0, rpyNed.z, 1e-6)

        // MAVLink [w, x, y, z] quaternion wire array conversion
        val mavQ = MavlinkCoordinates.toMavlinkQuatArray(qFrd)
        val restored = MavlinkCoordinates.fromMavlinkQuatArray(mavQ)
        assertEquals(qFrd.w, restored.w, 1e-5)
        assertEquals(qFrd.x, restored.x, 1e-5)
        assertEquals(qFrd.y, restored.y, 1e-5)
        assertEquals(qFrd.z, restored.z, 1e-5)
    }

    @Test
    fun callbackAdapterBridgesBusEnvelopesAndInboundCommands() = runBlocking {
        val bus = NodeBus()
        val txMessages = CopyOnWriteArrayList<MavlinkMessage>()
        val parser = MavlinkV2Parser()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val adapter = MavlinkAdapter(
            nodeBus = bus,
            config = MavlinkConfig(
                transportMode = MavlinkTransportMode.CALLBACK,
                heartbeatIntervalMs = 0L, // disable timer for deterministic assertions
                maxLinearSpeedMps = 2.0,
                maxAngularSpeedRadPerSec = 1.0,
            ),
            onTxBytes = { bytes ->
                parser.feed(bytes).forEach { frame ->
                    MavlinkV2Codec.decode(frame)?.let { txMessages.add(it) }
                }
            },
            scope = testScope,
        )
        adapter.start()

        try {
            val nowNs = 2_000_000_000L
            val ts = FoxgloveTime(2L, 0L)

            // 1. /imu/data_raw -> HIGHRES_IMU (with FLU -> FRD transform)
            val imuRaw = ImuRawMsg(
                timestamp = ts,
                accel = Vec3(0.5, 1.0, 9.81),
                gyro = Vec3(0.1, 0.2, 0.3),
            )
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_RAW,
                    schemaName = "nodedeck.ImuRaw",
                    encoding = "json",
                    publishTimeNs = nowNs,
                    logTimeNs = nowNs,
                    payload = ByteArray(0),
                    decoded = imuRaw,
                ),
            )
            val highres = txMessages.filterIsInstance<MavlinkHighresImu>().single()
            assertEquals(0.5f, highres.xacc, 1e-5f)
            assertEquals(-1.0f, highres.yacc, 1e-5f)
            assertEquals(-9.81f, highres.zacc, 1e-5f)
            assertEquals(0.1f, highres.xgyro, 1e-5f)
            assertEquals(-0.2f, highres.ygyro, 1e-5f)
            assertEquals(-0.3f, highres.zgyro, 1e-5f)

            // 2. /imu/data -> ATTITUDE
            val imuFused = ImuFusedMsg(
                timestamp = ts,
                orientation = Quaternion.fromEulerRpy(0.1, 0.2, 0.3),
                linear_accel = Vec3(),
                gravity = Vec3(0.0, 0.0, 9.81),
                angular_velocity = Vec3(0.01, 0.02, 0.03),
            )
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_FUSED,
                    schemaName = "nodedeck.ImuFused",
                    encoding = "json",
                    publishTimeNs = nowNs,
                    logTimeNs = nowNs,
                    payload = ByteArray(0),
                    decoded = imuFused,
                ),
            )
            val att = txMessages.filterIsInstance<MavlinkAttitude>().single()
            assertEquals(0.1f, att.roll, 1e-4f)
            assertEquals(-0.2f, att.pitch, 1e-4f)
            assertEquals(-0.3f, att.yaw, 1e-4f)
            assertEquals(0.01f, att.rollspeed, 1e-5f)
            assertEquals(-0.02f, att.pitchspeed, 1e-5f)
            assertEquals(-0.03f, att.yawspeed, 1e-5f)

            // 3. /arcore/odom -> VISION_POSITION_ESTIMATE + ODOMETRY
            val odom = OdometryMsg(
                timestamp = ts,
                pose = Pose3D(
                    position = Vec3(1.0, 2.0, 3.0),
                    orientation = Quaternion.fromEulerRpy(0.0, 0.0, 0.5),
                ),
                linear_velocity = Vec3(0.5, 0.25, 0.0),
                angular_velocity = Vec3(0.0, 0.0, 0.4),
            )
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.ARCORE_ODOM,
                    schemaName = "nodedeck.Odometry",
                    encoding = "json",
                    publishTimeNs = nowNs,
                    logTimeNs = nowNs,
                    payload = ByteArray(0),
                    decoded = odom,
                ),
            )
            val vpe = txMessages.filterIsInstance<MavlinkVisionPositionEstimate>().single()
            val mavOdom = txMessages.filterIsInstance<MavlinkOdometry>().single()
            assertEquals(1.0f, vpe.x, 1e-5f)
            assertEquals(-2.0f, vpe.y, 1e-5f)
            assertEquals(-3.0f, vpe.z, 1e-5f)
            assertEquals(-0.5f, vpe.yaw, 1e-4f)
            assertEquals(0.5f, mavOdom.vx, 1e-5f)
            assertEquals(-0.25f, mavOdom.vy, 1e-5f)
            assertEquals(-0.4f, mavOdom.yawspeed, 1e-5f)

            // 4. /cmd_vel -> SET_POSITION_TARGET_LOCAL_NED (velocity-only)
            val cmdVel = CmdVelMsg(
                timestamp = ts,
                linear_x = 1.2,
                linear_y = 0.4,
                angular_z = 0.6,
                source = "foxglove",
            )
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.CMD_VEL,
                    schemaName = "nodedeck.CmdVel",
                    encoding = "json",
                    publishTimeNs = nowNs,
                    logTimeNs = nowNs,
                    payload = ByteArray(0),
                    decoded = cmdVel,
                ),
            )
            val target = txMessages.filterIsInstance<MavlinkSetPositionTargetLocalNed>().single()
            assertEquals(MavlinkConstants.POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY, target.typeMask)
            assertEquals(1.2f, target.vx, 1e-5f)
            assertEquals(-0.4f, target.vy, 1e-5f)
            assertEquals(-0.6f, target.yawRate, 1e-5f)

            // 5. Inbound MANUAL_CONTROL -> NodeBus.inboundCmdVel
            val receivedCmd = CompletableDeferred<CmdVelMsg>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                receivedCmd.complete(bus.inboundCmdVel.first())
            }

            val manualWire = MavlinkV2Codec.encode(
                MavlinkManualControl(x = 500, y = 500, z = 500, r = -500, buttons = 0, target = 1),
                seq = 1,
                sysId = 255,
                compId = 190,
            )
            adapter.feedRxBytes(manualWire)
            val inbound = withTimeout(2000L) { receivedCmd.await() }
            collector.cancel()
            assertEquals(1.0, inbound.linear_x, 1e-6) // 500/1000 * 2.0
            assertEquals(-1.0, inbound.linear_y, 1e-6) // -(500/1000) * 2.0
            assertEquals(0.5, inbound.angular_z, 1e-6) // -(-500/1000) * 1.0
            assertEquals("mavlink_manual", inbound.source)

            // 6. Inbound COMMAND_LONG disarm -> NodeBus.setEstop(true)
            assertFalse(bus.estopActive.value)
            val disarmWire = MavlinkV2Codec.encode(
                MavlinkCommandLong(
                    command = MavlinkConstants.MAV_CMD_COMPONENT_ARM_DISARM,
                    param1 = 0f,
                ),
                seq = 2,
                sysId = 255,
                compId = 190,
            )
            adapter.feedRxBytes(disarmWire)
            assertTrue(bus.estopActive.value)
        } finally {
            adapter.stop()
            testScope.cancel()
        }
    }

    @Test
    fun udpLoopbackTransmitsHeartbeatAndReceivesInboundTarget() = runBlocking {
        val bus = NodeBus()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        // Bind a mock GCS UDP socket on an ephemeral port
        val gcsSocket = DatagramSocket(null).apply {
            reuseAddress = true
            soTimeout = 3000
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val gcsPort = gcsSocket.localPort

        val adapter = MavlinkAdapter(
            nodeBus = bus,
            config = MavlinkConfig(
                transportMode = MavlinkTransportMode.UDP,
                remoteHost = "127.0.0.1",
                remotePort = gcsPort,
                localUdpPort = 0, // ephemeral port
                heartbeatIntervalMs = 200L,
            ),
            scope = testScope,
        )

        try {
            adapter.start()
            assertTrue(adapter.isRunning.value)
            assertTrue(adapter.boundLocalUdpPort > 0)

            // 1. Verify GCS receives a valid MAVLink v2 HEARTBEAT over real UDP loopback
            val rxBuf = ByteArray(512)
            val dgram = DatagramPacket(rxBuf, rxBuf.size)
            gcsSocket.receive(dgram)
            val gcsParser = MavlinkV2Parser()
            val frames = gcsParser.feed(rxBuf, 0, dgram.length)
            assertEquals(1, frames.size)
            val hb = MavlinkV2Codec.decode(frames[0]) as? MavlinkHeartbeat
            assertNotNull(hb)
            assertEquals(MavlinkConstants.MAV_TYPE_ONBOARD_CONTROLLER, hb!!.type)
            assertEquals(MavlinkConstants.MAV_AUTOPILOT_INVALID, hb.autopilot)

            // 2. Send SET_POSITION_TARGET_LOCAL_NED from mock GCS to adapter's UDP port and verify NodeBus receives it
            val inboundCmd = CompletableDeferred<CmdVelMsg>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                inboundCmd.complete(bus.inboundCmdVel.first())
            }

            val targetWire = MavlinkV2Codec.encode(
                MavlinkSetPositionTargetLocalNed(
                    timeBootMs = 1234L,
                    vx = 0.75f,
                    vy = -0.25f,
                    vz = 0f,
                    yawRate = -0.5f,
                    typeMask = MavlinkConstants.POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY,
                ),
                seq = 5,
                sysId = 255,
                compId = 190,
            )
            val sendPacket = DatagramPacket(
                targetWire,
                targetWire.size,
                InetAddress.getByName("127.0.0.1"),
                adapter.boundLocalUdpPort,
            )
            gcsSocket.send(sendPacket)

            val received = withTimeout(3000L) { inboundCmd.await() }
            collector.cancel()
            assertEquals(0.75, received.linear_x, 1e-5)
            assertEquals(0.25, received.linear_y, 1e-5) // -(-0.25)
            assertEquals(0.5, received.angular_z, 1e-5) // -(-0.5)
            assertEquals("mavlink_target", received.source)
        } finally {
            adapter.stop()
            gcsSocket.close()
            testScope.cancel()
        }
    }
}
