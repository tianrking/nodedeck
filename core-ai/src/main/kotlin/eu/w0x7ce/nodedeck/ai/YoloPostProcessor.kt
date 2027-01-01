package eu.w0x7ce.nodedeck.ai

import eu.w0x7ce.nodedeck.core.model.Detection2D
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin YOLO11 / YOLOv8 tensor decoder, per-class NMS, and multi-object IoU tracker.
 * Supports both transposed `[1, 4+C, N]` (default Ultralytics YOLO11/v8 ONNX export)
 * and `[1, N, 4+C]` layouts, with letterbox coordinate unmapping back to source image pixels.
 */
object YoloPostProcessor {
    val COCO_LABELS: List<String> = listOf(
        "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
        "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
        "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
        "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
        "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
        "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
        "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard", "cell phone",
        "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase", "scissors", "teddy bear",
        "hair drier", "toothbrush",
    )

    data class LetterboxInfo(
        val inputW: Int,
        val inputH: Int,
        val srcW: Int,
        val srcH: Int,
        val scale: Float,
        val padX: Float,
        val padY: Float,
    ) {
        companion object {
            fun compute(srcW: Int, srcH: Int, inputW: Int, inputH: Int): LetterboxInfo {
                val scale = min(inputW.toFloat() / srcW.coerceAtLeast(1), inputH.toFloat() / srcH.coerceAtLeast(1))
                val newW = srcW * scale
                val newH = srcH * scale
                return LetterboxInfo(
                    inputW = inputW,
                    inputH = inputH,
                    srcW = srcW,
                    srcH = srcH,
                    scale = scale,
                    padX = (inputW - newW) * 0.5f,
                    padY = (inputH - newH) * 0.5f,
                )
            }
        }
    }

    /**
     * Decodes flat YOLO output tensor data into NMS-filtered `Detection2D` boxes in source image pixels.
     *
     * @param output Flattened float array of shape `[1, dim1, dim2]` (or `[dim1, dim2]`).
     * @param dim1 First matrix dimension after batch.
     * @param dim2 Second matrix dimension after batch.
     * @param labels Class label list (defaults to COCO-80).
     * @param confThreshold Minimum class score.
     * @param iouThreshold NMS IoU suppression threshold.
     * @param letterbox Optional letterbox transform to map model input coords back to source image coords.
     * @param maxDetections Maximum returned detections after NMS.
     */
    fun decode(
        output: FloatArray,
        dim1: Int,
        dim2: Int,
        labels: List<String> = COCO_LABELS,
        confThreshold: Float = 0.25f,
        iouThreshold: Float = 0.45f,
        letterbox: LetterboxInfo? = null,
        maxDetections: Int = 100,
    ): List<Detection2D> {
        if (dim1 <= 0 || dim2 <= 0 || output.size < dim1 * dim2) return emptyList()

        // Ultralytics YOLO11/v8 exports [1, 4+C, N]. Match exact attr count when known (handles small test tensors too).
        val expectedAttrs = 4 + labels.size
        val transposed = when {
            dim1 == expectedAttrs && dim2 != expectedAttrs -> true
            dim2 == expectedAttrs && dim1 != expectedAttrs -> false
            else -> dim1 <= dim2
        }
        val numAttrs = if (transposed) dim1 else dim2
        val numBoxes = if (transposed) dim2 else dim1
        val numClasses = numAttrs - 4
        if (numClasses <= 0) return emptyList()

        val candidates = ArrayList<Detection2D>()

        fun getAttr(boxIdx: Int, attrIdx: Int): Float =
            if (transposed) output[attrIdx * numBoxes + boxIdx] else output[boxIdx * numAttrs + attrIdx]

        for (i in 0 until numBoxes) {
            var bestClass = -1
            var bestScore = confThreshold
            for (c in 0 until numClasses) {
                val score = getAttr(i, 4 + c)
                if (score > bestScore) {
                    bestScore = score
                    bestClass = c
                }
            }
            if (bestClass < 0) continue

            var cx = getAttr(i, 0)
            var cy = getAttr(i, 1)
            var w = getAttr(i, 2)
            var h = getAttr(i, 3)

            if (w <= 0f || h <= 0f) continue

            if (letterbox != null && letterbox.scale > 1e-6f) {
                // Handle normalized [0..1] outputs cleanly too
                val isNormalized = cx <= 1.5f && cy <= 1.5f && w <= 1.5f && h <= 1.5f
                if (isNormalized) {
                    cx *= letterbox.inputW
                    cy *= letterbox.inputH
                    w *= letterbox.inputW
                    h *= letterbox.inputH
                }
                cx = ((cx - letterbox.padX) / letterbox.scale).coerceIn(0f, letterbox.srcW.toFloat())
                cy = ((cy - letterbox.padY) / letterbox.scale).coerceIn(0f, letterbox.srcH.toFloat())
                w = (w / letterbox.scale).coerceIn(1f, letterbox.srcW.toFloat())
                h = (h / letterbox.scale).coerceIn(1f, letterbox.srcH.toFloat())
            }

            candidates.add(
                Detection2D(
                    cx = cx,
                    cy = cy,
                    w = w,
                    h = h,
                    class_id = bestClass,
                    label = labels.getOrElse(bestClass) { "cls_$bestClass" },
                    score = bestScore,
                    track_id = -1,
                ),
            )
        }

        return nms(candidates, iouThreshold = iouThreshold, maxDetections = maxDetections)
    }

