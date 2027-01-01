package eu.w0x7ce.nodedeck.android.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import eu.w0x7ce.nodedeck.ai.Depth3DProjector
import eu.w0x7ce.nodedeck.ai.FiducialMarkerDetector
import eu.w0x7ce.nodedeck.ai.VisualServoConfig
import eu.w0x7ce.nodedeck.ai.VisualServoController
import eu.w0x7ce.nodedeck.android.ai.MediaPipeVisionEngine
import eu.w0x7ce.nodedeck.android.ai.ModelDownloadManager
import eu.w0x7ce.nodedeck.android.ai.ModelKind
import eu.w0x7ce.nodedeck.android.ai.OnnxYoloEngine
import eu.w0x7ce.nodedeck.android.billing.BillingProManager
import eu.w0x7ce.nodedeck.android.hardware.AndroidBleNusTransport
import eu.w0x7ce.nodedeck.android.hardware.AndroidUsbSerialTransport
import eu.w0x7ce.nodedeck.android.i18n.NodeDeckLocaleRegistry
import eu.w0x7ce.nodedeck.android.sensor.SensorHub
import eu.w0x7ce.nodedeck.android.ui.NodeUiActions
import eu.w0x7ce.nodedeck.android.ui.NodeUiState
import eu.w0x7ce.nodedeck.android.ui.VisionBackendMode
import eu.w0x7ce.nodedeck.android.vision.AnnotatedFrameRenderer
import eu.w0x7ce.nodedeck.android.vision.H264HardwareEncoder
import eu.w0x7ce.nodedeck.android.vision.VisionCaptureEngine
import eu.w0x7ce.nodedeck.android.vision.VisionFramePacket
import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.ArucoMarkersMsg
import eu.w0x7ce.nodedeck.core.model.BarometerMsg
import eu.w0x7ce.nodedeck.core.model.CameraInfoMsg
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.CompressedImageMsg
import eu.w0x7ce.nodedeck.core.model.CompressedVideoMsg
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.DeviceStatusMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeMetaMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeStatus
import eu.w0x7ce.nodedeck.core.model.GnssFixMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.JointStateMsg
import eu.w0x7ce.nodedeck.core.model.JoyMsg
import eu.w0x7ce.nodedeck.core.model.KeypointsMsg
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.SerialRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import eu.w0x7ce.nodedeck.foxglove.FoxgloveProtocolAdapter
import eu.w0x7ce.nodedeck.foxglove.LanFileHttpServer
import eu.w0x7ce.nodedeck.hardware.HardwareLinkManager
import eu.w0x7ce.nodedeck.hardware.LoopbackTransport
import eu.w0x7ce.nodedeck.hardware.SafetyLimits
import eu.w0x7ce.nodedeck.hardware.TransportType
import eu.w0x7ce.nodedeck.hardware.WifiTcpTransport
import eu.w0x7ce.nodedeck.hardware.WifiUdpTransport
import eu.w0x7ce.nodedeck.hardware.WireProtocolMode
import eu.w0x7ce.nodedeck.lerobot.CameraSyncRole
import eu.w0x7ce.nodedeck.lerobot.LeRobotDatasetExporter
import eu.w0x7ce.nodedeck.lerobot.LeRobotFrameRow
import eu.w0x7ce.nodedeck.lerobot.MultiNodeSyncCoordinator
import eu.w0x7ce.nodedeck.lerobot.SyncCommandType
import eu.w0x7ce.nodedeck.mavlink.MavlinkAdapter
import eu.w0x7ce.nodedeck.mavlink.MavlinkConfig
import eu.w0x7ce.nodedeck.mavlink.MavlinkTransportMode
import eu.w0x7ce.nodedeck.mcap.McapRecorderAdapter
import eu.w0x7ce.nodedeck.servo.ServoBusManager
import eu.w0x7ce.nodedeck.servo.ServoProtocolType
import eu.w0x7ce.nodedeck.zenoh.ZenohConfig
import eu.w0x7ce.nodedeck.zenoh.ZenohNamespaceProfile
import eu.w0x7ce.nodedeck.zenoh.ZenohProtocolAdapter
import eu.w0x7ce.nodedeck.zenoh.ZenohStats
import eu.w0x7ce.nodedeck.zenoh.ZenohTransportMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Application-scoped runtime orchestrator owning the [TimeSyncClock], [NodeBus], [SensorHub],
 * [VisionCaptureEngine], protocol bridges (Foxglove WS, LAN HTTP, MAVLink v2, Zenoh, MCAP),
 * and [HardwareLinkManager].
 */
