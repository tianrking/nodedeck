package eu.w0x7ce.nodedeck.android.vision

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState as ArTrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotYetAvailableException
import eu.w0x7ce.nodedeck.android.ui.VisionBackendMode
import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.math.MountOrientation
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Rep103Transform
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CameraInfoMsg
import eu.w0x7ce.nodedeck.core.model.CompressedImageMsg
import eu.w0x7ce.nodedeck.core.model.DepthImageMsg
import eu.w0x7ce.nodedeck.core.model.FrameTransform
import eu.w0x7ce.nodedeck.core.model.FrameTransformsMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import eu.w0x7ce.nodedeck.core.model.Point3Confidence
import eu.w0x7ce.nodedeck.core.model.PointCloudMsg
import eu.w0x7ce.nodedeck.core.model.Pose3D
import eu.w0x7ce.nodedeck.core.model.PoseInFrameMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.model.TrackingState
import eu.w0x7ce.nodedeck.core.time.CameraTimestampSource
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Unified vision capture engine resolving the ARCore vs CameraX camera-exclusivity conflict.
 *
 * - Inspects `CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE` to select
 *   [CameraTimestampSource.REALTIME_BOOTTIME] vs [CameraTimestampSource.MONOTONIC_UNKNOWN].
 * - In [VisionBackendMode.AUTO_ARCORE_FALLBACK], starts a headless EGL-backed ARCore [Session]
 *   (6-DoF VIO, optional Depth, PointCloud, throttled RGB JPEG, CameraInfo) and automatically
 *   falls back to CameraX if ARCore is unavailable or fails at runtime.
 * - In [VisionBackendMode.CAMERAX_ONLY], binds CameraX [ImageAnalysis] directly to the
 *   [LifecycleOwner] (e.g. `NodeForegroundService`).
 */
data class VisionFramePacket(
    val nv21: ByteArray,
    val width: Int,
    val height: Int,
    val timestampNs: Long,
    val cameraInfo: CameraInfoMsg,
    val depthLittleEndian: ByteArray? = null,
    val depthWidth: Int = 0,
    val depthHeight: Int = 0,
    val odom: OdometryMsg? = null,
)

