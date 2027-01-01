package eu.w0x7ce.nodedeck.android.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import eu.w0x7ce.nodedeck.core.model.ArucoMarkersMsg
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.KeypointsMsg
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Renders live robotics perception overlays (YOLO bboxes + 3D depths, MediaPipe Pose/Hand skeletons,
 * ArUco marker quads + IDs, and HUD status bar) onto a mutable Bitmap copy for dual raw+annotated
 * JPEG/H.264 streaming.
 */
object AnnotatedFrameRenderer {
    private val POSE_17_EDGES = arrayOf(
        0 to 1, 0 to 2, 1 to 3, 2 to 4,
        5 to 6, 5 to 7, 7 to 9, 6 to 8, 8 to 10,
        5 to 11, 6 to 12, 11 to 12,
        11 to 13, 13 to 15, 12 to 14, 14 to 16,
    )

    private val HAND_21_EDGES = arrayOf(
        0 to 1, 1 to 2, 2 to 3, 3 to 4,
        0 to 5, 5 to 6, 6 to 7, 7 to 8,
        5 to 9, 9 to 10, 10 to 11, 11 to 12,
        9 to 13, 13 to 14, 14 to 15, 15 to 16,
        13 to 17, 17 to 18, 18 to 19, 19 to 20, 0 to 17,
    )

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(205, 0, 20, 28)
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        textSize = 18f
        isFakeBoldText = true
    }

    private val arucoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val arucoTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        textSize = 18f
        isFakeBoldText = true
    }

    private val skeletonLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val skeletonDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(179, 136, 255)
        style = Paint.Style.FILL
    }

    private val hudBgPaint = Paint().apply {
        color = Color.argb(165, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(230, 237, 243)
        textSize = 16f
        isFakeBoldText = true
    }

    fun render(
        source: Bitmap,
        detections: DetectionsMsg? = null,
        objects3D: Objects3DMsg? = null,
        keypoints: KeypointsMsg? = null,
        aruco: ArucoMarkersMsg? = null,
        hudLine: String = "NodeDeck AI",
        estopActive: Boolean = false,
    ): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()

        // 1. Draw YOLO bounding boxes + optional 3D depth distance
        detections?.detections?.forEach { d ->
            val left = (d.cx - d.w * 0.5f).coerceIn(0f, w)
            val top = (d.cy - d.h * 0.5f).coerceIn(0f, h)
            val right = (d.cx + d.w * 0.5f).coerceIn(left + 1f, w)
            val bottom = (d.cy + d.h * 0.5f).coerceIn(top + 1f, h)
            canvas.drawRoundRect(RectF(left, top, right, bottom), 6f, 6f, boxPaint)

            val obj3d = objects3D?.objects?.firstOrNull {
                (d.track_id > 0 && it.track_id == d.track_id) ||
                    (it.label == d.label && kotlin.math.abs(it.score - d.score) < 0.01f)
            }
            val distSuffix = obj3d?.let { String.format(Locale.US, " %.2fm", it.depth_m) } ?: ""
            val tag = buildString {
                if (d.track_id > 0) append("#${d.track_id} ")
                append(d.label)
                append(String.format(Locale.US, " %.0f%%", d.score * 100f))
                append(distSuffix)
            }
            val tw = labelTextPaint.measureText(tag)
            val bgTop = (top - 24f).coerceAtLeast(0f)
            canvas.drawRect(left, bgTop, left + tw + 12f, bgTop + 22f, labelBgPaint)
            canvas.drawText(tag, left + 6f, bgTop + 17f, labelTextPaint)
        }

        // 2. Draw MediaPipe Pose (17-pt) / Hand (21-pt) skeletons
        if (keypoints != null && keypoints.keypoints.isNotEmpty()) {
            val kps = keypoints.keypoints
            val edges = if (keypoints.kind == "hand_21") HAND_21_EDGES else POSE_17_EDGES
            for ((aIdx, bIdx) in edges) {
                val a = kps.getOrNull(aIdx) ?: continue
                val b = kps.getOrNull(bIdx) ?: continue
                if (a.visibility < 0.2f || b.visibility < 0.2f) continue
                canvas.drawLine(a.x * w, a.y * h, b.x * w, b.y * h, skeletonLinePaint)
            }
            for (kp in kps) {
                if (kp.visibility < 0.2f) continue
                canvas.drawCircle(kp.x * w, kp.y * h, 4.5f, skeletonDotPaint)
            }
            if (keypoints.gesture != "NONE" && keypoints.gesture.isNotBlank()) {
                val gTag = "GESTURE: ${keypoints.gesture}"
                val gw = labelTextPaint.measureText(gTag)
                canvas.drawRect(8f, 34f, 20f + gw, 60f, labelBgPaint)
                canvas.drawText(gTag, 14f, 52f, labelTextPaint)
            }
        }

        // 3. Draw ArUco quads + marker IDs + distance
        aruco?.markers?.forEach { m ->
            if (m.corners_px.size >= 8) {
                for (i in 0 until 4) {
                    val j = (i + 1) % 4
                    canvas.drawLine(
                        m.corners_px[i * 2], m.corners_px[i * 2 + 1],
                        m.corners_px[j * 2], m.corners_px[j * 2 + 1],
                        arucoPaint,
                    )
                }
                val text = String.format(Locale.US, "ArUco #%d (%.2fm)", m.id, m.pose_base.position.x)
                canvas.drawText(text, m.corners_px[0], (m.corners_px[1] - 8f).coerceAtLeast(18f), arucoTextPaint)
            }
        }

        // 4. Top compact HUD banner
        canvas.drawRect(0f, 0f, w, 28f, hudBgPaint)
        hudTextPaint.color = if (estopActive) Color.rgb(255, 23, 68) else Color.rgb(230, 237, 243)
        val banner = if (estopActive) "E-STOP ACTIVE | $hudLine" else hudLine
        canvas.drawText(banner, 10f, 20f, hudTextPaint)

        return out
    }

    fun bitmapToJpeg(bitmap: Bitmap, quality: Int = 72): ByteArray {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), baos)
        return baos.toByteArray()
    }

    /** Converts ARGB_8888 Bitmap directly to NV21 for hardware MediaCodec H.264 encoding. */
    fun bitmapToNv21(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val argb = IntArray(w * h)
        bitmap.getPixels(argb, 0, w, 0, 0, w, h)
        val nv21 = ByteArray(w * h * 3 / 2)
        var yIndex = 0
        var uvIndex = w * h
        for (j in 0 until h) {
            for (i in 0 until w) {
                val c = argb[j * w + i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                nv21[yIndex++] = y.coerceIn(0, 255).toByte()

                if (j % 2 == 0 && i % 2 == 0 && uvIndex + 1 < nv21.size) {
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    nv21[uvIndex++] = v.coerceIn(0, 255).toByte()
                    nv21[uvIndex++] = u.coerceIn(0, 255).toByte()
                }
            }
        }
        return nv21
    }
}
