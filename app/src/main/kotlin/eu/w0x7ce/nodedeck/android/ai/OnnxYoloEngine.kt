package eu.w0x7ce.nodedeck.android.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import eu.w0x7ce.nodedeck.ai.SimpleIouTracker
import eu.w0x7ce.nodedeck.ai.YoloPostProcessor
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * On-device ONNX Runtime Mobile engine for YOLO11n / YOLOv8n / custom `.onnx` detection models.
 * Handles letterboxing, NCHW Float32 normalization, NNAPI/XNNPACK session setup,
 * NMS via `YoloPostProcessor`, and persistent multi-object tracking via `SimpleIouTracker`.
 */
class OnnxYoloEngine(
    private val inputSize: Int = 640,
    @Volatile var confThreshold: Float = 0.30f,
    @Volatile var iouThreshold: Float = 0.45f,
    @Volatile var labels: List<String> = YoloPostProcessor.COCO_LABELS,
) {
    companion object {
        private const val TAG = "OnnxYoloEngine"
    }

    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "images"
    private val tracker = SimpleIouTracker()

    private val _statusText = MutableStateFlow("No .onnx model loaded")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _loadedModelName = MutableStateFlow<String?>(null)
    val loadedModelName: StateFlow<String?> = _loadedModelName.asStateFlow()

    @Volatile var isModelLoaded: Boolean = false
        private set

    fun loadModel(modelFile: File, useNnapi: Boolean = false): Boolean = synchronized(lock) {
        closeInternal()
        if (!modelFile.exists() || modelFile.length() == 0L) {
            _statusText.value = "Model file not found"
            return false
        }
        return try {
            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                if (useNnapi) {
                    runCatching { addNnapi() }
                }
            }
            val ortSession = ortEnv.createSession(modelFile.absolutePath, opts)
            env = ortEnv
            session = ortSession
            inputName = ortSession.inputNames.firstOrNull() ?: "images"
            tracker.reset()
            isModelLoaded = true
            _loadedModelName.value = modelFile.name
            _statusText.value = "Ready: ${modelFile.name}"
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load ONNX model ${modelFile.name}", t)
            _statusText.value = "Load error: ${t.message?.take(48)}"
            closeInternal()
            false
        }
    }

    fun detect(bitmap: Bitmap, timestampNs: Long): DetectionsMsg? = synchronized(lock) {
        val ortEnv = env ?: return null
        val ortSession = session ?: return null

        val t0 = SystemClock.elapsedRealtimeNanos()
        val srcW = bitmap.width
        val srcH = bitmap.height
        val lb = YoloPostProcessor.LetterboxInfo.compute(srcW, srcH, inputSize, inputSize)

        val canvasBitmap = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val dstW = (srcW * lb.scale).roundToInt()
        val dstH = (srcH * lb.scale).roundToInt()
        val dstLeft = lb.padX.roundToInt()
        val dstTop = lb.padY.roundToInt()
        canvas.drawBitmap(bitmap, null, Rect(dstLeft, dstTop, dstLeft + dstW, dstTop + dstH), null)

        val pixels = IntArray(inputSize * inputSize)
        canvasBitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        canvasBitmap.recycle()

        val planeSize = inputSize * inputSize
        val floatData = FloatArray(3 * planeSize)
        val inv255 = 1f / 255f
        for (i in 0 until planeSize) {
            val p = pixels[i]
            floatData[i] = ((p shr 16) and 0xFF) * inv255
            floatData[planeSize + i] = ((p shr 8) and 0xFF) * inv255
            floatData[planeSize * 2 + i] = (p and 0xFF) * inv255
        }

        val shape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        return try {
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatData), shape).use { inputTensor ->
                ortSession.run(mapOf(inputName to inputTensor)).use { outputs ->
                    val outTensor = outputs.get(0) as? OnnxTensor ?: return null
                    val outShape = outTensor.info.shape
                    val fb = outTensor.floatBuffer
                    val raw = FloatArray(fb.remaining())
                    fb.get(raw)

                    val dim1: Int
                    val dim2: Int
                    if (outShape.size == 3) {
                        dim1 = outShape[1].toInt()
                        dim2 = outShape[2].toInt()
                    } else if (outShape.size == 2) {
                        dim1 = outShape[0].toInt()
                        dim2 = outShape[1].toInt()
                    } else {
                        return null
                    }

                    val rawDets = YoloPostProcessor.decode(
                        output = raw,
                        dim1 = dim1,
                        dim2 = dim2,
                        labels = labels,
                        confThreshold = confThreshold,
                        iouThreshold = iouThreshold,
                        letterbox = lb,
                    )
                    val tracked = tracker.update(rawDets)
                    val inferMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
                    DetectionsMsg(
                        timestamp = TimeSyncClock.toFoxgloveTime(timestampNs),
                        frame_id = "camera_optical",
                        infer_ms = inferMs,
                        detections = tracked,
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ONNX inference error: ${t.message}")
            null
        }
    }

    fun close() = synchronized(lock) {
        closeInternal()
    }

    private fun closeInternal() {
        isModelLoaded = false
        _loadedModelName.value = null
        runCatching { session?.close() }
        session = null
        env = null
    }
}