class VisionCaptureEngine(
    private val context: Context,
    private val nodeBus: NodeBus,
    private val onVisionFrame: ((VisionFramePacket) -> Unit)? = null,
    private val onH264FrameCount: ((Long) -> Unit)? = null,
    private val onRawJpegFrame: ((ByteArray) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val lifecycleLock = Any()

    private val _activeBackend = MutableStateFlow("Idle")
    val activeBackend: StateFlow<String> = _activeBackend.asStateFlow()

    val timestampSource: CameraTimestampSource = detectCameraTimestampSource()

    @Volatile private var mountOrientation: MountOrientation = MountOrientation.PORTRAIT_UPRIGHT
    @Volatile private var currentMode: VisionBackendMode = VisionBackendMode.AUTO_ARCORE_FALLBACK
    @Volatile private var boundLifecycleOwner: LifecycleOwner? = null

    private val isRunning = AtomicBoolean(false)
    private val arLoopRunning = AtomicBoolean(false)

    // ARCore thread & state
    private var arThread: HandlerThread? = null
    private var arHandler: Handler? = null
    @Volatile private var arSession: Session? = null

    // CameraX state
    @Volatile private var cameraProvider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null

    // Frame throttling & odometry differentiation state
    @Volatile private var lastRgbPublishNs: Long = 0L
    @Volatile private var lastDepthPublishNs: Long = 0L
    @Volatile private var lastCloudPublishNs: Long = 0L
    @Volatile private var lastCameraInfoPublishNs: Long = 0L
    @Volatile private var lastClockRecalNs: Long = 0L
    @Volatile private var lastAiDispatchNs: Long = 0L
    @Volatile private var lastDepthBytes: ByteArray? = null
    @Volatile private var lastDepthW: Int = 0
    @Volatile private var lastDepthH: Int = 0
    @Volatile private var lastCameraInfo: CameraInfoMsg? = null
    @Volatile private var lastOdom: OdometryMsg? = null

    // Hardware H.264 encoder & optional MP4 muxer for LeRobot exports
    @Volatile var h264Enabled: Boolean = true
    @Volatile var publishRawEnabled: Boolean = true
    private var h264Encoder: H264HardwareEncoder? = null
    private var h264FramesSent: Long = 0L
    private var pendingMp4File: File? = null
    private val aiBusy = AtomicBoolean(false)
    private var aiExecutor: ExecutorService? = null

    fun startMp4Recording(outputFile: File): Boolean {
        pendingMp4File = outputFile
        return h264Encoder?.startMp4Recording(outputFile) ?: true
    }

    fun stopMp4Recording(): File? {
        pendingMp4File = null
        return h264Encoder?.stopMp4Recording()
    }

    private var prevOdomTimeNs: Long = 0L
    private var prevOdomPos: Vec3? = null
    private var prevOdomQuat: Quaternion? = null

    // Cached Camera2 intrinsics for CameraX fallback
    private val fallbackIntrinsics = readRearCamera2Intrinsics()

    fun start(
        lifecycleOwner: LifecycleOwner,
        mode: VisionBackendMode,
        mount: MountOrientation,
    ) {
        synchronized(lifecycleLock) {
            boundLifecycleOwner = lifecycleOwner
            currentMode = mode
            mountOrientation = mount
            stopInternalLocked()

            if (mode == VisionBackendMode.DISABLED) {
                _activeBackend.value = "Disabled"
                return
            }

            if (!hasCameraPermission()) {
                _activeBackend.value = "No Camera Permission"
                return
            }

            isRunning.set(true)
            resetThrottleState()
            if (aiExecutor == null) {
                aiExecutor = Executors.newSingleThreadExecutor { r ->
                    Thread(r, "nodedeck-ai-worker").apply { isDaemon = true }
                }
            }

            when (mode) {
                VisionBackendMode.AUTO_ARCORE_FALLBACK -> {
                    if (isArCoreInstalled()) {
                        startArCoreLocked(lifecycleOwner)
                    } else {
                        startCameraXLocked(lifecycleOwner)
                    }
                }

                VisionBackendMode.CAMERAX_ONLY -> {
                    startCameraXLocked(lifecycleOwner)
                }

                VisionBackendMode.DISABLED -> {
                    isRunning.set(false)
                    _activeBackend.value = "Disabled"
                }
            }
        }
    }

    fun setMode(mode: VisionBackendMode) {
        val owner = boundLifecycleOwner
        currentMode = mode
        if (owner != null) {
            start(owner, mode, mountOrientation)
        } else if (mode == VisionBackendMode.DISABLED) {
            _activeBackend.value = "Disabled"
        }
    }

    fun setMountOrientation(mount: MountOrientation) {
        mountOrientation = mount
    }

    fun stop() {
        synchronized(lifecycleLock) {
            stopInternalLocked()
            boundLifecycleOwner = null
            _activeBackend.value = "Idle"
        }
    }

    private fun stopInternalLocked() {
        isRunning.set(false)
        stopArCoreLocked()
        stopCameraXLocked()
        h264Encoder?.stop()
        h264Encoder = null
        aiExecutor?.shutdownNow()
        aiExecutor = null
    }

    private fun handleNv21ForH264AndAi(
        nv21: ByteArray,
        width: Int,
        height: Int,
        tsNs: Long,
        cameraInfo: CameraInfoMsg,
    ) {
        if (h264Enabled && publishRawEnabled) {
            val currentEnc = h264Encoder
            if (currentEnc == null || !currentEnc.isRunning) {
                val enc = H264HardwareEncoder(
                    width = width,
                    height = height,
                    fps = 15,
                    bitrateBps = 2_000_000,
                ) { frame ->
                    val b64 = Base64.encodeToString(frame.annexBBytes, Base64.NO_WRAP)
                    nodeBus.publishJson(
                        topic = TopicCatalog.CAMERA_RGB_H264,
                        serializer = eu.w0x7ce.nodedeck.core.model.CompressedVideoMsg.serializer(),
                        message = eu.w0x7ce.nodedeck.core.model.CompressedVideoMsg(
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
                    h264FramesSent++
                    onH264FrameCount?.invoke(h264FramesSent)
                }
                if (enc.start()) {
                    pendingMp4File?.let { enc.startMp4Recording(it) }
                    h264Encoder = enc
                }
            }
            h264Encoder?.encodeNv21(nv21, width, height, tsNs)
        }

        val cb = onVisionFrame ?: return
        if (tsNs - lastAiDispatchNs < AI_MIN_INTERVAL_NS) return
        if (!aiBusy.compareAndSet(false, true)) return
        lastAiDispatchNs = tsNs
        val nv21Copy = nv21.copyOf()
        val depthCopy = lastDepthBytes
        val dW = lastDepthW
        val dH = lastDepthH
        val odomSnap = lastOdom
        val exec = aiExecutor
        if (exec == null || exec.isShutdown) {
            aiBusy.set(false)
            return
        }
        exec.execute {
            try {
                cb(
                    VisionFramePacket(
                        nv21 = nv21Copy,
                        width = width,
                        height = height,
                        timestampNs = tsNs,
                        cameraInfo = cameraInfo,
                        depthLittleEndian = depthCopy,
                        depthWidth = dW,
                        depthHeight = dH,
                        odom = odomSnap,
                    ),
                )
            } catch (_: Throwable) {
                // Keep AI worker resilient
            } finally {
                aiBusy.set(false)
            }
        }
    }

    private fun resetThrottleState() {
        lastRgbPublishNs = 0L
        lastDepthPublishNs = 0L
        lastCloudPublishNs = 0L
        lastCameraInfoPublishNs = 0L
        lastClockRecalNs = 0L
        prevOdomTimeNs = 0L
        prevOdomPos = null
        prevOdomQuat = null
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun isArCoreInstalled(): Boolean = runCatching {
        val availability = ArCoreApk.getInstance().checkAvailability(appContext)
        availability == ArCoreApk.Availability.SUPPORTED_INSTALLED
    }.getOrDefault(false)

    // -------------------------------------------------------------------------
    // ARCore Headless 6-DoF + Depth Pipeline
    // -------------------------------------------------------------------------

    private fun startArCoreLocked(fallbackOwner: LifecycleOwner) {
        arLoopRunning.set(true)
        val thread = HandlerThread("nodedeck-arcore").apply { start() }
        val handler = Handler(thread.looper)
        arThread = thread
        arHandler = handler

        handler.post {
            var egl: HeadlessEglContext? = null
            var session: Session? = null
            try {
                egl = HeadlessEglContext.create()
                session = Session(appContext)
                val config = Config(session)
                val depthSupported = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                config.depthMode = if (depthSupported) {
                    Config.DepthMode.AUTOMATIC
                } else {
                    Config.DepthMode.DISABLED
                }
                config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                config.focusMode = Config.FocusMode.AUTO
                session.configure(config)
                session.setCameraTextureName(egl.oesTextureId)
                session.resume()

                arSession = session
                _activeBackend.value = if (depthSupported) {
                    "ARCore 6-DoF + Depth"
                } else {
                    "ARCore 6-DoF"
                }

                runArCoreLoop(session, depthSupported)
            } catch (_: Throwable) {
                // ARCore failed to initialize or lost camera permanently -> clean fallback to CameraX
                releaseArCoreResources(session, egl)
                arSession = null
                if (isRunning.get() && arLoopRunning.get()) {
                    arLoopRunning.set(false)
                    synchronized(lifecycleLock) {
                        if (isRunning.get() && currentMode == VisionBackendMode.AUTO_ARCORE_FALLBACK) {
                            startCameraXLocked(fallbackOwner)
                        }
                    }
                }
                return@post
            }
            releaseArCoreResources(session, egl)
            arSession = null
        }
    }

    private fun runArCoreLoop(session: Session, depthEnabled: Boolean) {
        var consecutiveCameraErrors = 0
        while (isRunning.get() && arLoopRunning.get()) {
            try {
                val frame = session.update()
                consecutiveCameraErrors = 0
                processArFrame(frame, depthEnabled)
            } catch (_: CameraNotAvailableException) {
                consecutiveCameraErrors++
                if (consecutiveCameraErrors > 15) {
                    throw CameraNotAvailableException()
                }
                sleepQuietly(50L)
            } catch (_: NotYetAvailableException) {
                sleepQuietly(16L)
            } catch (_: Throwable) {
                if (!isRunning.get() || !arLoopRunning.get()) break
                sleepQuietly(33L)
            }
        }
    }

    private fun processArFrame(frame: Frame, depthEnabled: Boolean) {
        maybeRecalibrateMonotonicClock()

        val rawTsNs = frame.timestamp
        val tsNs = if (rawTsNs > 0L) {
            nodeBus.clock.normalizeCameraTimestampNs(rawTsNs, timestampSource)
        } else {
            nodeBus.clock.nowBoottimeNs()
        }
        val foxTime = TimeSyncClock.toFoxgloveTime(tsNs)
        val camera = frame.camera

        // 1. Odometry, PoseInFrame, and TF (odom -> base_link)
        val trackingState = when (camera.trackingState) {
            ArTrackingState.TRACKING -> TrackingState.TRACKING
            ArTrackingState.PAUSED -> TrackingState.PAUSED
            ArTrackingState.STOPPED -> TrackingState.LOST
        }

        val arPose = camera.pose
        val posGl = Vec3(arPose.tx().toDouble(), arPose.ty().toDouble(), arPose.tz().toDouble())
        val quatGl = Quaternion(
            x = arPose.qx().toDouble(),
            y = arPose.qy().toDouble(),
            z = arPose.qz().toDouble(),
            w = arPose.qw().toDouble(),
        ).normalized()

        val (posRep, quatRep) = Rep103Transform.arCorePoseToRep103(posGl, quatGl, mountOrientation)
        val (linVel, angVel) = estimateVelocities(tsNs, posRep, quatRep, trackingState)
        val pose3d = Pose3D(position = posRep, orientation = quatRep)

        val odomMsg = OdometryMsg(
            timestamp = foxTime,
            frame_id = "odom",
            child_frame_id = "base_link",
            pose = pose3d,
            linear_velocity = linVel,
            angular_velocity = angVel,
            tracking_state = trackingState,
        )
        lastOdom = odomMsg
        nodeBus.publishJson(
            topic = TopicCatalog.ARCORE_ODOM,
            serializer = OdometryMsg.serializer(),
            message = odomMsg,
            publishTimeNs = tsNs,
        )

        nodeBus.publishJson(
            topic = TopicCatalog.ARCORE_POSE,
            serializer = PoseInFrameMsg.serializer(),
            message = PoseInFrameMsg(
                timestamp = foxTime,
                frame_id = "odom",
                pose = pose3d,
            ),
            publishTimeNs = tsNs,
        )

        nodeBus.publishJson(
            topic = TopicCatalog.TF,
            serializer = FrameTransformsMsg.serializer(),
            message = FrameTransformsMsg(
                transforms = listOf(
                    FrameTransform(
                        timestamp = foxTime,
                        parent_frame_id = "odom",
                        child_frame_id = "base_link",
                        translation = posRep,
                        rotation = quatRep,
                    ),
                ),
            ),
            publishTimeNs = tsNs,
        )

        // 2. Camera Intrinsics (throttled ~5 Hz)
        if (tsNs - lastCameraInfoPublishNs >= CAMERA_INFO_MIN_INTERVAL_NS) {
            lastCameraInfoPublishNs = tsNs
            runCatching {
                val intr = camera.imageIntrinsics
                val dims = intr.imageDimensions
                val focal = intr.focalLength
                val pp = intr.principalPoint
                if (dims.size >= 2 && focal.size >= 2 && pp.size >= 2) {
                    val ci = CameraInfoMsg(
                        timestamp = foxTime,
                        frame_id = "camera_optical",
                        width = dims[0],
                        height = dims[1],
                        fx = focal[0].toDouble(),
                        fy = focal[1].toDouble(),
                        cx = pp[0].toDouble(),
                        cy = pp[1].toDouble(),
                    )
                    lastCameraInfo = ci
                    nodeBus.publishJson(
                        topic = TopicCatalog.CAMERA_RGB_INFO,
                        serializer = CameraInfoMsg.serializer(),
                        message = ci,
                        publishTimeNs = tsNs,
                    )
                }
            }
        }

        // 3. Throttled RGB JPEG (~10 Hz) + Hardware H.264 + Edge AI frame dispatch
        if (tsNs - lastRgbPublishNs >= RGB_MIN_INTERVAL_NS) {
            var rgbImage: Image? = null
            try {
                rgbImage = frame.acquireCameraImage()
                val nv21 = yuvImageToNv21(rgbImage)
                if (nv21 != null) {
                    lastRgbPublishNs = tsNs
                    if (publishRawEnabled) {
                        val jpegBytes = nv21ToJpeg(nv21, rgbImage.width, rgbImage.height, JPEG_QUALITY)
                        if (jpegBytes != null) {
                            onRawJpegFrame?.invoke(jpegBytes)
                            nodeBus.publishJson(
                                topic = TopicCatalog.CAMERA_RGB_COMPRESSED,
                                serializer = CompressedImageMsg.serializer(),
                                message = CompressedImageMsg(
                                    timestamp = foxTime,
                                    frame_id = "camera_optical",
                                    data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP),
                                    format = "jpeg",
                                    width = rgbImage.width,
                                    height = rgbImage.height,
                                ),
                                publishTimeNs = tsNs,
                            )
                        }
                    }
                    val camInfo = lastCameraInfo ?: buildCameraXInfo(foxTime, rgbImage.width, rgbImage.height)
                    handleNv21ForH264AndAi(nv21, rgbImage.width, rgbImage.height, tsNs, camInfo)
                }
            } catch (_: NotYetAvailableException) {
                // Camera image not ready on this tick
            } catch (_: Throwable) {
                // Ignore transient acquisition errors
            } finally {
                runCatching { rgbImage?.close() }
            }
        }

        // 4. Optional 16-bit Depth (~5 Hz)
        if (depthEnabled && tsNs - lastDepthPublishNs >= DEPTH_MIN_INTERVAL_NS) {
            var depthImage: Image? = null
            try {
                depthImage = frame.acquireDepthImage16Bits()
                val depthMsg = encodeDepthImage16(depthImage, foxTime)
                if (depthMsg != null) {
                    lastDepthPublishNs = tsNs
                    nodeBus.publishJson(
                        topic = TopicCatalog.CAMERA_DEPTH_RAW,
                        serializer = DepthImageMsg.serializer(),
                        message = depthMsg,
                        publishTimeNs = tsNs,
                    )
                }
            } catch (_: NotYetAvailableException) {
                // Depth map still warming up
            } catch (_: Throwable) {
                // Ignore transient depth errors
            } finally {
                runCatching { depthImage?.close() }
            }
        }

        // 5. Point Cloud (~5 Hz)
        if (trackingState == TrackingState.TRACKING && tsNs - lastCloudPublishNs >= CLOUD_MIN_INTERVAL_NS) {
            runCatching {
                frame.acquirePointCloud().use { pc ->
                    val pointsBuf = pc.points
                    val idsBuf = pc.ids
                    val totalPoints = pointsBuf.remaining() / 4
                    if (totalPoints > 0) {
                        val step = (totalPoints / MAX_CLOUD_POINTS).coerceAtLeast(1)
                        val out = ArrayList<Point3Confidence>(minOf(totalPoints, MAX_CLOUD_POINTS))
                        var idx = 0
                        while (idx < totalPoints && out.size < MAX_CLOUD_POINTS) {
                            val base = idx * 4
                            val xGl = pointsBuf.get(base).toDouble()
                            val yGl = pointsBuf.get(base + 1).toDouble()
                            val zGl = pointsBuf.get(base + 2).toDouble()
                            val conf = pointsBuf.get(base + 3)
                            val rep = Rep103Transform.Q_REP103_FROM_OPENGL.rotate(Vec3(xGl, yGl, zGl))
                            val featureId = if (idx < idsBuf.limit()) idsBuf.get(idx) else 0
                            out.add(
                                Point3Confidence(
                                    x = rep.x.toFloat(),
                                    y = rep.y.toFloat(),
                                    z = rep.z.toFloat(),
                                    confidence = conf,
                                    feature_id = featureId,
                                ),
                            )
                            idx += step
                        }
                        if (out.isNotEmpty()) {
                            lastCloudPublishNs = tsNs
                            nodeBus.publishJson(
                                topic = TopicCatalog.ARCORE_POINT_CLOUD,
                                serializer = PointCloudMsg.serializer(),
                                message = PointCloudMsg(
                                    timestamp = foxTime,
                                    frame_id = "odom",
                                    points = out,
                                ),
                                publishTimeNs = tsNs,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun estimateVelocities(
        tsNs: Long,
        pos: Vec3,
        quat: Quaternion,
        trackingState: TrackingState,
    ): Pair<Vec3, Vec3> {
        if (trackingState != TrackingState.TRACKING) {
            prevOdomPos = null
            prevOdomQuat = null
            prevOdomTimeNs = 0L
            return Vec3() to Vec3()
        }

        val prevPos = prevOdomPos
        val prevQuat = prevOdomQuat
        val dtSec = (tsNs - prevOdomTimeNs) / 1_000_000_000.0

        prevOdomPos = pos
        prevOdomQuat = quat
        prevOdomTimeNs = tsNs

        if (prevPos == null || prevQuat == null || dtSec !in 0.001..0.5) {
            return Vec3() to Vec3()
        }

        val linVel = (pos - prevPos) * (1.0 / dtSec)
        val dq = (prevQuat.conjugate() * quat).normalized()
        val wClamped = dq.w.coerceIn(-1.0, 1.0)
        val angle = 2.0 * acos(if (wClamped < 0.0) -wClamped else wClamped)
        val sinHalf = sqrt((1.0 - wClamped * wClamped).coerceAtLeast(0.0))
        val sign = if (wClamped < 0.0) -1.0 else 1.0
        val angVel = if (sinHalf > 1e-6 && angle > 1e-6) {
            val scale = (sign * angle) / (sinHalf * dtSec)
            Vec3(dq.x * scale, dq.y * scale, dq.z * scale)
        } else {
            Vec3()
        }
        return linVel to angVel
    }

    private fun stopArCoreLocked() {
        arLoopRunning.set(false)
        val thread = arThread
        arThread = null
        arHandler = null
        runCatching { arSession?.pause() }
        thread?.quitSafely()
        if (thread != null && Thread.currentThread() !== thread) {
            runCatching { thread.join(600L) }
        }
        runCatching { arSession?.close() }
        arSession = null
    }

    private fun releaseArCoreResources(session: Session?, egl: HeadlessEglContext?) {
        runCatching { session?.pause() }
        runCatching { session?.close() }
        runCatching { egl?.release() }
    }

    // -------------------------------------------------------------------------
    // CameraX Fallback Pipeline
    // -------------------------------------------------------------------------

    private fun startCameraXLocked(lifecycleOwner: LifecycleOwner) {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "nodedeck-camerax-analysis").apply { isDaemon = true }
        }
        analysisExecutor = executor
        _activeBackend.value = "CameraX Fallback"

        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener(
            {
                try {
                    val provider = providerFuture.get()
                    if (!isRunning.get()) {
                        provider.unbindAll()
                        return@addListener
                    }
                    cameraProvider = provider

                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build()

                    analysis.setAnalyzer(executor) { imageProxy ->
                        processCameraXFrame(imageProxy)
                    }

                    provider.unbindAll()
                    val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                        CameraSelector.DEFAULT_BACK_CAMERA
                    } else {
                        CameraSelector.DEFAULT_FRONT_CAMERA
                    }
                    provider.bindToLifecycle(lifecycleOwner, selector, analysis)
                    _activeBackend.value = "CameraX Fallback"
                } catch (_: Throwable) {
                    _activeBackend.value = "Camera Unavailable"
                }
            },
            mainExecutor,
        )
    }

    private fun processCameraXFrame(imageProxy: ImageProxy) {
        try {
            if (!isRunning.get()) return
            maybeRecalibrateMonotonicClock()

            val rawTsNs = imageProxy.imageInfo.timestamp
            val tsNs = if (rawTsNs > 0L) {
                nodeBus.clock.normalizeCameraTimestampNs(rawTsNs, timestampSource)
            } else {
                nodeBus.clock.nowBoottimeNs()
            }

            if (tsNs - lastRgbPublishNs < RGB_MIN_INTERVAL_NS) return
            lastRgbPublishNs = tsNs

            val nv21 = imageProxyToNv21(imageProxy) ?: return
            val foxTime = TimeSyncClock.toFoxgloveTime(tsNs)

            if (publishRawEnabled) {
                val jpegBytes = nv21ToJpeg(nv21, imageProxy.width, imageProxy.height, JPEG_QUALITY)
                if (jpegBytes != null) {
                    onRawJpegFrame?.invoke(jpegBytes)
                    nodeBus.publishJson(
                        topic = TopicCatalog.CAMERA_RGB_COMPRESSED,
                        serializer = CompressedImageMsg.serializer(),
                        message = CompressedImageMsg(
                            timestamp = foxTime,
                            frame_id = "camera_optical",
                            data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP),
                            format = "jpeg",
                            width = imageProxy.width,
                            height = imageProxy.height,
                        ),
                        publishTimeNs = tsNs,
                    )
                }
            }

            val info = buildCameraXInfo(foxTime, imageProxy.width, imageProxy.height)
            lastCameraInfo = info
            if (tsNs - lastCameraInfoPublishNs >= CAMERA_INFO_MIN_INTERVAL_NS) {
                lastCameraInfoPublishNs = tsNs
                nodeBus.publishJson(
                    topic = TopicCatalog.CAMERA_RGB_INFO,
                    serializer = CameraInfoMsg.serializer(),
                    message = info,
                    publishTimeNs = tsNs,
                )
            }
            handleNv21ForH264AndAi(nv21, imageProxy.width, imageProxy.height, tsNs, info)
        } catch (_: Throwable) {
            // Keep analysis pipeline resilient
        } finally {
            imageProxy.close()
        }
    }

    private fun stopCameraXLocked() {
        val provider = cameraProvider
        cameraProvider = null
        if (provider != null) {
            mainExecutor.execute {
                runCatching { provider.unbindAll() }
            }
        }
        analysisExecutor?.shutdownNow()
        analysisExecutor = null
    }

    // -------------------------------------------------------------------------
    // Camera2 Timestamp Source & Intrinsics Inspection
    // -------------------------------------------------------------------------

    private fun detectCameraTimestampSource(): CameraTimestampSource = runCatching {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return@runCatching CameraTimestampSource.MONOTONIC_UNKNOWN
        val camId = selectRearCameraId(cm) ?: return@runCatching CameraTimestampSource.MONOTONIC_UNKNOWN
        val chars = cm.getCameraCharacteristics(camId)
        val source = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        if (source == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
            CameraTimestampSource.REALTIME_BOOTTIME
        } else {
            CameraTimestampSource.MONOTONIC_UNKNOWN
        }
    }.getOrDefault(CameraTimestampSource.MONOTONIC_UNKNOWN)

    private data class Camera2IntrinsicsHint(
        val refWidth: Int,
        val refHeight: Int,
        val fx: Double,
        val fy: Double,
        val cx: Double,
        val cy: Double,
    )

    private fun readRearCamera2Intrinsics(): Camera2IntrinsicsHint? = runCatching {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return@runCatching null
        val camId = selectRearCameraId(cm) ?: return@runCatching null
        val chars = cm.getCameraCharacteristics(camId)
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@runCatching null
        val refW = activeArray.width().coerceAtLeast(1)
        val refH = activeArray.height().coerceAtLeast(1)

        val cal = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        if (cal != null && cal.size >= 4 && cal[0] > 0f && cal[1] > 0f) {
            return@runCatching Camera2IntrinsicsHint(
                refWidth = refW,
                refHeight = refH,
                fx = cal[0].toDouble(),
                fy = cal[1].toDouble(),
                cx = cal[2].toDouble(),
                cy = cal[3].toDouble(),
            )
        }

        val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        if (physSize != null && focalLengths != null && focalLengths.isNotEmpty() &&
            physSize.width > 0f && physSize.height > 0f
        ) {
            val fMm = focalLengths[0].toDouble()
            val fx = fMm * refW / physSize.width.toDouble()
            val fy = fMm * refH / physSize.height.toDouble()
            return@runCatching Camera2IntrinsicsHint(
                refWidth = refW,
                refHeight = refH,
                fx = fx,
                fy = fy,
                cx = refW / 2.0,
                cy = refH / 2.0,
            )
        }
        null
    }.getOrNull()

    private fun buildCameraXInfo(
        foxTime: eu.w0x7ce.nodedeck.core.model.FoxgloveTime,
        width: Int,
        height: Int,
    ): CameraInfoMsg {
        val hint = fallbackIntrinsics
        if (hint != null) {
            val sx = width.toDouble() / hint.refWidth.toDouble()
            val sy = height.toDouble() / hint.refHeight.toDouble()
            return CameraInfoMsg(
                timestamp = foxTime,
                frame_id = "camera_optical",
                width = width,
                height = height,
                fx = hint.fx * sx,
                fy = hint.fy * sy,
                cx = hint.cx * sx,
                cy = hint.cy * sy,
            )
        }
        val approxF = width * 0.85
        return CameraInfoMsg(
            timestamp = foxTime,
            frame_id = "camera_optical",
            width = width,
            height = height,
            fx = approxF,
            fy = approxF,
            cx = width / 2.0,
            cy = height / 2.0,
        )
    }

    private fun selectRearCameraId(cm: CameraManager): String? {
        val ids = cm.cameraIdList
        for (id in ids) {
            val facing = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
        }
        return ids.firstOrNull()
    }

    private fun maybeRecalibrateMonotonicClock() {
        if (timestampSource != CameraTimestampSource.MONOTONIC_UNKNOWN) return
        val now = nodeBus.clock.nowBoottimeNs()
        if (now - lastClockRecalNs >= CLOCK_RECAL_INTERVAL_NS) {
            lastClockRecalNs = now
            nodeBus.clock.recalibrateMonotonicOffset()
        }
    }

    // -------------------------------------------------------------------------
    // Image Encoding Helpers (YUV_420_888 -> NV21 -> JPEG, DEPTH16 -> 16UC1)
    // -------------------------------------------------------------------------

    private fun yuvImageToNv21(image: Image): ByteArray? {
        if (image.format != ImageFormat.YUV_420_888 || image.planes.size < 3) return null
        val planes = image.planes
        return yuvPlanesToNv21(
            width = image.width,
            height = image.height,
            yBuf = planes[0].buffer,
            yRowStride = planes[0].rowStride,
            yPixelStride = planes[0].pixelStride,
            uBuf = planes[1].buffer,
            uRowStride = planes[1].rowStride,
            uPixelStride = planes[1].pixelStride,
            vBuf = planes[2].buffer,
            vRowStride = planes[2].rowStride,
            vPixelStride = planes[2].pixelStride,
        )
    }

    private fun imageProxyToNv21(proxy: ImageProxy): ByteArray? {
        if (proxy.planes.size < 3) return null
        val planes = proxy.planes
        return yuvPlanesToNv21(
            width = proxy.width,
            height = proxy.height,
            yBuf = planes[0].buffer,
            yRowStride = planes[0].rowStride,
            yPixelStride = planes[0].pixelStride,
            uBuf = planes[1].buffer,
            uRowStride = planes[1].rowStride,
            uPixelStride = planes[1].pixelStride,
            vBuf = planes[2].buffer,
            vRowStride = planes[2].rowStride,
            vPixelStride = planes[2].pixelStride,
        )
    }

    private fun yuvPlanesToNv21(
        width: Int,
        height: Int,
        yBuf: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uBuf: ByteBuffer,
        uRowStride: Int,
        uPixelStride: Int,
        vBuf: ByteBuffer,
        vRowStride: Int,
        vPixelStride: Int,
    ): ByteArray {
        val nv21 = ByteArray(width * height * 3 / 2)
        val yDup = yBuf.duplicate()
        val uDup = uBuf.duplicate()
        val vDup = vBuf.duplicate()

        var dstPos = 0
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            if (yPixelStride == 1) {
                yDup.position(rowStart)
                yDup.get(nv21, dstPos, width)
                dstPos += width
            } else {
                for (col in 0 until width) {
                    nv21[dstPos++] = yDup.get(rowStart + col * yPixelStride)
                }
            }
        }

        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uLimit = uDup.limit()
        val vLimit = vDup.limit()
        for (row in 0 until chromaHeight) {
            val vRowStart = row * vRowStride
            val uRowStart = row * uRowStride
            for (col in 0 until chromaWidth) {
                val vIndex = vRowStart + col * vPixelStride
                val uIndex = uRowStart + col * uPixelStride
                nv21[dstPos++] = if (vIndex < vLimit) vDup.get(vIndex) else 128.toByte()
                nv21[dstPos++] = if (uIndex < uLimit) uDup.get(uIndex) else 128.toByte()
            }
        }
        return nv21
    }

    private fun nv21ToJpeg(nv21: ByteArray, width: Int, height: Int, quality: Int): ByteArray? {
        val baos = ByteArrayOutputStream()
        val yuv = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val ok = yuv.compressToJpeg(Rect(0, 0, width, height), quality, baos)
        return if (ok) baos.toByteArray() else null
    }

    private fun encodeDepthImage16(
        depthImage: Image,
        foxTime: eu.w0x7ce.nodedeck.core.model.FoxgloveTime,
    ): DepthImageMsg? {
        val plane = depthImage.planes.firstOrNull() ?: return null
        val width = depthImage.width
        val height = depthImage.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val src = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

        val packed = ByteArray(width * height * 2)
        var outIdx = 0
        var minMm = Int.MAX_VALUE
        var maxMm = 0

        for (y in 0 until height) {
            val rowOffset = y * rowStride
            for (x in 0 until width) {
                val byteOffset = rowOffset + x * pixelStride
                if (byteOffset + 1 < src.limit()) {
                    val sample = src.getShort(byteOffset).toInt() and 0xFFFF
                    if (sample > 0) {
                        if (sample < minMm) minMm = sample
                        if (sample > maxMm) maxMm = sample
                    }
                    packed[outIdx++] = (sample and 0xFF).toByte()
                    packed[outIdx++] = ((sample ushr 8) and 0xFF).toByte()
                } else {
                    packed[outIdx++] = 0
                    packed[outIdx++] = 0
                }
            }
        }

        lastDepthBytes = packed
        lastDepthW = width
        lastDepthH = height
        return DepthImageMsg(
            timestamp = foxTime,
            frame_id = "camera_optical",
            width = width,
            height = height,
            encoding = "16UC1",
            data_base64 = Base64.encodeToString(packed, Base64.NO_WRAP),
            min_mm = if (minMm == Int.MAX_VALUE) 0 else minMm,
            max_mm = maxMm,
        )
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * Minimal 1x1 offscreen EGL14 context + external OES texture so ARCore `Session.update()`
     * runs smoothly inside a background `LifecycleService` without requiring an active GLSurfaceView.
     */
    private class HeadlessEglContext private constructor(
        private val display: EGLDisplay,
        private val context: EGLContext,
        private val surface: EGLSurface,
        val oesTextureId: Int,
    ) {
        fun release() {
            val tex = intArrayOf(oesTextureId)
            GLES20.glDeleteTextures(1, tex, 0)
            EGL14.eglMakeCurrent(
                display,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }

        companion object {
            fun create(): HeadlessEglContext {
                val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                check(display != EGL14.EGL_NO_DISPLAY) { "Failed to obtain EGL display" }

                val version = IntArray(2)
                check(EGL14.eglInitialize(display, version, 0, version, 1)) {
                    "Failed to initialize EGL"
                }

                val configAttribs = intArrayOf(
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RED_SIZE, 8,
                    EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8,
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<EGLConfig>(1)
                val numConfigs = IntArray(1)
                check(
                    EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                        numConfigs[0] > 0 &&
                        configs[0] != null,
                ) { "No matching EGL config" }

                val contextAttribs = intArrayOf(
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE,
                )
                val eglContext = EGL14.eglCreateContext(
                    display,
                    configs[0],
                    EGL14.EGL_NO_CONTEXT,
                    contextAttribs,
                    0,
                )
                check(eglContext != null && eglContext != EGL14.EGL_NO_CONTEXT) {
                    "Failed to create EGL context"
                }

                val pbufferAttribs = intArrayOf(
                    EGL14.EGL_WIDTH, 1,
                    EGL14.EGL_HEIGHT, 1,
                    EGL14.EGL_NONE,
                )
                val surface = EGL14.eglCreatePbufferSurface(display, configs[0], pbufferAttribs, 0)
                check(surface != null && surface != EGL14.EGL_NO_SURFACE) {
                    "Failed to create EGL pbuffer surface"
                }

                check(EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                    "Failed to make EGL context current"
                }

                val textures = IntArray(1)
                GLES20.glGenTextures(1, textures, 0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER,
                    GLES20.GL_NEAREST,
                )
                GLES20.glTexParameteri(
                    GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER,
                    GLES20.GL_NEAREST,
                )

                return HeadlessEglContext(display, eglContext, surface, textures[0])
            }
        }
    }

    companion object {
        private const val JPEG_QUALITY = 70
        private const val MAX_CLOUD_POINTS = 512
        private const val RGB_MIN_INTERVAL_NS = 100_000_000L // ~10 Hz
        private const val DEPTH_MIN_INTERVAL_NS = 200_000_000L // ~5 Hz
        private const val CLOUD_MIN_INTERVAL_NS = 200_000_000L // ~5 Hz
        private const val CAMERA_INFO_MIN_INTERVAL_NS = 200_000_000L // ~5 Hz
        private const val CLOCK_RECAL_INTERVAL_NS = 5_000_000_000L // 5 s
        private const val AI_MIN_INTERVAL_NS = 120_000_000L // ~8 Hz edge AI inference
    }
}
