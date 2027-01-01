package eu.w0x7ce.nodedeck.android.ui

import eu.w0x7ce.nodedeck.core.bus.TopicStats
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.model.DeviceStatusMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.hardware.TransportState
import eu.w0x7ce.nodedeck.hardware.TransportType
import eu.w0x7ce.nodedeck.hardware.WireProtocolMode
import eu.w0x7ce.nodedeck.mavlink.MavlinkTransportMode
import eu.w0x7ce.nodedeck.mcap.RecordingStatus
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

    // Sensors & Vision
    val imuEnabled: Boolean = true,
    val gnssEnabled: Boolean = false,
    val visionMode: VisionBackendMode = VisionBackendMode.AUTO_ARCORE_FALLBACK,
    val activeVisionBackend: String = "Idle",
    val latestImu: ImuRawMsg? = null,
    val latestOdom: OdometryMsg? = null,
    val latestDeviceStatus: DeviceStatusMsg? = null,
    val topicStats: List<TopicStats> = emptyList(),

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

    // Recording
    val recordingStatus: RecordingStatus = RecordingStatus(),
    val recordedFiles: List<String> = emptyList(),
    val episodeTaskDescription: String = "teleop demonstration",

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
)

interface NodeUiActions {
    fun startNodeService()
    fun stopNodeService()
    fun toggleEstop()
    fun triggerEstop()
    fun clearEstop()
    fun setMountOrientation(mount: MountOrientation)
    fun toggleOledLowPower(enabled: Boolean)
    fun setImuEnabled(enabled: Boolean)
    fun setGnssEnabled(enabled: Boolean)
    fun setVisionMode(mode: VisionBackendMode)

    // Protocols
    fun setFoxgloveEnabled(enabled: Boolean)
    fun configureMavlink(enabled: Boolean, mode: MavlinkTransportMode, host: String, targetPort: Int, localPort: Int)
    fun configureZenoh(enabled: Boolean, mode: ZenohTransportMode, host: String, port: Int, robotId: String, profile: ZenohNamespaceProfile)

    // Recording
    fun startRecording(taskDescription: String)
    fun stopRecording(success: Boolean = true)
    fun discardRecording()
    fun refreshRecordedFiles()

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
}
