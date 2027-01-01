package eu.w0x7ce.nodedeck.core

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Rep103Transform
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.CameraTimestampSource
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CoreModelTest {
    @Test
    fun `time sync clock bridges monotonic unknown camera into boottime`() {
        var boot = 10_000_000_000L
        var mono = 4_000_000_000L
        val clock = TimeSyncClock(
            boottimeNsProvider = { boot },
            monotonicNsProvider = { mono },
            wallClockMsProvider = { 1_700_000_000_000L },
        )
        // Device sleeps 5 seconds: boot advances 5s, mono stays constant
        boot += 5_000_000_000L
        val offset = clock.recalibrateMonotonicOffset()
        assertEquals(11_000_000_000L, offset)

        val normalized = clock.normalizeCameraTimestampNs(
            rawTimestampNs = mono + 33_000_000L,
            source = CameraTimestampSource.MONOTONIC_UNKNOWN,
        )
        assertEquals(boot + 33_000_000L, normalized)

        val passthrough = clock.normalizeCameraTimestampNs(
            rawTimestampNs = boot + 16_000_000L,
            source = CameraTimestampSource.REALTIME_BOOTTIME,
        )
        assertEquals(boot + 16_000_000L, passthrough)
    }

    @Test
    fun `rep103 portrait upright maps rear camera forward to +X, left to +Y, up to +Z`() {
        // Android portrait frame: rear camera forward is (0, 0, -1), left is (-1, 0, 0), up is (0, 1, 0)
        val fwd = Rep103Transform.androidSensorToRep103(Vec3(0.0, 0.0, -1.0), MountOrientation.PORTRAIT_UPRIGHT)
        val left = Rep103Transform.androidSensorToRep103(Vec3(-1.0, 0.0, 0.0), MountOrientation.PORTRAIT_UPRIGHT)
        val up = Rep103Transform.androidSensorToRep103(Vec3(0.0, 1.0, 0.0), MountOrientation.PORTRAIT_UPRIGHT)

        assertVecClose(Vec3(1.0, 0.0, 0.0), fwd)
        assertVecClose(Vec3(0.0, 1.0, 0.0), left)
        assertVecClose(Vec3(0.0, 0.0, 1.0), up)
    }

    @Test
    fun `rep103 flat screen up maps top edge to +X, left edge to +Y, screen normal to +Z`() {
        val fwd = Rep103Transform.androidSensorToRep103(Vec3(0.0, 1.0, 0.0), MountOrientation.FLAT_SCREEN_UP)
        val left = Rep103Transform.androidSensorToRep103(Vec3(-1.0, 0.0, 0.0), MountOrientation.FLAT_SCREEN_UP)
        val up = Rep103Transform.androidSensorToRep103(Vec3(0.0, 0.0, 1.0), MountOrientation.FLAT_SCREEN_UP)

        assertVecClose(Vec3(1.0, 0.0, 0.0), fwd)
        assertVecClose(Vec3(0.0, 1.0, 0.0), left)
        assertVecClose(Vec3(0.0, 0.0, 1.0), up)
    }

    @Test
    fun `quaternion euler roundtrip preserves roll pitch yaw`() {
        val q = Quaternion.fromEulerRpy(0.25, -0.15, 0.8)
        val rpy = q.toEulerRpy()
        assertEquals(0.25, rpy.x, 1e-6)
        assertEquals(-0.15, rpy.y, 1e-6)
        assertEquals(0.8, rpy.z, 1e-6)
    }

    @Test
    fun `node bus publishes typed json and enforces estop clamping`() = runTest {
        val bus = NodeBus()
        var receivedTopic = ""
        val job = launch {
            val env = bus.envelopes.first()
            receivedTopic = env.topic
        }
        kotlinx.coroutines.yield()

        bus.publishJson(
            TopicCatalog.IMU_RAW,
            ImuRawMsg.serializer(),
            ImuRawMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(1_000_000_000L),
                accel = Vec3(0.0, 0.0, 9.81),
                gyro = Vec3(0.01, -0.02, 0.03),
            ),
        )
        job.join()
        assertEquals(TopicCatalog.IMU_RAW, receivedTopic)

        // Activate E-STOP and verify cmd_vel gets zeroed
        bus.setEstop(true)
        var clamped: CmdVelMsg? = null
        val cmdJob = launch {
            clamped = bus.inboundCmdVel.first()
        }
        kotlinx.coroutines.yield()
        bus.emitInboundCmdVel(
            CmdVelMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(2_000_000_000L),
                linear_x = 1.5,
                angular_z = 0.8,
            ),
        )
        cmdJob.join()
        assertTrue(clamped != null)
        assertEquals(0.0, clamped!!.linear_x, 1e-9)
        assertEquals(0.0, clamped!!.angular_z, 1e-9)
        assertEquals("estop_clamped", clamped!!.source)
    }

    private fun assertVecClose(expected: Vec3, actual: Vec3, eps: Double = 1e-6) {
        assertTrue("Expected $expected but got $actual", abs(expected.x - actual.x) < eps)
        assertTrue("Expected $expected but got $actual", abs(expected.y - actual.y) < eps)
        assertTrue("Expected $expected but got $actual", abs(expected.z - actual.z) < eps)
    }
}
