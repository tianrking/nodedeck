package eu.w0x7ce.nodedeck.android.ui

import eu.w0x7ce.nodedeck.ai.ServoTargetMode
import eu.w0x7ce.nodedeck.ai.VisualServoConfig
import eu.w0x7ce.nodedeck.android.ai.ModelDownloadItemState
import eu.w0x7ce.nodedeck.android.ai.ModelKind
import eu.w0x7ce.nodedeck.android.billing.ProBillingState
import eu.w0x7ce.nodedeck.core.bus.TopicStats
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.model.ArucoMarkersMsg
import eu.w0x7ce.nodedeck.core.model.BarometerMsg
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.DeviceStatusMsg
import eu.w0x7ce.nodedeck.core.model.GnssFixMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.KeypointsMsg
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.hardware.TransportState
import eu.w0x7ce.nodedeck.hardware.TransportType
import eu.w0x7ce.nodedeck.hardware.WireProtocolMode
import eu.w0x7ce.nodedeck.lerobot.CameraSyncRole
import eu.w0x7ce.nodedeck.lerobot.SyncPeerInfo
import eu.w0x7ce.nodedeck.mavlink.MavlinkTransportMode
import eu.w0x7ce.nodedeck.mcap.RecordingStatus
import eu.w0x7ce.nodedeck.servo.ServoProtocolType
import eu.w0x7ce.nodedeck.servo.ServoStatus
import eu.w0x7ce.nodedeck.zenoh.ZenohNamespaceProfile
import eu.w0x7ce.nodedeck.zenoh.ZenohStats
import eu.w0x7ce.nodedeck.zenoh.ZenohTransportMode

enum class VisionBackendMode(val label: String) {
    AUTO_ARCORE_FALLBACK("Auto (ARCore -> CameraX)"),
    CAMERAX_ONLY("CameraX Only (Low Power)"),
    DISABLED("Vision Off"),
}

data class NodeUiState(
    val serviceRunning: Boolean = false,
    val localIp: String = "0.0.0.0",
    val estopActive: Boolean = false,
    val mountOrientation: MountOrientation = MountOrientation.PORTRAIT_UPRIGHT,
    val oledLowPowerMode: Boolean = false,
    val selectedLanguageTag: String = "system",

    // Sensors & Vision
    val imuEnabled: Boolean = true,
    val gnssEnabled: Boolean = false,
    val visionMode: VisionBackendMode = VisionBackendMode.AUTO_ARCORE_FALLBACK,
    val activeVisionBackend: String = "Idle",
    val h264StreamEnabled: Boolean = true,
    val publishRawStream: Boolean = true,
    val publishAnnotatedStream: Boolean = true,
    val rawJpegFramesSent: Long = 0L,
    val h264FramesSent: Long = 0L,
    val annotatedJpegFramesSent: Long = 0L,
    val annotatedH264FramesSent: Long = 0L,
    val latestImu: ImuRawMsg? = null,
    val latestOdom: OdometryMsg? = null,
    val latestGnss: GnssFixMsg? = null,
    val latestBaro: BarometerMsg? = null,
    val latestDeviceStatus: DeviceStatusMsg? = null,
    val topicStats: List<TopicStats> = emptyList(),

    // Edge AI (ONNX YOLO / 3D Depth / MediaPipe / ArUco / Visual Servo) + On-Demand Model Downloader
    val modelCatalogStates: Map<String, ModelDownloadItemState> = emptyMap(),
    val customModelDownloadStatus: String = "",
    val customModelDownloadProgress: Float = 0f,
    val onnxEnabled: Boolean = false,
    val onnxUseNnapi: Boolean = false,
    val onnxModelStatus: String = "No .onnx model loaded",
    val onnxLoadedModelName: String? = null,
    val latestDetections: DetectionsMsg? = null,
    val latestObjects3D: Objects3DMsg? = null,
    val mediapipePoseEnabled: Boolean = false,
    val mediapipeHandEnabled: Boolean = false,
    val mediapipeStatus: String = "No .task model loaded",
    val latestKeypoints: KeypointsMsg? = null,
    val arucoEnabled: Boolean = true,
    val arucoMarkerSizeM: Double = 0.05,
    val latestAruco: ArucoMarkersMsg? = null,
    val visualServoConfig: VisualServoConfig = VisualServoConfig(),
    val lastServoCmdText: String = "Servo idle",

    // Protocols
    val foxgloveEnabled: Boolean = true,
    val foxglovePort: Int = 8765,
    val foxgloveClients: Int = 0,
    val httpDownloadPort: Int = 8766,

    val mavlinkEnabled: Boolean = false,
    val mavlinkMode: MavlinkTransportMode = MavlinkTransportMode.UDP,
    val mavlinkTargetHost: String = "192.168.1.100",
    val mavlinkTargetPort: Int = 14550,
    val mavlinkLocalPort: Int = 14540,

    val zenohEnabled: Boolean = false,
    val zenohMode: ZenohTransportMode = ZenohTransportMode.REST_BRIDGE,
    val zenohHost: String = "192.168.1.100",
    val zenohPort: Int = 8000,
    val zenohRobotId: String = "nodedeck01",
    val zenohProfile: ZenohNamespaceProfile = ZenohNamespaceProfile.NODEDECK_STANDARD,
    val zenohStats: ZenohStats = ZenohStats(),

    // Recording & LeRobot v2.1 Export
    val recordingStatus: RecordingStatus = RecordingStatus(),
    val recordedFiles: List<String> = emptyList(),
    val episodeTaskDescription: String = "teleop demonstration",
    val leRobotFrameCount: Int = 0,
    val lastLeRobotExportPath: String? = null,
    val leRobotExportStatus: String = "",

    // Multi-Phone Sync Coordinator
    val multiSyncEnabled: Boolean = false,
    val multiSyncRole: CameraSyncRole = CameraSyncRole.CAM_MAIN,
    val multiSyncNodeId: String = "nodedeck-main",
    val multiSyncPeers: List<SyncPeerInfo> = emptyList(),

    // Hardware Link
    val hardwareTransportType: TransportType = TransportType.WIFI_UDP,
    val hardwareState: TransportState = TransportState.DISCONNECTED,
    val hardwareLabel: String = "Disconnected",
    val wireProtocolMode: WireProtocolMode = WireProtocolMode.JSON_LINES,
    val hardwareRemoteHost: String = "192.168.1.50",
    val hardwareRemotePort: Int = 9000,
    val usbBaudRate: Int = 115200,
    val bleDeviceAddress: String = "",
    val watchdogTimeoutMs: Long = 500L,
    val maxLinearMps: Double = 1.0,
    val maxAngularRadPs: Double = 2.0,
    val serialLogs: List<String> = emptyList(),

    // Bus Servos (Feetech STS3215 / Dynamixel P2)
    val servoProtocol: ServoProtocolType = ServoProtocolType.FEETECH_STS3215,
    val servoPolling: Boolean = false,
    val servos: List<ServoStatus> = emptyList(),
    val servoStatusMessage: String = "Attach USB/Wi-Fi link to scan servos",

    // Google Play Billing Pro
    val billing: ProBillingState = ProBillingState(),
)

