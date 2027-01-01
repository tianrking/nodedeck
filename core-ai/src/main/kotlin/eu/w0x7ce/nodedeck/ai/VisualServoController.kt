package eu.w0x7ce.nodedeck.ai

import eu.w0x7ce.nodedeck.core.model.ArucoMarkersMsg
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
enum class ServoTargetMode(val label: String) {
    OBJECT_CLASS("YOLO Target Class"),
    ARUCO_MARKER("ArUco Marker ID"),
}

@Serializable
data class VisualServoConfig(
    val enabled: Boolean = false,
    val targetMode: ServoTargetMode = ServoTargetMode.OBJECT_CLASS,
    val targetLabel: String = "person",
    val targetArucoId: Int = 0,
    val targetDistanceM: Double = 0.6,
    val kpLinear: Double = 0.8,
    val kpAngular: Double = 1.4,
    val maxLinearMps: Double = 0.6,
    val maxAngularRadPs: Double = 1.2,
    val distanceDeadbandM: Double = 0.05,
    val lateralDeadbandM: Double = 0.04,
    val lostTimeoutMs: Long = 500L,
)

/**
 * Closed-loop visual servoing controller turning 3D object detections, ArUco poses,
 * or 2D bounding boxes into safe REP-103 `/cmd_vel` velocity commands.
 */
class VisualServoController(
    @Volatile var config: VisualServoConfig = VisualServoConfig(),
) {
    @Volatile private var lastTargetSeenNs: Long = 0L
    @Volatile private var lostStopSent: Boolean = true

    fun computeFromObjects3D(objects: Objects3DMsg, nowNs: Long): CmdVelMsg? {
        val cfg = config
        if (!cfg.enabled || cfg.targetMode != ServoTargetMode.OBJECT_CLASS) return null

        val target = objects.objects
            .filter { it.label.equals(cfg.targetLabel, ignoreCase = true) }
            .maxByOrNull { it.score }
            ?: return null

        // In REP-103 base_link: +X forward (distance), +Y left (lateral error)
        return computeFromBaseError(
            distForwardM = target.position_base.x,
            lateralLeftM = target.position_base.y,
            nowNs = nowNs,
            source = "visual_servo_3d",
            cfg = cfg,
        )
    }

    fun computeFromAruco(markers: ArucoMarkersMsg, nowNs: Long): CmdVelMsg? {
        val cfg = config
        if (!cfg.enabled || cfg.targetMode != ServoTargetMode.ARUCO_MARKER) return null

        val target = markers.markers.firstOrNull { it.id == cfg.targetArucoId } ?: return null
        return computeFromBaseError(
            distForwardM = target.pose_base.position.x,
            lateralLeftM = target.pose_base.position.y,
            nowNs = nowNs,
            source = "visual_servo_aruco",
            cfg = cfg,
        )
    }

    /**
     * Fallback 2D servo when depth map is unavailable: centers target horizontally (angular_z)
     * and estimates rough forward/back error from bounding box height ratio.
     */
    fun computeFromDetections2D(
        detections: DetectionsMsg,
        imgWidth: Int,
        imgHeight: Int,
        nowNs: Long,
    ): CmdVelMsg? {
        val cfg = config
        if (!cfg.enabled || cfg.targetMode != ServoTargetMode.OBJECT_CLASS) return null
        if (imgWidth <= 0 || imgHeight <= 0) return null

        val target = detections.detections
            .filter { it.label.equals(cfg.targetLabel, ignoreCase = true) }
            .maxByOrNull { it.score }
            ?: return null

        lastTargetSeenNs = nowNs
        lostStopSent = false

        // Normalized horizontal offset: +1 when target is on the LEFT (need +angular_z CCW), -1 on RIGHT
        val normErrLeft = -((target.cx / imgWidth.toDouble()) - 0.5) * 2.0
        val wz = if (abs(normErrLeft) < cfg.lateralDeadbandM) 0.0
        else (normErrLeft * cfg.kpAngular).coerceIn(-cfg.maxAngularRadPs, cfg.maxAngularRadPs)

        // Desired bbox height fraction ~ 0.45 -> drive forward when smaller, back off when larger
        val heightFrac = (target.h / imgHeight.toDouble()).coerceIn(0.01, 1.0)
        val distErr = 0.45 - heightFrac
        val vx = if (abs(distErr) < 0.05) 0.0
        else (distErr * cfg.kpLinear).coerceIn(-cfg.maxLinearMps, cfg.maxLinearMps)

        return CmdVelMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
            linear_x = vx,
            linear_y = 0.0,
            angular_z = wz,
            timeout_ms = cfg.lostTimeoutMs,
            source = "visual_servo_2d",
        )
    }

    /** Emits a single zero-velocity stop command if the tracked target vanished past `lostTimeoutMs`. */
    fun checkLostTimeout(nowNs: Long): CmdVelMsg? {
        val cfg = config
        if (!cfg.enabled || lostStopSent || lastTargetSeenNs == 0L) return null
        val elapsedMs = (nowNs - lastTargetSeenNs) / 1_000_000L
        if (elapsedMs >= cfg.lostTimeoutMs) {
            lostStopSent = true
            return CmdVelMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                linear_x = 0.0,
                linear_y = 0.0,
                angular_z = 0.0,
                timeout_ms = 0L,
                source = "visual_servo_lost",
            )
        }
        return null
    }

    private fun computeFromBaseError(
        distForwardM: Double,
        lateralLeftM: Double,
        nowNs: Long,
        source: String,
        cfg: VisualServoConfig,
    ): CmdVelMsg {
        lastTargetSeenNs = nowNs
        lostStopSent = false

        val distErr = distForwardM - cfg.targetDistanceM
        val vx = if (abs(distErr) <= cfg.distanceDeadbandM) 0.0
        else (distErr * cfg.kpLinear).coerceIn(-cfg.maxLinearMps, cfg.maxLinearMps)

        // REP-103: target on +Y (left) -> positive angular_z (turn CCW / left)
        val wz = if (abs(lateralLeftM) <= cfg.lateralDeadbandM) 0.0
        else (lateralLeftM * cfg.kpAngular).coerceIn(-cfg.maxAngularRadPs, cfg.maxAngularRadPs)

        return CmdVelMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
            linear_x = vx,
            linear_y = 0.0,
            angular_z = wz,
            timeout_ms = cfg.lostTimeoutMs,
            source = source,
        )
    }
}
