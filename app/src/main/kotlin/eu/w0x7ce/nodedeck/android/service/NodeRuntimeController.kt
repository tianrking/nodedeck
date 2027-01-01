package eu.w0x7ce.nodedeck.android.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import eu.w0x7ce.nodedeck.android.hardware.AndroidBleNusTransport
import eu.w0x7ce.nodedeck.android.hardware.AndroidUsbSerialTransport
import eu.w0x7ce.nodedeck.android.sensor.SensorHub
import eu.w0x7ce.nodedeck.android.ui.NodeUiActions
import eu.w0x7ce.nodedeck.android.ui.NodeUiState
import eu.w0x7ce.nodedeck.android.ui.VisionBackendMode
import eu.w0x7ce.nodedeck.android.vision.VisionCaptureEngine
import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.model.DeviceStatusMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeMetaMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeStatus
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.JoyMsg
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
import eu.w0x7ce.nodedeck.mavlink.MavlinkAdapter
import eu.w0x7ce.nodedeck.mavlink.MavlinkConfig
import eu.w0x7ce.nodedeck.mavlink.MavlinkTransportMode
import eu.w0x7ce.nodedeck.mcap.McapRecorderAdapter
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
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    val clock: TimeSyncClock = TimeSyncClock(
        boottimeNsProvider = { SystemClock.elapsedRealtimeNanos() },
        monotonicNsProvider = { System.nanoTime() },
        wallClockMsProvider = { System.currentTimeMillis() },
    )

    val nodeBus: NodeBus = NodeBus(clock = clock)
    val sensorHub: SensorHub = SensorHub(appContext, nodeBus, recordingsDir)
    val visionEngine: VisionCaptureEngine = VisionCaptureEngine(appContext, nodeBus)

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
    @Volatile private var latestDeviceStatus: DeviceStatusMsg? = null

    private val serialLogLock = Any()
    private val serialLogBuffer = ArrayDeque<String>(MAX_SERIAL_LOG_LINES)

    private val _uiState = MutableStateFlow(
        NodeUiState(
            localIp = detectLocalIpv4(),
            foxglovePort = DEFAULT_FOXGLOVE_PORT,
            httpDownloadPort = DEFAULT_HTTP_PORT,
            recordedFiles = listRecordedFiles(),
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
            mcapRecorder.startRecording(
                fileName = "$episodeId.mcap",
                metadata = mapOf(
                    "mount_orientation" to currentState.mountOrientation.name,
                    "vision_backend" to visionEngine.activeBackend.value,
                    "timestamp_source" to visionEngine.timestampSource.name,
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
            mcapRecorder.stopRecording(successFlag = success, writeSidecar = true)
        }
        refreshRecordedFiles()
        _uiState.update { it.copy(recordingStatus = mcapRecorder.status.value) }
        requestServiceRefresh()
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
            }
            requestServiceRefresh()
        }
    }

    override fun disconnectHardware() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                hardwareLinkManager.detachTransport(disconnect = true)
            }
            requestServiceRefresh()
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

                _uiState.update { state ->
                    state.copy(
                        serviceRunning = attachedLifecycleOwner != null,
                        localIp = currentIp,
                        estopActive = nodeBus.estopActive.value,
                        activeVisionBackend = visionEngine.activeBackend.value,
                        latestImu = latestImu,
                        latestOdom = latestOdom,
                        latestDeviceStatus = latestDeviceStatus,
                        topicStats = stats,
                        foxglovePort = foxgloveAdapter.port,
                        foxgloveClients = foxgloveAdapter.clientCount.value,
                        httpDownloadPort = lanHttpServer.port,
                        zenohStats = zStats,
                        recordingStatus = recStatus,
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
                        it.name.endsWith(".json", ignoreCase = true)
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