interface NodeUiActions {
    fun startNodeService()
    fun stopNodeService()
    fun toggleEstop()
    fun triggerEstop()
    fun clearEstop()
    fun setMountOrientation(mount: MountOrientation)
    fun setLanguageTag(tag: String)
    fun toggleOledLowPower(enabled: Boolean)
    fun setImuEnabled(enabled: Boolean)
    fun setGnssEnabled(enabled: Boolean)
    fun setVisionMode(mode: VisionBackendMode)
    fun setH264StreamEnabled(enabled: Boolean)
    fun setDualStreamPublishing(publishRaw: Boolean, publishAnnotated: Boolean)

    // Edge AI, Model Downloader & Visual Servo
    fun downloadCatalogModel(itemId: String)
    fun cancelCatalogModelDownload(itemId: String)
    fun deleteCatalogModel(itemId: String)
    fun downloadCustomModelUrl(url: String, kind: ModelKind)
    fun setOnnxEnabled(enabled: Boolean, useNnapi: Boolean = false)
    fun importOnnxModel(uriString: String)
    fun setMediaPipeEnabled(poseEnabled: Boolean, handEnabled: Boolean)
    fun importMediaPipePoseModel(uriString: String)
    fun importMediaPipeHandModel(uriString: String)
    fun setArucoEnabled(enabled: Boolean, markerSizeM: Double = 0.05)
    fun runSyntheticArucoSelfTest(markerId: Int = 7)
    fun updateVisualServoConfig(config: VisualServoConfig)

    // Protocols
    fun setFoxgloveEnabled(enabled: Boolean)
    fun configureMavlink(enabled: Boolean, mode: MavlinkTransportMode, host: String, targetPort: Int, localPort: Int)
    fun configureZenoh(enabled: Boolean, mode: ZenohTransportMode, host: String, port: Int, robotId: String, profile: ZenohNamespaceProfile)

    // Recording & LeRobot v2.1
    fun startRecording(taskDescription: String)
    fun stopRecording(success: Boolean = true)
    fun discardRecording()
    fun exportLastEpisodeToLeRobot()
    fun refreshRecordedFiles()

    // Multi-Node Sync
    fun setMultiSyncEnabled(enabled: Boolean, role: CameraSyncRole)
    fun pingSyncPeer(host: String, port: Int = 8767)
    fun triggerSyncedEpisodeStart(taskDescription: String)
    fun triggerSyncedEpisodeStop(success: Boolean = true)

    // Hardware & Teleop
    fun connectHardware(
        type: TransportType,
        wireMode: WireProtocolMode,
        remoteHost: String,
        remotePort: Int,
        usbBaudRate: Int,
        bleAddress: String,
    )
    fun disconnectHardware()
    fun updateSafetyLimits(maxLinearMps: Double, maxAngularRadPs: Double, watchdogTimeoutMs: Long)
    fun sendTeleopCmdVel(linearX: Double, linearY: Double, angularZ: Double, source: String = "joystick")
    fun sendGamepadJoy(axes: List<Float>, buttons: List<Int>)

    // Bus Servos (Feetech STS3215 / Dynamixel P2)
    fun setServoProtocol(protocol: ServoProtocolType)
    fun scanServos()
    fun setServoPolling(enabled: Boolean)
    fun setServoTorqueAll(enabled: Boolean)
    fun setServoPosition(id: Int, rad: Double)

    // Google Play Billing Pro
    fun refreshBilling()
    fun restorePurchases()
    fun setDeveloperPreviewPro(enabled: Boolean)
}
