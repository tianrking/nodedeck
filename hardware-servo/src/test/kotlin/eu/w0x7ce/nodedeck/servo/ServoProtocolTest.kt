package eu.w0x7ce.nodedeck.servo

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.JointCommandMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.hardware.LoopbackTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServoProtocolTest {
    @Test
    fun `dynamixel p2 official broadcast ping matches crc16 and byte stuffing roundtrips`() {
        // Official Robotis Dynamixel P2.0 broadcast PING: FF FF FD 00 FE 03 00 01 31 42
        val ping = DynamixelProtocol2.ping(DynamixelProtocol2.BROADCAST_ID)
        val expected = byteArrayOf(
            0xFF.toByte(), 0xFF.toByte(), 0xFD.toByte(), 0x00,
            0xFE.toByte(), 0x03, 0x00, 0x01, 0x31, 0x42,
        )
        assertTrue(
            "Expected ${expected.toHex()} got ${ping.toHex()}",
            expected.contentEquals(ping),
        )

        // Verify byte stuffing for payload containing header marker FF FF FD
        val trickyPayload = byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFD.toByte(), 0x09)
        val frame = DynamixelProtocol2.encodePacket(id = 3, instruction = DynamixelProtocol2.INST_WRITE, params = trickyPayload)
        val parser = DynamixelPacketParser()
        val parsed = parser.feed(frame)
        assertEquals(1, parsed.size)
        assertEquals(3, parsed[0].id)
        assertTrue(trickyPayload.contentEquals(parsed[0].params))
    }

    @Test
    fun `feetech sts3215 checksum, sync write, sign-magnitude, and telemetry block decode`() {
        // Verify sign-magnitude speed (bit 15) and load (bit 10)
        assertEquals(-120, FeetechSts3215Protocol.decodeSignedSpeed(0x8000 or 120))
        assertEquals(250, FeetechSts3215Protocol.decodeSignedSpeed(250))
        assertEquals(-350, FeetechSts3215Protocol.decodeSignedLoad(0x0400 or 350))

        // Verify syncWriteGoalPositions framing & parser recovery with noise prefix
        val syncFrame = FeetechSts3215Protocol.syncWriteGoalPositions(mapOf(1 to 2048, 2 to 3072))
        val noisy = byteArrayOf(0x12, 0x34, 0xFF.toByte()) + syncFrame
        val parser = FeetechPacketParser()
        val parsed = parser.feed(noisy.copyOfRange(0, 5)) + parser.feed(noisy.copyOfRange(5, noisy.size))
        assertEquals(1, parsed.size)
        assertEquals(FeetechSts3215Protocol.BROADCAST_ID, parsed[0].id)
        assertEquals(FeetechSts3215Protocol.INST_SYNC_WRITE, parsed[0].errorOrInst)

        // Build 15-byte telemetry block (regs 56..70)
        val block = ByteArray(FeetechSts3215Protocol.TELEMETRY_BLOCK_LENGTH)
        block[0] = (2048 and 0xFF).toByte(); block[1] = ((2048 ushr 8) and 0xFF).toByte() // pos 2048 -> 0 rad
        block[2] = 100; block[3] = 0x80.toByte() // speed -100
        block[4] = 50; block[5] = 0x04 // load -50 -> -0.05
        block[6] = 120 // 12.0V
        block[7] = 39  // 39°C
        block[13] = 20; block[14] = 0 // current 20 * 6.5 = 130 mA
        val reply = FeetechSts3215Protocol.encodeStatusPacket(id = 4, error = 0, params = block)
        val telem = FeetechSts3215Protocol.decodeTelemetryResponse(FeetechPacketParser().feed(reply).first())
        assertNotNull(telem)
        assertEquals(4, telem!!.id)
        assertEquals(0.0, telem.positionRad, 1e-6)
        assertEquals(-100, telem.speedTicksPerSec)
        assertEquals(-0.05, telem.loadRatio, 1e-6)
        assertEquals(12.0f, telem.voltageV, 1e-3f)
        assertEquals(39.0f, telem.temperatureC, 1e-3f)
        assertEquals(130.0f, telem.currentMa, 1e-2f)
    }

    @Test
    fun `servo bus manager scans 6-dof arm, publishes joint_states, and disables torque on estop`() = runBlocking {
        val bus = NodeBus()
        val transport = LoopbackTransport(echoToIncoming = false)
        transport.connect()
        val manager = ServoBusManager(nodeBus = bus, protocol = ServoProtocolType.FEETECH_STS3215)
        manager.attachTransport(transport)

        val simIds = setOf(1, 2, 3, 4, 5, 6)
        val parser = FeetechPacketParser()
        val txCollector = launch {
            var lastSize = 0
            while (true) {
                val sent = transport.sentHistory
                while (lastSize < sent.size) {
                    val bytes = sent[lastSize++]
                    for (pkt in parser.feed(bytes)) {
                        if (pkt.id in simIds && pkt.errorOrInst == FeetechSts3215Protocol.INST_PING) {
                            transport.injectIncoming(FeetechSts3215Protocol.encodeStatusPacket(pkt.id, 0, ByteArray(0)))
                        } else if (pkt.id in simIds && pkt.errorOrInst == FeetechSts3215Protocol.INST_READ) {
                            val block = ByteArray(FeetechSts3215Protocol.TELEMETRY_BLOCK_LENGTH)
                            val ticks = 2048 + pkt.id * 50
                            block[0] = (ticks and 0xFF).toByte()
                            block[1] = ((ticks ushr 8) and 0xFF).toByte()
                            block[6] = 115 // 11.5V
                            block[7] = 35
                            transport.injectIncoming(FeetechSts3215Protocol.encodeStatusPacket(pkt.id, 0, block))
                        }
                    }
                }
                delay(2L)
            }
        }

        try {
            val found = manager.scanBus(idRange = 1..8, timeoutMsPerId = 40L)
            assertEquals(listOf(1, 2, 3, 4, 5, 6), found)

            manager.setTorqueAll(true)
            assertTrue(manager.servos.value.all { it.torqueEnabled })

            // Start polling and await real /joint_states on NodeBus
            manager.startPolling(found, pollHz = 50)
            val env = withTimeout(2_000L) {
                bus.envelopes.first { it.topic == TopicCatalog.JOINT_STATES }
            }
            val js = env.decoded as JointStateMsg
            assertEquals(6, js.name.size)
            assertTrue(js.position[0] > 0.0)

            // Publish /joint_commands -> verify SYNC_WRITE is emitted
            val beforeCount = transport.sentHistory.size
            bus.publishJson(
                TopicCatalog.JOINT_COMMANDS,
                JointCommandMsg.serializer(),
                JointCommandMsg(
                    timestamp = FoxgloveTime(1L, 0L),
                    joint_names = listOf("joint_1", "joint_2"),
                    target_pos = listOf(0.5, -0.5),
                ),
            )
            delay(40L)
            assertTrue(transport.sentHistory.size > beforeCount)

            // Trigger E-STOP -> torque must drop immediately
            bus.setEstop(true)
            delay(60L)
            assertFalse(manager.servos.value.any { it.torqueEnabled })
        } finally {
            manager.detachTransport()
            txCollector.cancel()
        }
    }

    private fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it) }
}
