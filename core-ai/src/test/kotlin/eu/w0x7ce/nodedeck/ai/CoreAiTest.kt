package eu.w0x7ce.nodedeck.ai

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CameraInfoMsg
import eu.w0x7ce.nodedeck.core.model.Detection2D
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import eu.w0x7ce.nodedeck.core.model.Object3D
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.Pose3D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreAiTest {
    @Test
    fun `yolo transposed decoder un-letterboxes, runs nms, and tracks ids`() {
        val numAttrs = 4 + YoloPostProcessor.COCO_LABELS.size // 84
        val numBoxes = 3
        val tensor = FloatArray(numAttrs * numBoxes)
        fun set(box: Int, attr: Int, v: Float) { tensor[attr * numBoxes + box] = v }

        // Box 0: person, high score
        set(0, 0, 320f); set(0, 1, 320f); set(0, 2, 120f); set(0, 3, 240f)
        set(0, 4 + 0, 0.91f)
        // Box 1: duplicate person overlapping heavily (should be suppressed by NMS)
        set(1, 0, 324f); set(1, 1, 322f); set(1, 2, 118f); set(1, 3, 238f)
        set(1, 4 + 0, 0.72f)
        // Box 2: cup far away
        set(2, 0, 120f); set(2, 1, 200f); set(2, 2, 40f); set(2, 3, 50f)
        set(2, 4 + 41, 0.85f)

        val lb = YoloPostProcessor.LetterboxInfo.compute(srcW = 640, srcH = 480, inputW = 640, inputH = 640)
        val dets = YoloPostProcessor.decode(tensor, dim1 = numAttrs, dim2 = numBoxes, letterbox = lb)
        assertEquals(2, dets.size)
        assertEquals("person", dets[0].label)
        assertEquals(320f, dets[0].cx, 1f)
        assertEquals(240f, dets[0].cy, 1f) // 320 - 80 padY
        assertEquals("cup", dets[1].label)

        val tracker = SimpleIouTracker()
        val f1 = tracker.update(dets)
        assertTrue(f1.all { it.track_id > 0 })
        val f2 = tracker.update(dets.map { it.copy(cx = it.cx + 4f, cy = it.cy + 2f) })
        assertEquals(f1[0].track_id, f2[0].track_id)
        assertEquals(f1[1].track_id, f2[1].track_id)
    }

    @Test
    fun `depth 3d projector maps optical frame to rep103 base_link and world`() {
        val camInfo = CameraInfoMsg(
            timestamp = FoxgloveTime(1L, 0L),
            width = 640,
            height = 480,
            fx = 500.0,
            fy = 500.0,
            cx = 320.0,
            cy = 240.0,
        )
        val depthW = 160
        val depthH = 120
        val depth = ShortArray(depthW * depthH) { 2000.toShort() } // 2.0 m uniform

        val dets = DetectionsMsg(
            timestamp = FoxgloveTime(1L, 0L),
            infer_ms = 12f,
            detections = listOf(
                Detection2D(cx = 420f, cy = 240f, w = 80f, h = 100f, class_id = 0, label = "person", score = 0.9f),
            ),
        )
        val odom = OdometryMsg(
            timestamp = FoxgloveTime(1L, 0L),
            pose = Pose3D(position = Vec3(1.0, 2.0, 0.0), orientation = Quaternion.IDENTITY),
        )

        val obj3d = Depth3DProjector.project(dets, camInfo, depth, depthW, depthH, odom = odom)
        assertEquals(1, obj3d.objects.size)
        val o = obj3d.objects.first()
        assertEquals(2.0, o.depth_m, 1e-3)
        // x_cam = (420-320)*2/500 = +0.4m right
        assertEquals(0.4, o.position_camera.x, 1e-3)
        assertEquals(2.0, o.position_camera.z, 1e-3)
        // REP-103 base_link: +X = 2.0m fwd, +Y = -0.4m (right)
        assertEquals(2.0, o.position_base.x, 1e-3)
        assertEquals(-0.4, o.position_base.y, 1e-3)
        assertEquals(3.0, o.position_world!!.x, 1e-3)
        assertEquals(1.6, o.position_world!!.y, 1e-3)
    }

    @Test
    fun `fiducial marker detector recovers exact aruco ids and 3d depth`() {
        val w = 320
        val h = 240
        val camInfo = CameraInfoMsg(
            timestamp = FoxgloveTime(1L, 0L),
            width = w,
            height = h,
            fx = 300.0,
            fy = 300.0,
            cx = 160.0,
            cy = 120.0,
        )
        for (expectedId in listOf(0, 7, 23)) {
            val luma = FiducialMarkerDetector.renderSyntheticMarkerGray(
                markerId = expectedId,
                imgW = w,
                imgH = h,
                centerX = 160,
                centerY = 120,
                sizePx = 100,
            )
            val result = FiducialMarkerDetector.detect(
                luma = luma,
                width = w,
                height = h,
                cameraInfo = camInfo,
                markerSizeM = 0.10,
            )
            assertEquals("Expected marker $expectedId to be detected", 1, result.markers.size)
            val marker = result.markers.first()
            assertEquals(expectedId, marker.id)
            // Pinhole distance: Z = fx * sizeM / sizePx = 300 * 0.10 / 100 = 0.30m
            assertEquals(0.30, marker.pose_camera.position.z, 0.05)
            assertEquals(0.30, marker.pose_base.position.x, 0.05)
        }
    }

    @Test
    fun `visual servo controller computes signed cmd_vel, deadband, clamp, and lost stop`() {
        val servo = VisualServoController(
            VisualServoConfig(
                enabled = true,
                targetMode = ServoTargetMode.OBJECT_CLASS,
                targetLabel = "person",
                targetDistanceM = 0.6,
                kpLinear = 0.8,
                kpAngular = 1.4,
                maxLinearMps = 0.5,
                maxAngularRadPs = 1.0,
                distanceDeadbandM = 0.05,
                lateralDeadbandM = 0.04,
                lostTimeoutMs = 500L,
            ),
        )
        val objFarLeft = Objects3DMsg(
            timestamp = FoxgloveTime(1L, 0L),
            objects = listOf(
                eu.w0x7ce.nodedeck.core.model.Object3D(
                    class_id = 0,
                    label = "person",
                    score = 0.9f,
                    position_camera = Vec3(-0.3, 0.0, 2.0),
                    position_base = Vec3(2.0, 0.3, 0.0),
                    depth_m = 2.0,
                ),
            ),
        )
        val cmd = servo.computeFromObjects3D(objFarLeft, nowNs = 1_000_000_000L)
        assertNotNull(cmd)
        assertEquals(0.5, cmd!!.linear_x, 1e-6) // clamped
        assertTrue(cmd.angular_z > 0.0) // target on +Y left -> turn CCW (+)

        // Deadband check
        val objAtGoal = objFarLeft.copy(
            objects = listOf(objFarLeft.objects.first().copy(position_base = Vec3(0.61, 0.02, 0.0))),
        )
        val zeroCmd = servo.computeFromObjects3D(objAtGoal, nowNs = 1_100_000_000L)
        assertEquals(0.0, zeroCmd!!.linear_x, 1e-6)
        assertEquals(0.0, zeroCmd.angular_z, 1e-6)

        // Not lost yet at +200ms
        assertNull(servo.checkLostTimeout(nowNs = 1_300_000_000L))
        // Lost past 500ms -> emits zero stop once
        val stop = servo.checkLostTimeout(nowNs = 1_700_000_000L)
        assertNotNull(stop)
        assertEquals(0.0, stop!!.linear_x, 1e-9)
        assertEquals("visual_servo_lost", stop.source)
        assertNull(servo.checkLostTimeout(nowNs = 2_000_000_000L))
    }
}
