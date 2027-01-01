package eu.w0x7ce.nodedeck.core.model

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import kotlinx.serialization.Serializable

@Serializable
data class FoxgloveTime(
    val sec: Long,
    val nsec: Long,
)

@Serializable
data class Pose3D(
    val position: Vec3 = Vec3(),
    val orientation: Quaternion = Quaternion.IDENTITY,
)

@Serializable
data class PoseInFrameMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String,
    val pose: Pose3D,
)

@Serializable
data class FrameTransform(
    val timestamp: FoxgloveTime,
    val parent_frame_id: String,
    val child_frame_id: String,
    val translation: Vec3 = Vec3(),
    val rotation: Quaternion = Quaternion.IDENTITY,
)

@Serializable
data class FrameTransformsMsg(
    val transforms: List<FrameTransform>,
)

@Serializable
data class CompressedImageMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val data: String, // Base64 for JSON schema compatibility
    val format: String = "jpeg", // "jpeg" or "h264"
    val width: Int = 0,
    val height: Int = 0,
    val exposure_ns: Long = 0L,
    val iso: Int = 0,
    val focus_distance: Float = 0f,
)

@Serializable
data class CompressedVideoMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val data: String, // Base64 Annex-B H.264 access unit for foxglove.CompressedVideo
    val format: String = "h264",
    val width: Int = 0,
    val height: Int = 0,
    val is_keyframe: Boolean = false,
)

@Serializable
data class CameraInfoMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val width: Int,
    val height: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val d: List<Double> = listOf(0.0, 0.0, 0.0, 0.0, 0.0),
)

@Serializable
data class DepthImageMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val width: Int,
    val height: Int,
    val encoding: String = "16UC1",
    val data_base64: String,
    val min_mm: Int = 0,
    val max_mm: Int = 0,
)

@Serializable
enum class TrackingState {
    TRACKING,
    PAUSED,
    LOST,
    UNAVAILABLE,
}

@Serializable
data class OdometryMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "odom",
    val child_frame_id: String = "base_link",
    val pose: Pose3D,
    val linear_velocity: Vec3 = Vec3(),
    val angular_velocity: Vec3 = Vec3(),
    val tracking_state: TrackingState = TrackingState.TRACKING,
)

@Serializable
data class Point3Confidence(
    val x: Float,
    val y: Float,
    val z: Float,
    val confidence: Float = 1f,
    val feature_id: Int = 0,
)

@Serializable
data class PointCloudMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "odom",
    val points: List<Point3Confidence>,
)

@Serializable
data class ImuRawMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "imu_link",
    val accel: Vec3,
    val gyro: Vec3,
    val accel_bias: Vec3 = Vec3(),
    val gyro_bias: Vec3 = Vec3(),
)

@Serializable
data class ImuFusedMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "base_link",
    val orientation: Quaternion,
    val linear_accel: Vec3,
    val gravity: Vec3,
    val angular_velocity: Vec3 = Vec3(),
)

@Serializable
data class MagMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "imu_link",
    val mag_ut: Vec3,
    val accuracy: Int = 0,
)

@Serializable
data class GnssFixMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "gnss_link",
    val latitude: Double,
    val longitude: Double,
    val altitude: Double,
    val horizontal_accuracy_m: Float = 0f,
    val vertical_accuracy_m: Float = 0f,
    val speed_mps: Float = 0f,
    val bearing_deg: Float = 0f,
    val satellites: Int = 0,
)

@Serializable
data class BarometerMsg(
    val timestamp: FoxgloveTime,
    val pressure_hpa: Float,
    val relative_altitude_m: Float,
)

@Serializable
data class DeviceStatusMsg(
    val timestamp: FoxgloveTime,
    val battery_pct: Int,
    val voltage_mv: Int,
    val current_ma: Int,
    val battery_temp_c: Float,
    val thermal_status: String,
    val wifi_rssi_dbm: Int,
    val free_storage_mb: Long,
)

@Serializable
data class Detection2D(
    val cx: Float,
    val cy: Float,
    val w: Float,
    val h: Float,
    val class_id: Int,
    val label: String,
    val score: Float,
    val track_id: Int = -1,
)

@Serializable
data class DetectionsMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val infer_ms: Float,
    val detections: List<Detection2D>,
)

@Serializable
data class Object3D(
    val class_id: Int,
    val label: String,
    val score: Float,
    val track_id: Int = -1,
    val position_camera: Vec3,
    val position_base: Vec3,
    val position_world: Vec3? = null,
    val depth_m: Double,
)

@Serializable
data class Objects3DMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "base_link",
    val objects: List<Object3D>,
)

@Serializable
data class Keypoint3D(
    val index: Int,
    val name: String = "",
    val x: Float,
    val y: Float,
    val z: Float = 0f,
    val visibility: Float = 1f,
)

@Serializable
data class KeypointsMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "camera_optical",
    val kind: String = "pose_17", // "pose_17" or "hand_21"
    val gesture: String = "NONE",
    val infer_ms: Float = 0f,
    val keypoints: List<Keypoint3D>,
)

@Serializable
data class ArucoMarker(
    val id: Int,
    val dictionary: String = "DICT_4X4_50",
    val marker_size_m: Double = 0.05,
    val pose_camera: Pose3D,
    val pose_base: Pose3D,
    val corners_px: List<Float> = emptyList(), // 8 floats: x0,y0..x3,y3
)

@Serializable
data class ArucoMarkersMsg(
    val timestamp: FoxgloveTime,
    val frame_id: String = "base_link",
    val markers: List<ArucoMarker>,
)

@Serializable
data class CmdVelMsg(
    val timestamp: FoxgloveTime,
    val linear_x: Double = 0.0,
    val linear_y: Double = 0.0,
    val angular_z: Double = 0.0,
    val timeout_ms: Long = 500L,
    val source: String = "local",
)

@Serializable
data class JointCommandMsg(
    val timestamp: FoxgloveTime,
    val joint_names: List<String>,
    val target_pos: List<Double>,
    val target_vel: List<Double> = emptyList(),
    val torque_limit: List<Double> = emptyList(),
)

@Serializable
data class JointStateMsg(
    val timestamp: FoxgloveTime,
    val name: List<String>,
    val position: List<Double>,
    val velocity: List<Double> = emptyList(),
    val effort: List<Double> = emptyList(),
    val temp_c: List<Float> = emptyList(),
)

@Serializable
data class RobotTelemetryMsg(
    val timestamp: FoxgloveTime,
    val battery_voltage: Float = 0f,
    val estop_active: Boolean = false,
    val limit_switches: List<Boolean> = emptyList(),
    val range_m: List<Float> = emptyList(),
)

@Serializable
data class JoyMsg(
    val timestamp: FoxgloveTime,
    val axes: List<Float>,
    val buttons: List<Int>,
)

@Serializable
enum class EpisodeStatus {
    START,
    STOP,
    DISCARD,
}

@Serializable
data class EpisodeMetaMsg(
    val timestamp: FoxgloveTime,
    val episode_id: String,
    val status: EpisodeStatus,
    val task_description: String = "",
    val operator: String = "default",
    val success_flag: Boolean? = null,
)

@Serializable
data class SerialRawMsg(
    val timestamp: FoxgloveTime,
    val direction: String, // "tx" or "rx"
    val transport: String, // "usb", "ble", "tcp", "udp"
    val hex: String,
    val text: String = "",
)