class NodeRuntimeController private constructor(
    context: Context,
) : NodeUiActions {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runtimeLock = Any()

    val recordingsDir: File = (
        appContext.getExternalFilesDir("recordings")
            ?: File(appContext.filesDir, "recordings")
        ).apply { if (!exists()) mkdirs() }

    val modelsDir: File = File(appContext.filesDir, "models").apply { if (!exists()) mkdirs() }

    val clock: TimeSyncClock = TimeSyncClock(
        boottimeNsProvider = { SystemClock.elapsedRealtimeNanos() },
        monotonicNsProvider = { System.nanoTime() },
        wallClockMsProvider = { System.currentTimeMillis() },
    )

    val nodeBus: NodeBus = NodeBus(clock = clock)
    val sensorHub: SensorHub = SensorHub(appContext, nodeBus, recordingsDir)

    // V1.5 Edge AI Engines + On-Demand Model Downloader
    val onnxYoloEngine: OnnxYoloEngine = OnnxYoloEngine()
    val mediaPipeEngine: MediaPipeVisionEngine = MediaPipeVisionEngine(appContext)
    val modelDownloader: ModelDownloadManager = ModelDownloadManager(appContext, modelsDir)
    val visualServoController: VisualServoController = VisualServoController()

    // V2.0 Bus Servo Manager, Multi-Phone Sync, and Play Billing Pro
    val servoBusManager: ServoBusManager = ServoBusManager(nodeBus = nodeBus, scope = scope)
    val multiNodeSync: MultiNodeSyncCoordinator = MultiNodeSyncCoordinator(
        boottimeNsProvider = { SystemClock.elapsedRealtimeNanos() },
        scope = scope,
    )
    val billingManager: BillingProManager = BillingProManager(appContext)

    private val rawJpegFrameCounter = AtomicLong(0L)
    private val h264FrameCounter = AtomicLong(0L)
    private val annotatedJpegFrameCounter = AtomicLong(0L)
    private val annotatedH264FrameCounter = AtomicLong(0L)
    private var annotatedH264Encoder: H264HardwareEncoder? = null

    val visionEngine: VisionCaptureEngine = VisionCaptureEngine(
        context = appContext,
        nodeBus = nodeBus,
        onVisionFrame = { pkt -> processVisionFrameForAi(pkt) },
        onH264FrameCount = { count -> h264FrameCounter.set(count) },
        onRawJpegFrame = { jpeg ->
            rawJpegFrameCounter.incrementAndGet()
            lanHttpServer.updateRawJpegFrame(jpeg)
        },
    )

    val foxgloveAdapter: FoxgloveProtocolAdapter = FoxgloveProtocolAdapter(
        nodeBus = nodeBus,
        configuredPort = DEFAULT_FOXGLOVE_PORT,
    )

    val lanHttpServer: LanFileHttpServer = LanFileHttpServer(
        rootDir = recordingsDir,
        configuredPort = DEFAULT_HTTP_PORT,
    )

    val mcapRecorder: McapRecorderAdapter = McapRecorderAdapter(
        outputDir = recordingsDir,
        clock = clock,
        timestampSource = visionEngine.timestampSource.name,
    )

    val hardwareLinkManager: HardwareLinkManager = HardwareLinkManager(
        bus = nodeBus,
    )

    @Volatile
    private var mavlinkAdapter: MavlinkAdapter? = null

    @Volatile
    private var zenohAdapter: ZenohProtocolAdapter? = null

    @Volatile
    private var attachedLifecycleOwner: LifecycleOwner? = null

    // Per-adapter non-blocking fan-out channels so a slow network bridge never stalls MCAP or Foxglove
    private val foxgloveChannel = Channel<NodeEnvelope>(
        capacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mcapChannel = Channel<NodeEnvelope>(
        capacity = 2048,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mavlinkChannel = Channel<NodeEnvelope>(
        capacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val zenohChannel = Channel<NodeEnvelope>(
        capacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    // Latest high-rate messages sampled into UI at 4 Hz
    @Volatile private var latestImu: ImuRawMsg? = null
    @Volatile private var latestOdom: OdometryMsg? = null
    @Volatile private var latestGnss: GnssFixMsg? = null
    @Volatile private var latestBaro: BarometerMsg? = null
    @Volatile private var latestDeviceStatus: DeviceStatusMsg? = null
    @Volatile private var latestDetections: DetectionsMsg? = null
    @Volatile private var latestObjects3D: Objects3DMsg? = null
    @Volatile private var latestKeypoints: KeypointsMsg? = null
    @Volatile private var latestAruco: ArucoMarkersMsg? = null
    @Volatile private var latestJointStates: JointStateMsg? = null
    @Volatile private var latestCmdVel: CmdVelMsg? = null
    @Volatile private var lastServoCmdText: String = "Servo idle"

    // LeRobot v2.1 aligned episode buffer
    private val leRobotLock = Any()
    private val leRobotRows = ArrayList<LeRobotFrameRow>()
    private var lastEpisodeId: String = "ep_latest"
    private var lastEpisodeTask: String = "teleop demonstration"
    private var lastRecordedMp4File: File? = null
    private var activeRecordingMp4File: File? = null
    private var episodeStartNs: Long = 0L

    private val serialLogLock = Any()
    private val serialLogBuffer = ArrayDeque<String>(MAX_SERIAL_LOG_LINES)

    private val _uiState = MutableStateFlow(
        NodeUiState(
            localIp = detectLocalIpv4(),
            foxglovePort = DEFAULT_FOXGLOVE_PORT,
            httpDownloadPort = DEFAULT_HTTP_PORT,
            recordedFiles = listRecordedFiles(),
            selectedLanguageTag = NodeDeckLocaleRegistry.loadSelectedTag(appContext),
        ),
    )
    val uiState: StateFlow<NodeUiState> = _uiState.asStateFlow()

    init {
        hardwareLinkManager.safetyController.updateLimits(
            SafetyLimits(
                maxLinearMps = _uiState.value.maxLinearMps,
                maxAngularRadPs = _uiState.value.maxAngularRadPs,
                defaultWatchdogTimeoutMs = _uiState.value.watchdogTimeoutMs,
            ),
        )
        _uiState.update {
            it.copy(
                multiSyncNodeId = multiNodeSync.nodeId,
                billing = billingManager.state.value,
            )
        }
        billingManager.startConnection()
        startSyncCommandListener()
        startBusFanOutLoops()
        startUiSnapshotLoop()
    }

    // -------------------------------------------------------------------------
    // Lifecycle hooks invoked by NodeForegroundService
    // -------------------------------------------------------------------------

    internal fun onServiceAttached(lifecycleOwner: LifecycleOwner) {
        val stateSnapshot = _uiState.value
        synchronized(runtimeLock) {
            attachedLifecycleOwner = lifecycleOwner

            sensorHub.start(
                mount = stateSnapshot.mountOrientation,
                enableImu = stateSnapshot.imuEnabled,
                enableGnss = stateSnapshot.gnssEnabled,
            )

            visionEngine.start(
                lifecycleOwner = lifecycleOwner,
                mode = stateSnapshot.visionMode,
                mount = stateSnapshot.mountOrientation,
            )

            hardwareLinkManager.start()
            mcapRecorder.start()

            if (stateSnapshot.foxgloveEnabled) {
                runCatching { foxgloveAdapter.start() }
            }
            runCatching { lanHttpServer.start() }

            if (stateSnapshot.mavlinkEnabled) {
                rebuildAndStartMavlinkLocked(stateSnapshot)
            }
            if (stateSnapshot.zenohEnabled) {
                rebuildAndStartZenohLocked(stateSnapshot)
            }
        }

        _uiState.update {
            it.copy(
                serviceRunning = true,
                localIp = detectLocalIpv4(),
                foxglovePort = foxgloveAdapter.port,
                httpDownloadPort = lanHttpServer.port,
                activeVisionBackend = visionEngine.activeBackend.value,
                recordedFiles = listRecordedFiles(),
            )
        }
    }

    internal fun onServiceDetached() {
        synchronized(runtimeLock) {
            attachedLifecycleOwner = null

            if (mcapRecorder.status.value.isRecording) {
                runCatching { mcapRecorder.stopRecording(successFlag = null, writeSidecar = true) }
            }
            runCatching { mcapRecorder.stop() }
            runCatching { visionEngine.stop() }
            runCatching { sensorHub.stop() }
            runCatching { foxgloveAdapter.stop() }
            runCatching { lanHttpServer.stop() }
            stopMavlinkLocked()
            stopZenohLocked()
        }

        scope.launch(Dispatchers.IO) {
            runCatching { hardwareLinkManager.stop() }
        }

        _uiState.update {
            it.copy(
                serviceRunning = false,
                activeVisionBackend = "Idle",
                foxgloveClients = 0,
                zenohStats = ZenohStats(),
                recordingStatus = mcapRecorder.status.value,
                recordedFiles = listRecordedFiles(),
            )
        }
    }

    // -------------------------------------------------------------------------
    // NodeUiActions Implementation
    // -------------------------------------------------------------------------

    override fun startNodeService() {
        val intent = NodeForegroundService.startIntent(appContext)
        ContextCompat.startForegroundService(appContext, intent)
    }

    override fun stopNodeService() {
        val intent = NodeForegroundService.stopIntent(appContext)
        runCatching { appContext.startService(intent) }
            .onFailure {
                appContext.stopService(Intent(appContext, NodeForegroundService::class.java))
                onServiceDetached()
            }
    }

    override fun toggleEstop() {
        if (nodeBus.estopActive.value) clearEstop() else triggerEstop()
    }

    override fun triggerEstop() {
        nodeBus.setEstop(true)
        _uiState.update { it.copy(estopActive = true) }
        requestServiceRefresh()
    }

    override fun clearEstop() {
        nodeBus.setEstop(false)
        _uiState.update { it.copy(estopActive = false) }
        requestServiceRefresh()
    }

    override fun setMountOrientation(mount: MountOrientation) {
        _uiState.update { it.copy(mountOrientation = mount) }
        sensorHub.setMountOrientation(mount)
        visionEngine.setMountOrientation(mount)
    }

    override fun setLanguageTag(tag: String) {
        NodeDeckLocaleRegistry.saveSelectedTag(appContext, tag)
        _uiState.update { it.copy(selectedLanguageTag = tag) }
    }

    override fun toggleOledLowPower(enabled: Boolean) {
        _uiState.update { it.copy(oledLowPowerMode = enabled) }
    }

    override fun setImuEnabled(enabled: Boolean) {
        _uiState.update { it.copy(imuEnabled = enabled) }
        sensorHub.setImuEnabled(enabled)
    }

    override fun setGnssEnabled(enabled: Boolean) {
        _uiState.update { it.copy(gnssEnabled = enabled) }
        sensorHub.setGnssEnabled(enabled)
        requestServiceRefresh()
    }

    override fun setVisionMode(mode: VisionBackendMode) {
        _uiState.update { it.copy(visionMode = mode) }
        if (attachedLifecycleOwner != null) {
            visionEngine.setMode(mode)
            requestServiceRefresh()
        }
    }

    override fun setFoxgloveEnabled(enabled: Boolean) {
        _uiState.update { it.copy(foxgloveEnabled = enabled) }
        if (attachedLifecycleOwner != null) {
            if (enabled) {
                runCatching { foxgloveAdapter.start() }
            } else {
                runCatching { foxgloveAdapter.stop() }
            }
        }
    }

    override fun configureMavlink(
        enabled: Boolean,
        mode: MavlinkTransportMode,
        host: String,
        targetPort: Int,
        localPort: Int,
    ) {
        val cleanHost = host.trim().ifBlank { "127.0.0.1" }
        val cleanTargetPort = targetPort.coerceIn(1, 65_535)
        val cleanLocalPort = localPort.coerceIn(0, 65_535)

        _uiState.update {
            it.copy(
                mavlinkEnabled = enabled,
                mavlinkMode = mode,
                mavlinkTargetHost = cleanHost,
                mavlinkTargetPort = cleanTargetPort,
                mavlinkLocalPort = cleanLocalPort,
            )
        }

        synchronized(runtimeLock) {
            stopMavlinkLocked()
            if (enabled && attachedLifecycleOwner != null) {
                rebuildAndStartMavlinkLocked(_uiState.value)
            }
        }
    }

    override fun configureZenoh(
        enabled: Boolean,
        mode: ZenohTransportMode,
        host: String,
        port: Int,
        robotId: String,
        profile: ZenohNamespaceProfile,
    ) {
        val cleanHost = host.trim().ifBlank { "127.0.0.1" }
        val cleanPort = port.coerceIn(1, 65_535)
        val cleanRobotId = robotId.trim().ifBlank { "nodedeck01" }

        _uiState.update {
            it.copy(
                zenohEnabled = enabled,
                zenohMode = mode,
                zenohHost = cleanHost,
                zenohPort = cleanPort,
                zenohRobotId = cleanRobotId,
                zenohProfile = profile,
            )
        }

        synchronized(runtimeLock) {
            stopZenohLocked()
            if (enabled && attachedLifecycleOwner != null) {
                rebuildAndStartZenohLocked(_uiState.value)
            }
        }
    }

    override fun startRecording(taskDescription: String) {
        val cleanTask = taskDescription.trim()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val episodeId = "ep_$stamp"
        val nowNs = clock.nowBoottimeNs()
        val currentState = _uiState.value

        _uiState.update { it.copy(episodeTaskDescription = cleanTask) }

        runCatching {
            val mp4File = File(recordingsDir, "${episodeId}.mp4")
            activeRecordingMp4File = mp4File
            synchronized(leRobotLock) {
                leRobotRows.clear()
                lastEpisodeId = episodeId
                lastEpisodeTask = cleanTask
                episodeStartNs = nowNs
            }
            visionEngine.startMp4Recording(mp4File)
            mcapRecorder.startRecording(
                fileName = "$episodeId.mcap",
                metadata = mapOf(
                    "mount_orientation" to currentState.mountOrientation.name,
                    "vision_backend" to visionEngine.activeBackend.value,
                    "timestamp_source" to visionEngine.timestampSource.name,
                    "camera_role" to currentState.multiSyncRole.key,
                ),
                episodeId = episodeId,
                taskDescription = cleanTask,
            )
        }

        nodeBus.publishJson(
            topic = TopicCatalog.EPISODE_META,
            serializer = EpisodeMetaMsg.serializer(),
            message = EpisodeMetaMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                episode_id = episodeId,
                status = EpisodeStatus.START,
                task_description = cleanTask,
            ),
            publishTimeNs = nowNs,
        )

        _uiState.update {
            it.copy(
                recordingStatus = mcapRecorder.status.value,
                recordedFiles = listRecordedFiles(),
            )
        }
        requestServiceRefresh()
    }

    override fun stopRecording(success: Boolean) {
        val activeEpisode = mcapRecorder.status.value.activeEpisodeId ?: "episode"
        val nowNs = clock.nowBoottimeNs()
        val task = _uiState.value.episodeTaskDescription

        nodeBus.publishJson(
            topic = TopicCatalog.EPISODE_META,
            serializer = EpisodeMetaMsg.serializer(),
            message = EpisodeMetaMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                episode_id = activeEpisode,
                status = EpisodeStatus.STOP,
                task_description = task,
                success_flag = success,
            ),
            publishTimeNs = nowNs,
        )

        runCatching {
            lastRecordedMp4File = visionEngine.stopMp4Recording() ?: activeRecordingMp4File?.takeIf { it.exists() && it.length() > 0L }
            activeRecordingMp4File = null
            mcapRecorder.stopRecording(successFlag = success, writeSidecar = true)
        }
        refreshRecordedFiles()
        _uiState.update { it.copy(recordingStatus = mcapRecorder.status.value) }
        requestServiceRefresh()
    }

    override fun exportLastEpisodeToLeRobot() {
        scope.launch(Dispatchers.IO) {
            val rowsCopy = synchronized(leRobotLock) { leRobotRows.toList() }
            if (rowsCopy.isEmpty()) {
                _uiState.update { it.copy(leRobotExportStatus = "请先录制至少 1 秒 Episode 再导出 LeRobot 包") }
                return@launch
            }
            val state = _uiState.value
            val offsetNs = state.multiSyncPeers.firstOrNull()?.clockOffsetNs ?: 0L
            runCatching {
                val bundle = LeRobotDatasetExporter.exportEpisode(
                    exportRoot = recordingsDir,
                    episodeId = lastEpisodeId,
                    taskDescription = lastEpisodeTask,
                    rows = rowsCopy,
                    cameraRole = state.multiSyncRole,
                    fps = 15,
                    videoMp4Source = lastRecordedMp4File,
                    peerClockOffsetNs = offsetNs,
                )
                refreshRecordedFiles()
                _uiState.update {
                    it.copy(
                        lastLeRobotExportPath = bundle.zipFile.name,
                        leRobotExportStatus = "已导出 ${bundle.zipFile.name} (${bundle.frameCount} 帧)，浏览器打开 :8766 可一键下载",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(leRobotExportStatus = "导出失败: ${err.message}") }
            }
        }
    }

    override fun discardRecording() {
        val activeEpisode = mcapRecorder.status.value.activeEpisodeId ?: "episode"
        val nowNs = clock.nowBoottimeNs()
        val task = _uiState.value.episodeTaskDescription

        nodeBus.publishJson(
            topic = TopicCatalog.EPISODE_META,
            serializer = EpisodeMetaMsg.serializer(),
            message = EpisodeMetaMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                episode_id = activeEpisode,
                status = EpisodeStatus.DISCARD,
                task_description = task,
                success_flag = false,
            ),
            publishTimeNs = nowNs,
        )

        runCatching { mcapRecorder.discardRecording() }
        refreshRecordedFiles()
        _uiState.update { it.copy(recordingStatus = mcapRecorder.status.value) }
        requestServiceRefresh()
    }

    override fun refreshRecordedFiles() {
        _uiState.update { it.copy(recordedFiles = listRecordedFiles()) }
    }

    override fun connectHardware(
        type: TransportType,
        wireMode: WireProtocolMode,
        remoteHost: String,
        remotePort: Int,
        usbBaudRate: Int,
        bleAddress: String,
    ) {
        val cleanHost = remoteHost.trim().ifBlank { "127.0.0.1" }
        val cleanPort = remotePort.coerceIn(1, 65_535)
        val cleanBaud = usbBaudRate.coerceAtLeast(1200)
        val cleanBle = bleAddress.trim()

        _uiState.update {
            it.copy(
                hardwareTransportType = type,
                wireProtocolMode = wireMode,
                hardwareRemoteHost = cleanHost,
                hardwareRemotePort = cleanPort,
                usbBaudRate = cleanBaud,
                bleDeviceAddress = cleanBle,
            )
        }

        hardwareLinkManager.setProtocolMode(wireMode)
        hardwareLinkManager.start()

        val transport = when (type) {
            TransportType.USB_SERIAL -> AndroidUsbSerialTransport(
                context = appContext,
                baudRate = cleanBaud,
            )

            TransportType.BLE_NUS -> AndroidBleNusTransport(
                context = appContext,
                deviceAddress = cleanBle,
            )

            TransportType.WIFI_TCP -> WifiTcpTransport(
                host = cleanHost,
                port = cleanPort,
            )

            TransportType.WIFI_UDP -> WifiUdpTransport(
                remoteHost = cleanHost,
                remotePort = cleanPort,
            )

            TransportType.LOOPBACK -> LoopbackTransport()
        }

        scope.launch(Dispatchers.IO) {
            runCatching {
                hardwareLinkManager.attachTransport(transport, autoConnect = true)
                servoBusManager.attachTransport(transport)
            }
            requestServiceRefresh()
        }
    }

    override fun disconnectHardware() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                servoBusManager.detachTransport()
                hardwareLinkManager.detachTransport(disconnect = true)
            }
            requestServiceRefresh()
        }
    }

    // -------------------------------------------------------------------------
    // V1.5 Edge AI, Visual Servo, H.264, Bus Servos, Multi-Sync & Billing Actions
    // -------------------------------------------------------------------------

    override fun setH264StreamEnabled(enabled: Boolean) {
        visionEngine.h264Enabled = enabled
        if (!enabled) {
            annotatedH264Encoder?.stop()
            annotatedH264Encoder = null
        }
        _uiState.update { it.copy(h264StreamEnabled = enabled) }
    }

    override fun setDualStreamPublishing(publishRaw: Boolean, publishAnnotated: Boolean) {
        visionEngine.publishRawEnabled = publishRaw
        if (!publishAnnotated) {
            annotatedH264Encoder?.stop()
            annotatedH264Encoder = null
        }
        _uiState.update {
            it.copy(
                publishRawStream = publishRaw,
                publishAnnotatedStream = publishAnnotated,
            )
        }
    }

    override fun downloadCatalogModel(itemId: String) {
        val item = ModelDownloadManager.BUILT_IN_CATALOG.firstOrNull { it.id == itemId } ?: return
        modelDownloader.downloadCatalogItem(item) { file, kind ->
            autoLoadDownloadedModel(file, kind)
        }
    }

    override fun cancelCatalogModelDownload(itemId: String) {
        modelDownloader.cancelDownload(itemId)
    }

    override fun deleteCatalogModel(itemId: String) {
        val item = ModelDownloadManager.BUILT_IN_CATALOG.firstOrNull { it.id == itemId } ?: return
        modelDownloader.deleteCatalogItem(item)
    }

    override fun downloadCustomModelUrl(url: String, kind: ModelKind) {
        modelDownloader.downloadCustomUrl(url, kind) { file, resolvedKind ->
            autoLoadDownloadedModel(file, resolvedKind)
        }
    }

    private fun autoLoadDownloadedModel(file: File, kind: ModelKind) {
        when (kind) {
            ModelKind.ONNX_YOLO -> {
                val ok = onnxYoloEngine.loadModel(file, useNnapi = _uiState.value.onnxUseNnapi)
                _uiState.update {
                    it.copy(
                        onnxEnabled = ok,
                        onnxLoadedModelName = onnxYoloEngine.loadedModelName.value,
                        onnxModelStatus = onnxYoloEngine.statusText.value,
                    )
                }
            }
            ModelKind.MEDIAPIPE_POSE -> {
                val ok = mediaPipeEngine.loadPoseModel(file)
                _uiState.update {
                    it.copy(
                        mediapipePoseEnabled = ok,
                        mediapipeStatus = mediaPipeEngine.statusText.value,
                    )
                }
            }
            ModelKind.MEDIAPIPE_HAND -> {
                val ok = mediaPipeEngine.loadHandModel(file)
                _uiState.update {
                    it.copy(
                        mediapipeHandEnabled = ok,
                        mediapipeStatus = mediaPipeEngine.statusText.value,
                    )
                }
            }
        }
    }

    override fun setOnnxEnabled(enabled: Boolean, useNnapi: Boolean) {
        _uiState.update { it.copy(onnxEnabled = enabled, onnxUseNnapi = useNnapi) }
    }

    override fun importOnnxModel(uriString: String) {
        scope.launch(Dispatchers.IO) {
            val dest = copyUriToModelsDir(uriString, "yolo_custom.onnx")
            if (dest != null) {
                val ok = onnxYoloEngine.loadModel(dest, useNnapi = _uiState.value.onnxUseNnapi)
                _uiState.update {
                    it.copy(
                        onnxEnabled = ok,
                        onnxLoadedModelName = onnxYoloEngine.loadedModelName.value,
                        onnxModelStatus = onnxYoloEngine.statusText.value,
                    )
                }
            } else {
                _uiState.update { it.copy(onnxModelStatus = "导入 .onnx 模型失败") }
            }
        }
    }

    override fun setMediaPipeEnabled(poseEnabled: Boolean, handEnabled: Boolean) {
        _uiState.update {
            it.copy(
                mediapipePoseEnabled = poseEnabled,
                mediapipeHandEnabled = handEnabled,
            )
        }
    }

    override fun importMediaPipePoseModel(uriString: String) {
        scope.launch(Dispatchers.IO) {
            val dest = copyUriToModelsDir(uriString, "pose_landmarker.task")
            if (dest != null) {
                val ok = mediaPipeEngine.loadPoseModel(dest)
                _uiState.update {
                    it.copy(
                        mediapipePoseEnabled = ok,
                        mediapipeStatus = mediaPipeEngine.statusText.value,
                    )
                }
            }
        }
    }

    override fun importMediaPipeHandModel(uriString: String) {
        scope.launch(Dispatchers.IO) {
            val dest = copyUriToModelsDir(uriString, "hand_landmarker.task")
            if (dest != null) {
                val ok = mediaPipeEngine.loadHandModel(dest)
                _uiState.update {
                    it.copy(
                        mediapipeHandEnabled = ok,
                        mediapipeStatus = mediaPipeEngine.statusText.value,
                    )
                }
            }
        }
    }

    override fun setArucoEnabled(enabled: Boolean, markerSizeM: Double) {
        val safeSize = markerSizeM.coerceIn(0.01, 2.0)
        _uiState.update { it.copy(arucoEnabled = enabled, arucoMarkerSizeM = safeSize) }
    }

    override fun runSyntheticArucoSelfTest(markerId: Int) {
        scope.launch(Dispatchers.Default) {
            val nowNs = clock.nowBoottimeNs()
            val w = 320
            val h = 240
            val camInfo = CameraInfoMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                width = w,
                height = h,
                fx = 300.0,
                fy = 300.0,
                cx = 160.0,
                cy = 120.0,
            )
            val luma = FiducialMarkerDetector.renderSyntheticMarkerGray(
                markerId = markerId.coerceIn(0, 49),
                imgW = w,
                imgH = h,
                sizePx = 100,
            )
            val result = FiducialMarkerDetector.detect(
                luma = luma,
                width = w,
                height = h,
                cameraInfo = camInfo,
                markerSizeM = _uiState.value.arucoMarkerSizeM,
            )
            latestAruco = result
            nodeBus.publishJson(TopicCatalog.VISION_ARUCO, ArucoMarkersMsg.serializer(), result, publishTimeNs = nowNs)
            _uiState.update { it.copy(latestAruco = result) }
        }
    }

    override fun updateVisualServoConfig(config: VisualServoConfig) {
        visualServoController.config = config
        _uiState.update { it.copy(visualServoConfig = config) }
        if (!config.enabled) {
            sendTeleopCmdVel(0.0, 0.0, 0.0, source = "visual_servo_off")
            lastServoCmdText = "Servo disabled"
        }
    }

    override fun setMultiSyncEnabled(enabled: Boolean, role: CameraSyncRole) {
        multiNodeSync.role = role
        if (enabled) {
            runCatching { multiNodeSync.start(enableBroadcastBeacon = true) }
        } else {
            multiNodeSync.stop()
        }
        _uiState.update {
            it.copy(
                multiSyncEnabled = enabled,
                multiSyncRole = role,
                multiSyncNodeId = multiNodeSync.nodeId,
                multiSyncPeers = multiNodeSync.peers.value,
            )
        }
    }

    override fun pingSyncPeer(host: String, port: Int) {
        multiNodeSync.addAndPingPeer(host.trim(), port.coerceIn(1, 65_535))
    }

    override fun triggerSyncedEpisodeStart(taskDescription: String) {
        startRecording(taskDescription)
        val epId = mcapRecorder.status.value.activeEpisodeId ?: lastEpisodeId
        if (_uiState.value.multiSyncEnabled) {
            multiNodeSync.broadcastStartEpisode(epId, taskDescription)
        }
    }

    override fun triggerSyncedEpisodeStop(success: Boolean) {
        val epId = mcapRecorder.status.value.activeEpisodeId ?: lastEpisodeId
        stopRecording(success)
        if (_uiState.value.multiSyncEnabled) {
            multiNodeSync.broadcastStopEpisode(epId, success)
        }
    }

    override fun setServoProtocol(protocol: ServoProtocolType) {
        servoBusManager.protocol = protocol
        _uiState.update { it.copy(servoProtocol = protocol) }
    }

    override fun scanServos() {
        scope.launch(Dispatchers.IO) {
            if (hardwareLinkManager.activeTransport.value == null) {
                _uiState.update { it.copy(servoStatusMessage = "请先在「控车」页连接 USB-OTG 或 Wi-Fi 链路") }
                return@launch
            }
            _uiState.update { it.copy(servoStatusMessage = "正在扫描总线舵机 ID 1..12...") }
            val found = servoBusManager.scanBus(1..12)
            _uiState.update {
                it.copy(
                    servos = servoBusManager.servos.value,
                    servoStatusMessage = if (found.isEmpty()) "未检测到在线舵机" else "已发现 ${found.size} 个舵机: ${found.joinToString()}",
                )
            }
        }
    }

    override fun setServoPolling(enabled: Boolean) {
        if (enabled) {
            val ids = servoBusManager.servos.value.map { it.id }.ifEmpty { (1..6).toList() }
            servoBusManager.startPolling(ids, pollHz = 30)
        } else {
            servoBusManager.stopPolling()
        }
        _uiState.update { it.copy(servoPolling = servoBusManager.isPolling.value) }
    }

    override fun setServoTorqueAll(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            val ok = servoBusManager.setTorqueAll(enabled)
            _uiState.update {
                it.copy(
                    servos = servoBusManager.servos.value,
                    servoStatusMessage = if (ok) {
                        if (enabled) "已开启全部舵机扭矩" else "已释放全部舵机扭矩"
                    } else {
                        "舵机扭矩指令发送失败（检查连接）"
                    },
                )
            }
        }
    }

    override fun setServoPosition(id: Int, rad: Double) {
        scope.launch(Dispatchers.IO) {
            servoBusManager.setJointPosition(id, rad)
        }
    }

    override fun refreshBilling() {
        billingManager.startConnection()
        _uiState.update { it.copy(billing = billingManager.state.value) }
    }

    override fun restorePurchases() {
        billingManager.restorePurchases()
        _uiState.update { it.copy(billing = billingManager.state.value) }
    }

    override fun setDeveloperPreviewPro(enabled: Boolean) {
        billingManager.setDeveloperPreviewPro(enabled)
        _uiState.update { it.copy(billing = billingManager.state.value) }
    }

    fun launchMonthlyPurchase(activity: Activity) {
        billingManager.launchMonthlyPurchase(activity)
    }

    fun launchLifetimePurchase(activity: Activity) {
        billingManager.launchLifetimePurchase(activity)
    }

    private fun copyUriToModelsDir(uriString: String, fallbackName: String): File? = runCatching {
        val uri = Uri.parse(uriString)
        val dest = File(modelsDir, fallbackName)
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return@runCatching null
        dest.takeIf { it.exists() && it.length() > 0L }
    }.getOrNull()

    private fun processVisionFrameForAi(pkt: VisionFramePacket) {
        val state = _uiState.value
        val needAnnotated = state.publishAnnotatedStream
        val needBitmap = needAnnotated ||
            (state.onnxEnabled && onnxYoloEngine.isModelLoaded) ||
            (state.mediapipePoseEnabled && mediaPipeEngine.isPoseReady) ||
            (state.mediapipeHandEnabled && mediaPipeEngine.isHandReady)

        var frameAruco: ArucoMarkersMsg? = null
        var frameDets: DetectionsMsg? = null
        var frameObj3d: Objects3DMsg? = null
        var frameKeypoints: KeypointsMsg? = null

        // 1. ArUco / AprilTag marker detection directly on raw luma Y-plane (zero RGB conversion cost!)
        if (state.arucoEnabled) {
            val lumaSize = pkt.width * pkt.height
            if (pkt.nv21.size >= lumaSize) {
                val luma = pkt.nv21.copyOfRange(0, lumaSize)
                val arucoMsg = FiducialMarkerDetector.detect(
                    luma = luma,
                    width = pkt.width,
                    height = pkt.height,
                    cameraInfo = pkt.cameraInfo,
                    markerSizeM = state.arucoMarkerSizeM,
                    timestamp = TimeSyncClock.toFoxgloveTime(pkt.timestampNs),
                )
                frameAruco = arucoMsg
                if (arucoMsg.markers.isNotEmpty() || latestAruco?.markers?.isNotEmpty() == true) {
                    latestAruco = arucoMsg
                    nodeBus.publishJson(TopicCatalog.VISION_ARUCO, ArucoMarkersMsg.serializer(), arucoMsg, pkt.timestampNs)
                }
                visualServoController.computeFromAruco(arucoMsg, pkt.timestampNs)?.let { cmd ->
                    emitServoCmd(cmd)
                }
            }
        }

        // 2. Bitmap-backed ONNX YOLO11 + Depth3D + MediaPipe + Annotated Dual-Stream Rendering
        if (needBitmap) {
            val baos = ByteArrayOutputStream()
            val ok = YuvImage(pkt.nv21, ImageFormat.NV21, pkt.width, pkt.height, null)
                .compressToJpeg(Rect(0, 0, pkt.width, pkt.height), 82, baos)
            val bitmap = if (ok) {
                val bytes = baos.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } else null

            if (bitmap != null) {
                try {
                    if (state.onnxEnabled && onnxYoloEngine.isModelLoaded) {
                        val dets = onnxYoloEngine.detect(bitmap, pkt.timestampNs)
                        if (dets != null) {
                            frameDets = dets
                            latestDetections = dets
                            nodeBus.publishJson(TopicCatalog.VISION_DETECTIONS, DetectionsMsg.serializer(), dets, pkt.timestampNs)

                            val depth = pkt.depthLittleEndian
                            if (depth != null && pkt.depthWidth > 0 && pkt.depthHeight > 0) {
                                val obj3d = Depth3DProjector.project(
                                    detections = dets,
                                    cameraInfo = pkt.cameraInfo,
                                    depthMmLittleEndian = depth,
                                    depthWidth = pkt.depthWidth,
                                    depthHeight = pkt.depthHeight,
                                    rgbWidth = pkt.width,
                                    rgbHeight = pkt.height,
                                    odom = pkt.odom,
                                )
                                frameObj3d = obj3d
                                latestObjects3D = obj3d
                                nodeBus.publishJson(TopicCatalog.VISION_OBJECTS_3D, Objects3DMsg.serializer(), obj3d, pkt.timestampNs)
                                visualServoController.computeFromObjects3D(obj3d, pkt.timestampNs)?.let { emitServoCmd(it) }
                            } else {
                                visualServoController.computeFromDetections2D(dets, pkt.width, pkt.height, pkt.timestampNs)?.let { emitServoCmd(it) }
                            }
                        }
                    }

                    if (state.mediapipePoseEnabled && mediaPipeEngine.isPoseReady) {
                        mediaPipeEngine.detectPose(bitmap, pkt.timestampNs)?.let { kp ->
                            frameKeypoints = kp
                            latestKeypoints = kp
                            nodeBus.publishJson(TopicCatalog.VISION_KEYPOINTS, KeypointsMsg.serializer(), kp, pkt.timestampNs)
                        }
                    }
                    if (state.mediapipeHandEnabled && mediaPipeEngine.isHandReady) {
                        mediaPipeEngine.detectHand(bitmap, pkt.timestampNs)?.let { kp ->
                            frameKeypoints = kp
                            latestKeypoints = kp
                            nodeBus.publishJson(TopicCatalog.VISION_KEYPOINTS, KeypointsMsg.serializer(), kp, pkt.timestampNs)
                        }
                    }

                    if (needAnnotated) {
                        val dev = latestDeviceStatus
                        val hud = buildString {
                            append("NodeDeck AI")
                            frameDets?.let { append(" | DET ${it.detections.size} (${String.format(Locale.US, "%.0fms", it.infer_ms)})") }
                            frameAruco?.takeIf { it.markers.isNotEmpty() }?.let { append(" | TAG ${it.markers.size}") }
                            dev?.let { append(" | BAT ${it.battery_pct}% ${String.format(Locale.US, "%.1f°C", it.battery_temp_c)}") }
                        }
                        val annotated = AnnotatedFrameRenderer.render(
                            source = bitmap,
                            detections = frameDets ?: latestDetections,
                            objects3D = frameObj3d ?: latestObjects3D,
                            keypoints = frameKeypoints ?: latestKeypoints,
                            aruco = frameAruco ?: latestAruco,
                            hudLine = hud,
                            estopActive = nodeBus.estopActive.value,
                        )
                        try {
                            val annJpeg = AnnotatedFrameRenderer.bitmapToJpeg(annotated, 72)
                            annotatedJpegFrameCounter.incrementAndGet()
                            lanHttpServer.updateAnnotatedJpegFrame(annJpeg)
                            nodeBus.publishJson(
                                topic = TopicCatalog.VISION_IMAGE_ANNOTATED,
                                serializer = CompressedImageMsg.serializer(),
                                message = CompressedImageMsg(
                                    timestamp = TimeSyncClock.toFoxgloveTime(pkt.timestampNs),
                                    frame_id = "camera_optical",
                                    data = android.util.Base64.encodeToString(annJpeg, android.util.Base64.NO_WRAP),
                                    format = "jpeg",
                                    width = annotated.width,
                                    height = annotated.height,
                                ),
                                publishTimeNs = pkt.timestampNs,
                            )

                            if (state.h264StreamEnabled) {
                                var enc = annotatedH264Encoder
                                if (enc == null || !enc.isRunning) {
                                    enc = H264HardwareEncoder(
                                        width = annotated.width,
                                        height = annotated.height,
                                        fps = 8,
                                        bitrateBps = 1_500_000,
                                    ) { frame ->
                                        val b64 = android.util.Base64.encodeToString(frame.annexBBytes, android.util.Base64.NO_WRAP)
                                        nodeBus.publishJson(
                                            topic = TopicCatalog.VISION_VIDEO_ANNOTATED,
                                            serializer = CompressedVideoMsg.serializer(),
                                            message = CompressedVideoMsg(
                                                timestamp = TimeSyncClock.toFoxgloveTime(frame.timestampNs),
                                                frame_id = "camera_optical",
                                                data = b64,
                                                format = "h264",
                                                width = frame.width,
                                                height = frame.height,
                                                is_keyframe = frame.isKeyFrame,
                                            ),
                                            publishTimeNs = frame.timestampNs,
                                        )
                                        annotatedH264FrameCounter.incrementAndGet()
                                    }
                                    if (enc.start()) {
                                        annotatedH264Encoder = enc
                                    }
                                }
                                annotatedH264Encoder?.encodeNv21(
                                    AnnotatedFrameRenderer.bitmapToNv21(annotated),
                                    annotated.width,
                                    annotated.height,
                                    pkt.timestampNs,
                                )
                            }
                        } finally {
                            annotated.recycle()
                        }
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        // 3. Visual Servo lost-target safety stop
        visualServoController.checkLostTimeout(pkt.timestampNs)?.let { emitServoCmd(it) }
    }

    private fun emitServoCmd(cmd: CmdVelMsg) {
        if (!nodeBus.estopActive.value) {
            nodeBus.emitInboundCmdVel(cmd)
            lastServoCmdText = String.format(Locale.US, "%s: vx=%.2f wz=%.2f", cmd.source, cmd.linear_x, cmd.angular_z)
        }
    }

    private fun startSyncCommandListener() {
        scope.launch(Dispatchers.Default) {
            multiNodeSync.remoteCommands.collect { cmd ->
                when (cmd.type) {
                    SyncCommandType.START_EPISODE -> {
                        if (!mcapRecorder.status.value.isRecording) {
                            startRecording(cmd.taskDescription)
                        }
                    }
                    SyncCommandType.STOP_EPISODE -> {
                        if (mcapRecorder.status.value.isRecording) {
                            stopRecording(cmd.success)
                        }
                    }
                    SyncCommandType.DISCARD_EPISODE -> {
                        if (mcapRecorder.status.value.isRecording) {
                            discardRecording()
                        }
                    }
                }
            }
        }
    }

    override fun updateSafetyLimits(
        maxLinearMps: Double,
        maxAngularRadPs: Double,
        watchdogTimeoutMs: Long,
    ) {
        val safeLinear = if (maxLinearMps.isFinite()) maxLinearMps.coerceAtLeast(0.0) else 1.0
        val safeAngular = if (maxAngularRadPs.isFinite()) maxAngularRadPs.coerceAtLeast(0.0) else 2.0
        val safeWatchdog = watchdogTimeoutMs.coerceAtLeast(50L)

        hardwareLinkManager.safetyController.updateLimits(
            SafetyLimits(
                maxLinearMps = safeLinear,
                maxAngularRadPs = safeAngular,
                defaultWatchdogTimeoutMs = safeWatchdog,
            ),
        )
        _uiState.update {
            it.copy(
                maxLinearMps = safeLinear,
                maxAngularRadPs = safeAngular,
                watchdogTimeoutMs = safeWatchdog,
            )
        }
    }

    override fun sendTeleopCmdVel(
        linearX: Double,
        linearY: Double,
        angularZ: Double,
        source: String,
    ) {
        val nowNs = clock.nowBoottimeNs()
        val cmd = CmdVelMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
            linear_x = linearX,
            linear_y = linearY,
            angular_z = angularZ,
            timeout_ms = _uiState.value.watchdogTimeoutMs,
            source = source,
        )
        nodeBus.emitInboundCmdVel(cmd)
    }

    override fun sendGamepadJoy(axes: List<Float>, buttons: List<Int>) {
        val nowNs = clock.nowBoottimeNs()
        val msg = JoyMsg(
            timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
            axes = axes,
            buttons = buttons,
        )
        nodeBus.publishJson(
            topic = TopicCatalog.JOY,
            serializer = JoyMsg.serializer(),
            message = msg,
            publishTimeNs = nowNs,
        )
    }

    // -------------------------------------------------------------------------
    // Internal Fan-out, Adapter Reconfiguration, and 4 Hz UI Snapshot Loop
    // -------------------------------------------------------------------------

    private fun startBusFanOutLoops() {
        // Primary NodeBus collector: updates local caches and dispatches non-blockingly
        scope.launch(Dispatchers.Default) {
            nodeBus.envelopes.collect { env ->
                when (env.topic) {
                    TopicCatalog.IMU_RAW -> {
                        (env.decoded as? ImuRawMsg)?.let { latestImu = it }
                    }

                    TopicCatalog.ARCORE_ODOM -> {
                        (env.decoded as? OdometryMsg)?.let { latestOdom = it }
                    }

                    TopicCatalog.DEVICE_STATUS -> {
                        (env.decoded as? DeviceStatusMsg)?.let { latestDeviceStatus = it }
                    }

                    TopicCatalog.GNSS_FIX -> {
                        (env.decoded as? GnssFixMsg)?.let { latestGnss = it }
                    }

                    TopicCatalog.ENV_BAROMETER -> {
                        (env.decoded as? BarometerMsg)?.let { latestBaro = it }
                    }

                    TopicCatalog.JOINT_STATES -> {
                        (env.decoded as? JointStateMsg)?.let { latestJointStates = it }
                    }

                    TopicCatalog.CMD_VEL -> {
                        (env.decoded as? CmdVelMsg)?.let { latestCmdVel = it }
                    }

                    TopicCatalog.SERIAL_TX_RAW,
                    TopicCatalog.SERIAL_RX_RAW,
                    -> {
                        (env.decoded as? SerialRawMsg)?.let { recordSerialLog(it) }
                    }
                }

                if (foxgloveAdapter.isRunning.value) {
                    foxgloveChannel.trySend(env)
                }
                if (mcapRecorder.status.value.isRecording) {
                    mcapChannel.trySend(env)
                }
                if (mavlinkAdapter?.isRunning?.value == true) {
                    mavlinkChannel.trySend(env)
                }
                if (zenohAdapter?.isRunning?.value == true) {
                    zenohChannel.trySend(env)
                }
            }
        }

        // Foxglove WebSocket sink
        scope.launch(Dispatchers.IO) {
            for (env in foxgloveChannel) {
                try {
                    if (foxgloveAdapter.isRunning.value) {
                        foxgloveAdapter.onEnvelope(env)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Keep fan-out resilient
                }
            }
        }

        // MCAP Disk Recorder sink
        scope.launch(Dispatchers.IO) {
            for (env in mcapChannel) {
                try {
                    if (mcapRecorder.status.value.isRecording) {
                        mcapRecorder.onEnvelope(env)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Keep fan-out resilient
                }
            }
        }

        // MAVLink v2 bridge sink
        scope.launch(Dispatchers.IO) {
            for (env in mavlinkChannel) {
                val adapter = mavlinkAdapter ?: continue
                try {
                    if (adapter.isRunning.value) {
                        adapter.onEnvelope(env)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Keep fan-out resilient
                }
            }
        }

        // Zenoh bridge sink
        scope.launch(Dispatchers.IO) {
            for (env in zenohChannel) {
                val adapter = zenohAdapter ?: continue
                try {
                    if (adapter.isRunning.value) {
                        adapter.onEnvelope(env)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Keep fan-out resilient
                }
            }
        }
    }

    private fun startUiSnapshotLoop() {
        scope.launch(Dispatchers.Default) {
            var tick = 0
            while (isActive) {
                delay(UI_SNAPSHOT_INTERVAL_MS)
                tick++
                val refreshIp = (tick % 8 == 0) // refresh LAN IP every ~2 s
                val currentIp = if (refreshIp) detectLocalIpv4() else _uiState.value.localIp
                val transport = hardwareLinkManager.activeTransport.value
                val hardwareState = hardwareLinkManager.transportState.value
                val stats = nodeBus.snapshotStats()
                val zStats = zenohAdapter?.stats?.value ?: ZenohStats()
                val recStatus = mcapRecorder.status.value
                val serialSnapshot = snapshotSerialLogs()

                // Sample aligned LeRobot v2.1 row at 4 Hz (or higher when needed) while recording
                if (recStatus.isRecording) {
                    val nowNs = clock.nowBoottimeNs()
                    val imu = latestImu
                    val odom = latestOdom
                    val js = latestJointStates
                    val cmd = latestCmdVel
                    synchronized(leRobotLock) {
                        leRobotRows.add(
                            LeRobotFrameRow(
                                timestampSec = ((nowNs - episodeStartNs).coerceAtLeast(0L)) / 1_000_000_000.0,
                                frameIndex = leRobotRows.size.toLong(),
                                episodeIndex = 0L,
                                taskIndex = 0L,
                                observationState = js?.position ?: emptyList(),
                                action = cmd?.let { listOf(it.linear_x, it.linear_y, it.angular_z) } ?: emptyList(),
                                imuAccel = imu?.accel ?: Vec3(),
                                imuGyro = imu?.gyro ?: Vec3(),
                                posePos = odom?.pose?.position ?: Vec3(),
                                poseQuat = odom?.pose?.orientation ?: Quaternion.IDENTITY,
                            ),
                        )
                    }
                }
                val leRobotCount = synchronized(leRobotLock) { leRobotRows.size }

                // Keep battery/thermal/storage readable even before service starts
                if (attachedLifecycleOwner == null && tick % 4 == 0) {
                    latestDeviceStatus = sensorHub.readDeviceStatusSnapshot()
                }

                _uiState.update { state ->
                    state.copy(
                        serviceRunning = attachedLifecycleOwner != null,
                        localIp = currentIp,
                        estopActive = nodeBus.estopActive.value,
                        activeVisionBackend = visionEngine.activeBackend.value,
                        rawJpegFramesSent = rawJpegFrameCounter.get(),
                        h264FramesSent = h264FrameCounter.get(),
                        annotatedJpegFramesSent = annotatedJpegFrameCounter.get(),
                        annotatedH264FramesSent = annotatedH264FrameCounter.get(),
                        latestImu = latestImu,
                        latestOdom = latestOdom,
                        latestGnss = latestGnss,
                        latestBaro = latestBaro,
                        latestDeviceStatus = latestDeviceStatus,
                        modelCatalogStates = modelDownloader.states.value,
                        customModelDownloadStatus = modelDownloader.customStatus.value,
                        customModelDownloadProgress = modelDownloader.customProgress.value,
                        latestDetections = latestDetections,
                        latestObjects3D = latestObjects3D,
                        latestKeypoints = latestKeypoints,
                        latestAruco = latestAruco,
                        lastServoCmdText = lastServoCmdText,
                        onnxModelStatus = onnxYoloEngine.statusText.value,
                        onnxLoadedModelName = onnxYoloEngine.loadedModelName.value,
                        mediapipeStatus = mediaPipeEngine.statusText.value,
                        topicStats = stats,
                        foxglovePort = foxgloveAdapter.port,
                        foxgloveClients = foxgloveAdapter.clientCount.value,
                        httpDownloadPort = lanHttpServer.port,
                        zenohStats = zStats,
                        recordingStatus = recStatus,
                        leRobotFrameCount = leRobotCount,
                        multiSyncPeers = multiNodeSync.peers.value,
                        servos = servoBusManager.servos.value,
                        servoPolling = servoBusManager.isPolling.value,
                        billing = billingManager.state.value,
                        hardwareState = hardwareState,
                        hardwareLabel = transport?.label ?: "Disconnected",
                        serialLogs = serialSnapshot,
                    )
                }
            }
        }
    }

    private fun rebuildAndStartMavlinkLocked(state: NodeUiState) {
        stopMavlinkLocked()
        val config = MavlinkConfig(
            transportMode = state.mavlinkMode,
            remoteHost = state.mavlinkTargetHost.ifBlank { "127.0.0.1" },
            remotePort = state.mavlinkTargetPort.coerceIn(1, 65_535),
            localUdpPort = state.mavlinkLocalPort.coerceIn(0, 65_535),
            maxLinearSpeedMps = state.maxLinearMps.coerceAtLeast(0.1),
            maxAngularSpeedRadPerSec = state.maxAngularRadPs.coerceAtLeast(0.1),
        )
        val callbackTx: ((ByteArray) -> Unit)? = if (state.mavlinkMode == MavlinkTransportMode.CALLBACK) {
            { bytes ->
                scope.launch(Dispatchers.IO) {
                    runCatching { hardwareLinkManager.transmitRaw(bytes) }
                }
            }
        } else {
            null
        }
        val adapter = MavlinkAdapter(
            nodeBus = nodeBus,
            config = config,
            onTxBytes = callbackTx,
            scope = scope,
        )
        mavlinkAdapter = adapter
        runCatching { adapter.start() }
    }

    private fun stopMavlinkLocked() {
        val current = mavlinkAdapter
        mavlinkAdapter = null
        runCatching { current?.stop() }
    }

    private fun rebuildAndStartZenohLocked(state: NodeUiState) {
        stopZenohLocked()
        val config = ZenohConfig(
            mode = state.zenohMode,
            endpointHost = state.zenohHost.ifBlank { "127.0.0.1" },
            endpointPort = state.zenohPort.coerceIn(1, 65_535),
            robotId = state.zenohRobotId.ifBlank { "nodedeck01" },
            namespaceProfile = state.zenohProfile,
        )
        val adapter = ZenohProtocolAdapter(
            nodeBus = nodeBus,
            config = config,
        )
        zenohAdapter = adapter
        runCatching { adapter.start() }
    }

    private fun stopZenohLocked() {
        val current = zenohAdapter
        zenohAdapter = null
        runCatching { current?.stop() }
    }

    private fun recordSerialLog(msg: SerialRawMsg) {
        val preview = msg.text.trim().ifBlank { msg.hex }.take(120)
        val line = "[${msg.direction.uppercase(Locale.US)}/${msg.transport}] $preview"
        synchronized(serialLogLock) {
            if (serialLogBuffer.size >= MAX_SERIAL_LOG_LINES) {
                serialLogBuffer.removeFirst()
            }
            serialLogBuffer.addLast(line)
        }
    }

    private fun snapshotSerialLogs(): List<String> = synchronized(serialLogLock) {
        serialLogBuffer.toList()
    }

    private fun listRecordedFiles(): List<String> {
        if (!recordingsDir.exists()) return emptyList()
        return recordingsDir.listFiles()
            ?.asSequence()
            ?.filter {
                it.isFile && (
                    it.name.endsWith(".mcap", ignoreCase = true) ||
                        it.name.endsWith(".json", ignoreCase = true) ||
                        it.name.endsWith(".zip", ignoreCase = true) ||
                        it.name.endsWith(".mp4", ignoreCase = true) ||
                        it.name.endsWith(".parquet", ignoreCase = true)
                    )
            }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.name }
            ?.toList()
            ?: emptyList()
    }

    private fun requestServiceRefresh() {
        if (attachedLifecycleOwner != null) {
            runCatching {
                appContext.startService(NodeForegroundService.refreshIntent(appContext))
            }
        }
    }

    fun detectLocalIpv4(): String = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        var preferredIp: String? = null
        var fallbackIp: String? = null

        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
            val name = iface.name.lowercase(Locale.US)
            val isPreferredIface = name.startsWith("wlan") ||
                name.startsWith("eth") ||
                name.startsWith("ap") ||
                name.startsWith("rndis")

            for (addr in iface.inetAddresses.toList()) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    val hostAddr = addr.hostAddress ?: continue
                    if (isPreferredIface && addr.isSiteLocalAddress) {
                        return@runCatching hostAddr
                    }
                    if (preferredIp == null && addr.isSiteLocalAddress) {
                        preferredIp = hostAddr
                    }
                    if (fallbackIp == null) {
                        fallbackIp = hostAddr
                    }
                }
            }
        }
        preferredIp ?: fallbackIp ?: "0.0.0.0"
    }.getOrDefault("0.0.0.0")

    companion object {
        private const val DEFAULT_FOXGLOVE_PORT = 8765
        private const val DEFAULT_HTTP_PORT = 8766
        private const val UI_SNAPSHOT_INTERVAL_MS = 250L // 4 Hz UI snapshot rate
        private const val MAX_SERIAL_LOG_LINES = 80

        @Volatile
        private var instance: NodeRuntimeController? = null

        fun getInstance(context: Context): NodeRuntimeController {
            return instance ?: synchronized(this) {
                instance ?: NodeRuntimeController(context.applicationContext).also { instance = it }
            }
        }
    }
}
