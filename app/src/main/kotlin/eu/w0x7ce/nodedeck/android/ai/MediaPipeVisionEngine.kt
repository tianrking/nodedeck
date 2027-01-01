package eu.w0x7ce.nodedeck.android.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import eu.w0x7ce.nodedeck.core.model.Keypoint3D
import eu.w0x7ce.nodedeck.core.model.KeypointsMsg
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Google MediaPipe Tasks Vision engine supporting user-imported `.task` models for:
 * - PoseLandmarker (17/33-point human skeleton -> `/vision/keypoints`, `kind = "pose_17"`)
 * - HandLandmarker (21-point hand skeleton + gesture classifier -> `kind = "hand_21"`)
 */
class MediaPipeVisionEngine(private val context: Context) {
    companion object {
        private const val TAG = "MediaPipeVisionEngine"
        private val COCO_17_INDICES = intArrayOf(
            0, 2, 5, 7, 8, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28,
        )
        private val COCO_17_NAMES = arrayOf(
            "nose", "left_eye", "right_eye", "left_ear", "right_ear",
            "left_shoulder", "right_shoulder", "left_elbow", "right_elbow",
            "left_wrist", "right_wrist", "left_hip", "right_hip",
            "left_knee", "right_knee", "left_ankle", "right_ankle",
        )
    }

    private val lock = Any()
    private var poseLandmarker: PoseLandmarker? = null
    private var handLandmarker: HandLandmarker? = null

    private val _statusText = MutableStateFlow("No .task model loaded")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    @Volatile var isPoseReady: Boolean = false
        private set
    @Volatile var isHandReady: Boolean = false
        private set

    fun loadPoseModel(modelFile: File): Boolean = synchronized(lock) {
        closePose()
        if (!modelFile.exists() || modelFile.length() == 0L) {
            _statusText.value = "Pose model not found"
            return false
        }
        return try {
            val opts = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(modelFile.absolutePath).build())
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(1)
                .build()
            poseLandmarker = PoseLandmarker.createFromOptions(context, opts)
            isPoseReady = true
            updateStatus()
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load MediaPipe Pose model", t)
            _statusText.value = "Pose error: ${t.message?.take(48)}"
            false
        }
    }

    fun loadHandModel(modelFile: File): Boolean = synchronized(lock) {
        closeHand()
        if (!modelFile.exists() || modelFile.length() == 0L) {
            _statusText.value = "Hand model not found"
            return false
        }
        return try {
            val opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(modelFile.absolutePath).build())
                .setRunningMode(RunningMode.IMAGE)
                .setNumHands(1)
                .build()
            handLandmarker = HandLandmarker.createFromOptions(context, opts)
            isHandReady = true
            updateStatus()
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load MediaPipe Hand model", t)
            _statusText.value = "Hand error: ${t.message?.take(48)}"
            false
        }
    }

    fun detectPose(bitmap: Bitmap, timestampNs: Long): KeypointsMsg? = synchronized(lock) {
        val landmarker = poseLandmarker ?: return null
        val t0 = SystemClock.elapsedRealtimeNanos()
        return try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            val result = landmarker.detect(mpImage)
            val landmarks = result.landmarks().firstOrNull() ?: return null
            val kps = COCO_17_INDICES.mapIndexed { outIdx, srcIdx ->
                val lm = landmarks.getOrNull(srcIdx)
                if (lm != null) {
                    Keypoint3D(
                        index = outIdx,
                        name = COCO_17_NAMES[outIdx],
                        x = lm.x(),
                        y = lm.y(),
                        z = lm.z(),
                        visibility = lm.visibility().orElse(1f),
                    )
                } else {
                    Keypoint3D(index = outIdx, name = COCO_17_NAMES[outIdx], x = 0f, y = 0f, visibility = 0f)
                }
            }
            val inferMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            KeypointsMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(timestampNs),
                frame_id = "camera_optical",
                kind = "pose_17",
                gesture = "NONE",
                infer_ms = inferMs,
                keypoints = kps,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "MediaPipe Pose error: ${t.message}")
            null
        }
    }

    fun detectHand(bitmap: Bitmap, timestampNs: Long): KeypointsMsg? = synchronized(lock) {
        val landmarker = handLandmarker ?: return null
        val t0 = SystemClock.elapsedRealtimeNanos()
        return try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            val result = landmarker.detect(mpImage)
            val landmarks = result.landmarks().firstOrNull() ?: return null
            val kps = landmarks.mapIndexed { idx, lm ->
                Keypoint3D(
                    index = idx,
                    name = "hand_$idx",
                    x = lm.x(),
                    y = lm.y(),
                    z = lm.z(),
                    visibility = 1f,
                )
            }
            val gesture = classifyHandGesture(kps)
            val inferMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            KeypointsMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(timestampNs),
                frame_id = "camera_optical",
                kind = "hand_21",
                gesture = gesture,
                infer_ms = inferMs,
                keypoints = kps,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "MediaPipe Hand error: ${t.message}")
            null
        }
    }

    private fun classifyHandGesture(kps: List<Keypoint3D>): String {
        if (kps.size < 21) return "NONE"
        fun isExtended(tip: Int, pip: Int): Boolean = kps[tip].y < kps[pip].y
        val index = isExtended(8, 6)
        val middle = isExtended(12, 10)
        val ring = isExtended(16, 14)
        val pinky = isExtended(20, 18)
        return when {
            index && middle && ring && pinky -> "STOP"
            index && !middle && !ring && !pinky -> "FORWARD"
            index && middle && !ring && !pinky -> "FOLLOW"
            else -> "NONE"
        }
    }

    fun close() = synchronized(lock) {
        closePose()
        closeHand()
        updateStatus()
    }

    private fun closePose() {
        isPoseReady = false
        runCatching { poseLandmarker?.close() }
        poseLandmarker = null
    }

    private fun closeHand() {
        isHandReady = false
        runCatching { handLandmarker?.close() }
        handLandmarker = null
    }

    private fun updateStatus() {
        _statusText.value = when {
            isPoseReady && isHandReady -> "Pose + Hand Ready"
            isPoseReady -> "Pose Ready"
            isHandReady -> "Hand Ready"
            else -> "No .task model loaded"
        }
    }
}
