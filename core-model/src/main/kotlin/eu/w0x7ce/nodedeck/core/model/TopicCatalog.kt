package eu.w0x7ce.nodedeck.core.model

data class TopicSpec(
    val topic: String,
    val schemaName: String,
    val encoding: String = "json",
    val schemaEncoding: String = "jsonschema",
    val schemaJson: String,
)

/**
 * Canonical topic names & Foxglove/JSON schemas shared across NodeBus, MCAP, Foxglove WS, and Zenoh.
 */
object TopicCatalog {
    const val CAMERA_RGB_COMPRESSED = "/camera/rgb/compressed"
    const val CAMERA_RGB_H264 = "/camera/rgb/h264"
    const val CAMERA_RGB_INFO = "/camera/rgb/camera_info"
    const val CAMERA_DEPTH_RAW = "/camera/depth/image_raw"
    const val ARCORE_ODOM = "/arcore/odom"
    const val ARCORE_POSE = "/arcore/pose"
    const val ARCORE_POINT_CLOUD = "/arcore/point_cloud"
    const val TF = "/tf"
    const val TF_STATIC = "/tf_static"

    const val IMU_RAW = "/imu/data_raw"
    const val IMU_FUSED = "/imu/data"
    const val IMU_MAG = "/imu/mag"
    const val GNSS_FIX = "/gnss/fix"
    const val ENV_BAROMETER = "/env/barometer"
    const val DEVICE_STATUS = "/device/status"

    const val VISION_DETECTIONS = "/vision/detections"
    const val VISION_OBJECTS_3D = "/vision/objects_3d"
    const val VISION_KEYPOINTS = "/vision/keypoints"
    const val VISION_ARUCO = "/vision/aruco"
    const val VISION_IMAGE_ANNOTATED = "/vision/image_annotated/compressed"
    const val VISION_VIDEO_ANNOTATED = "/vision/video_annotated/h264"
    const val CMD_VEL = "/cmd_vel"
    const val JOINT_COMMANDS = "/joint_commands"
    const val JOINT_STATES = "/joint_states"
    const val WHEEL_ODOM = "/wheel_odom"
    const val ROBOT_TELEMETRY = "/robot/telemetry"
    const val SERIAL_TX_RAW = "/serial/tx_raw"
    const val SERIAL_RX_RAW = "/serial/rx_raw"
    const val JOY = "/joy"
    const val EPISODE_META = "/episode/meta"

    private const val FOXGLOVE_TIME_SCHEMA = """{"type":"object","properties":{"sec":{"type":"integer"},"nsec":{"type":"integer"}}}"""
    private const val VEC3_SCHEMA = """{"type":"object","properties":{"x":{"type":"number"},"y":{"type":"number"},"z":{"type":"number"}}}"""
    private const val QUAT_SCHEMA = """{"type":"object","properties":{"x":{"type":"number"},"y":{"type":"number"},"z":{"type":"number"},"w":{"type":"number"}}}"""

    const val SCHEMA_COMPRESSED_IMAGE = """{"type":"object","title":"foxglove.CompressedImage","properties":{"timestamp":$FOXGLOVE_TIME_SCHEMA,"frame_id":{"type":"string"},"data":{"type":"string","contentEncoding":"base64"},"format":{"type":"string"}}}"""
    const val SCHEMA_COMPRESSED_VIDEO = """{"type":"object","title":"foxglove.CompressedVideo","properties":{"timestamp":$FOXGLOVE_TIME_SCHEMA,"frame_id":{"type":"string"},"data":{"type":"string","contentEncoding":"base64"},"format":{"type":"string"}}}"""
    const val SCHEMA_POSE_IN_FRAME = """{"type":"object","title":"foxglove.PoseInFrame","properties":{"timestamp":$FOXGLOVE_TIME_SCHEMA,"frame_id":{"type":"string"},"pose":{"type":"object","properties":{"position":$VEC3_SCHEMA,"orientation":$QUAT_SCHEMA}}}}"""
    const val SCHEMA_FRAME_TRANSFORMS = """{"type":"object","title":"foxglove.FrameTransforms","properties":{"transforms":{"type":"array","items":{"type":"object","properties":{"timestamp":$FOXGLOVE_TIME_SCHEMA,"parent_frame_id":{"type":"string"},"child_frame_id":{"type":"string"},"translation":$VEC3_SCHEMA,"rotation":$QUAT_SCHEMA}}}}}"""
    const val SCHEMA_GENERIC_OBJECT = """{"type":"object","additionalProperties":true}"""

    val allSpecs: Map<String, TopicSpec> = listOf(
        TopicSpec(CAMERA_RGB_COMPRESSED, "foxglove.CompressedImage", schemaJson = SCHEMA_COMPRESSED_IMAGE),
        TopicSpec(CAMERA_RGB_H264, "foxglove.CompressedVideo", schemaJson = SCHEMA_COMPRESSED_VIDEO),
        TopicSpec(CAMERA_RGB_INFO, "nodedeck.CameraInfo", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(CAMERA_DEPTH_RAW, "nodedeck.DepthImage", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(ARCORE_POSE, "foxglove.PoseInFrame", schemaJson = SCHEMA_POSE_IN_FRAME),
        TopicSpec(ARCORE_ODOM, "nodedeck.Odometry", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(ARCORE_POINT_CLOUD, "nodedeck.PointCloud", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(TF, "foxglove.FrameTransforms", schemaJson = SCHEMA_FRAME_TRANSFORMS),
        TopicSpec(TF_STATIC, "foxglove.FrameTransforms", schemaJson = SCHEMA_FRAME_TRANSFORMS),
        TopicSpec(IMU_RAW, "nodedeck.ImuRaw", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(IMU_FUSED, "nodedeck.ImuFused", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(IMU_MAG, "nodedeck.Mag", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(GNSS_FIX, "nodedeck.GnssFix", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(ENV_BAROMETER, "nodedeck.Barometer", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(DEVICE_STATUS, "nodedeck.DeviceStatus", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(VISION_DETECTIONS, "nodedeck.Detections", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(VISION_OBJECTS_3D, "nodedeck.Objects3D", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(VISION_KEYPOINTS, "nodedeck.Keypoints", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(VISION_ARUCO, "nodedeck.ArucoMarkers", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(VISION_IMAGE_ANNOTATED, "foxglove.CompressedImage", schemaJson = SCHEMA_COMPRESSED_IMAGE),
        TopicSpec(VISION_VIDEO_ANNOTATED, "foxglove.CompressedVideo", schemaJson = SCHEMA_COMPRESSED_VIDEO),
        TopicSpec(CMD_VEL, "nodedeck.CmdVel", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(JOINT_COMMANDS, "nodedeck.JointCommand", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(JOINT_STATES, "nodedeck.JointState", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(WHEEL_ODOM, "nodedeck.Odometry", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(ROBOT_TELEMETRY, "nodedeck.RobotTelemetry", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(SERIAL_TX_RAW, "nodedeck.SerialRaw", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(SERIAL_RX_RAW, "nodedeck.SerialRaw", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(JOY, "nodedeck.Joy", schemaJson = SCHEMA_GENERIC_OBJECT),
        TopicSpec(EPISODE_META, "nodedeck.EpisodeMeta", schemaJson = SCHEMA_GENERIC_OBJECT),
    ).associateBy { it.topic }

    fun specFor(topic: String): TopicSpec = allSpecs[topic]
        ?: TopicSpec(topic = topic, schemaName = "nodedeck.Custom", schemaJson = SCHEMA_GENERIC_OBJECT)
}