    /** Per-class greedy Non-Maximum Suppression. */
    fun nms(
        detections: List<Detection2D>,
        iouThreshold: Float = 0.45f,
        maxDetections: Int = 100,
    ): List<Detection2D> {
        if (detections.isEmpty()) return emptyList()
        val sorted = detections.sortedByDescending { it.score }
        val kept = ArrayList<Detection2D>(min(sorted.size, maxDetections))
        val suppressed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            if (kept.size >= maxDetections) break

            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                val b = sorted[j]
                if (a.class_id == b.class_id && iou(a, b) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    fun iou(a: Detection2D, b: Detection2D): Float {
        val ax1 = a.cx - a.w * 0.5f
        val ay1 = a.cy - a.h * 0.5f
        val ax2 = a.cx + a.w * 0.5f
        val ay2 = a.cy + a.h * 0.5f

        val bx1 = b.cx - b.w * 0.5f
        val by1 = b.cy - b.h * 0.5f
        val bx2 = b.cx + b.w * 0.5f
        val by2 = b.cy + b.h * 0.5f

        val interW = max(0f, min(ax2, bx2) - max(ax1, bx1))
        val interH = max(0f, min(ay2, by2) - max(ay1, by1))
        val interArea = interW * interH
        if (interArea <= 0f) return 0f

        val unionArea = (a.w * a.h) + (b.w * b.h) - interArea
        return if (unionArea > 1e-6f) interArea / unionArea else 0f
    }
}

/**
 * Lightweight greedy IoU multi-object tracker assigning persistent `track_id` values across frames.
 */
class SimpleIouTracker(
    private val minIou: Float = 0.25f,
    private val maxMissedFrames: Int = 10,
) {
    private data class Track(
        val id: Int,
        var lastBox: Detection2D,
        var missed: Int = 0,
    )

    private val tracks = ArrayList<Track>()
    private var nextId = 1

    @Synchronized
    fun update(detections: List<Detection2D>): List<Detection2D> {
        if (detections.isEmpty()) {
            val it = tracks.iterator()
            while (it.hasNext()) {
                val t = it.next()
                t.missed++
                if (t.missed > maxMissedFrames) it.remove()
            }
            return emptyList()
        }

        // Build all valid (trackIdx, detIdx, iou) pairs of the same class sorted descending by IoU
        data class Match(val trackIdx: Int, val detIdx: Int, val iou: Float)
        val candidates = ArrayList<Match>()
        for (ti in tracks.indices) {
            val t = tracks[ti]
            for (di in detections.indices) {
                val d = detections[di]
                if (t.lastBox.class_id == d.class_id) {
                    val v = YoloPostProcessor.iou(t.lastBox, d)
                    if (v >= minIou) candidates.add(Match(ti, di, v))
                }
            }
        }
        candidates.sortByDescending { it.iou }

        val matchedTrack = BooleanArray(tracks.size)
        val matchedDet = BooleanArray(detections.size)
        val output = arrayOfNulls<Detection2D>(detections.size)

        for (m in candidates) {
            if (matchedTrack[m.trackIdx] || matchedDet[m.detIdx]) continue
            matchedTrack[m.trackIdx] = true
            matchedDet[m.detIdx] = true
            val track = tracks[m.trackIdx]
            val det = detections[m.detIdx].copy(track_id = track.id)
            track.lastBox = det
            track.missed = 0
            output[m.detIdx] = det
        }

        // Spawn new tracks for unmatched detections
        for (di in detections.indices) {
            if (!matchedDet[di]) {
                val id = nextId++
                val det = detections[di].copy(track_id = id)
                tracks.add(Track(id = id, lastBox = det, missed = 0))
                output[di] = det
            }
        }

        // Age unmatched existing tracks (only those from before spawn)
        for (ti in matchedTrack.indices.reversed()) {
            if (!matchedTrack[ti]) {
                val t = tracks[ti]
                t.missed++
                if (t.missed > maxMissedFrames) {
                    tracks.removeAt(ti)
                }
            }
        }

        return output.mapNotNull { it }
    }

    @Synchronized
    fun reset() {
        tracks.clear()
        nextId = 1
    }
}
