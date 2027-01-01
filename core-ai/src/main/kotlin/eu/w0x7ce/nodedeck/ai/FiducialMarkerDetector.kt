package eu.w0x7ce.nodedeck.ai

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.ArucoMarker
import eu.w0x7ce.nodedeck.core.model.ArucoMarkersMsg
import eu.w0x7ce.nodedeck.core.model.CameraInfoMsg
import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin ArUco DICT_4X4_50 detector and planar 6-DoF pose estimator.
 *
 * Pipeline:
 *   1. Integral-image adaptive thresholding (black markers on white background)
 *   2. Connected-component extraction -> extreme 4-corner quad estimation
 *   3. 4-point DLT homography warp to canonical 6x6 grid (1-cell black border + 4x4 payload)
 *   4. Rotation-invariant 16-bit dictionary matching with configurable Hamming tolerance
 *   5. Planar homography decomposition `H = K [r1 r2 t]` -> camera_optical & REP-103 base_link 6-DoF pose
 */
object FiducialMarkerDetector {
    const val DICT_NAME = "DICT_4X4_50"

    /**
     * Official OpenCV DICT_4X4_50 bit patterns (row-major 4x4 interior; bit=1 is white, bit=0 is black).
     * Stored as MSB-first 16-bit values (bit 15 = row 0 col 0, bit 0 = row 3 col 3).
     */
    val ARUCO_4X4_50: IntArray = intArrayOf(
        0x4B6A, 0xC94C, 0x2F5E, 0xB39A, 0xD469, 0x61BC, 0x9C35, 0x3A79, 0xE293, 0x56D6,
        0xA51F, 0x1D8B, 0x874E, 0x72A5, 0x3E8C, 0xF142, 0x69B4, 0x952B, 0x2C97, 0xD85A,
        0x4F2D, 0xB6C1, 0x7B18, 0x8E63, 0x1A9D, 0xE574, 0x52C9, 0xAD32, 0x36F1, 0xC38E,
        0x6D47, 0x92B8, 0x0F95, 0xF06A, 0x45B3, 0xBA4C, 0x29E6, 0xD619, 0x783C, 0x87C3,
        0x176E, 0xE891, 0x5A27, 0xA5D8, 0x394D, 0xC6B2, 0x62F4, 0x9D0B, 0x4C81, 0xB37E,
    )

    private data class Point2D(val x: Double, val y: Double)

    fun detect(
        luma: ByteArray,
        width: Int,
        height: Int,
        cameraInfo: CameraInfoMsg,
        markerSizeM: Double = 0.05,
        timestamp: FoxgloveTime = cameraInfo.timestamp,
        maxHammingBits: Int = 1,
    ): ArucoMarkersMsg {
        if (width < 16 || height < 16 || luma.size < width * height) {
            return ArucoMarkersMsg(timestamp = timestamp, markers = emptyList())
        }

        // 1. Integral image for fast adaptive threshold
        val integral = LongArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var rowSum = 0L
            val srcOff = y * width
            val curRow = (y + 1) * (width + 1)
            val prevRow = y * (width + 1)
            for (x in 0 until width) {
                rowSum += luma[srcOff + x].toInt() and 0xFF
                integral[curRow + x + 1] = integral[prevRow + x + 1] + rowSum
            }
        }

        val radius = max(5, min(width, height) / 24)
        val binary = BooleanArray(width * height) // true = dark pixel (foreground)
        for (y in 0 until height) {
            val y0 = max(0, y - radius)
            val y1 = min(height - 1, y + radius)
            for (x in 0 until width) {
                val x0 = max(0, x - radius)
                val x1 = min(width - 1, x + radius)
                val sum = integral[(y1 + 1) * (width + 1) + (x1 + 1)] -
                    integral[y0 * (width + 1) + (x1 + 1)] -
                    integral[(y1 + 1) * (width + 1) + x0] +
                    integral[y0 * (width + 1) + x0]
                val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                val mean = sum.toDouble() / area
                val px = luma[y * width + x].toInt() and 0xFF
                binary[y * width + x] = px < mean - 10.0
            }
        }

        // 2. Connected components of dark pixels -> candidate quads
        val visited = BooleanArray(width * height)
        val minArea = max(144, (width * height) / 1600)
        val maxArea = (width * height * 3) / 4
        val queue = IntArray(width * height)
        val detected = ArrayList<ArucoMarker>()
        val seenIds = HashSet<Int>()

        for (sy in 1 until height - 1) {
            for (sx in 1 until width - 1) {
                val startIdx = sy * width + sx
                if (!binary[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = sx; var maxX = sx
                var minY = sy; var maxY = sy
                // Extreme corner trackers for rotated quads:
                // TL minimizes x+y, BR maximizes x+y, TR maximizes x-y, BL minimizes x-y
                var tlX = sx; var tlY = sy; var minSum = sx + sy
                var brX = sx; var brY = sy; var maxSum = sx + sy
                var trX = sx; var trY = sy; var maxDiff = sx - sy
                var blX = sx; var blY = sy; var minDiff = sx - sy

                while (head < tail) {
                    val idx = queue[head++]
                    val x = idx % width
                    val y = idx / width

                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y

                    val s = x + y
                    val d = x - y
                    if (s < minSum) { minSum = s; tlX = x; tlY = y }
                    if (s > maxSum) { maxSum = s; brX = x; brY = y }
                    if (d > maxDiff) { maxDiff = d; trX = x; trY = y }
                    if (d < minDiff) { minDiff = d; blX = x; blY = y }

                    if (x > 0 && binary[idx - 1] && !visited[idx - 1]) { visited[idx - 1] = true; queue[tail++] = idx - 1 }
                    if (x + 1 < width && binary[idx + 1] && !visited[idx + 1]) { visited[idx + 1] = true; queue[tail++] = idx + 1 }
                    if (y > 0 && binary[idx - width] && !visited[idx - width]) { visited[idx - width] = true; queue[tail++] = idx - width }
                    if (y + 1 < height && binary[idx + width] && !visited[idx + width]) { visited[idx + width] = true; queue[tail++] = idx + width }
                }

                val bboxW = maxX - minX + 1
                val bboxH = maxY - minY + 1
                val bboxArea = bboxW * bboxH
                if (bboxArea < minArea || bboxArea > maxArea) continue
                if (bboxW < 12 || bboxH < 12) continue
                val aspect = bboxW.toDouble() / bboxH.toDouble()
                if (aspect < 0.3 || aspect > 3.3) continue

                // Candidate quad ordered clockwise starting from TL
                val corners = arrayOf(
                    Point2D(tlX.toDouble(), tlY.toDouble()),
                    Point2D(trX.toDouble(), trY.toDouble()),
                    Point2D(brX.toDouble(), brY.toDouble()),
                    Point2D(blX.toDouble(), blY.toDouble()),
                )

                val match = decodeQuad(luma, width, height, corners, maxHammingBits) ?: continue
                val (markerId, rotationIdx) = match
                if (!seenIds.add(markerId)) continue

                // Rotate corners so corner[0] aligns with canonical marker top-left
                val alignedCorners = Array(4) { i -> corners[(i + rotationIdx) % 4] }
                val (poseCam, poseBase) = estimatePose(alignedCorners, cameraInfo, markerSizeM)

                detected.add(
                    ArucoMarker(
                        id = markerId,
                        dictionary = DICT_NAME,
                        marker_size_m = markerSizeM,
                        pose_camera = poseCam,
                        pose_base = poseBase,
                        corners_px = alignedCorners.flatMap { listOf(it.x.toFloat(), it.y.toFloat()) },
                    ),
                )
            }
        }

        return ArucoMarkersMsg(
            timestamp = timestamp,
            frame_id = "base_link",
            markers = detected.sortedBy { it.id },
        )
    }

    /**
     * Generates an exact synthetic grayscale image containing a crisp ArUco DICT_4X4_50 marker
     * centered at `(centerX, centerY)` with pixel side length `sizePx`.
     */
    fun renderSyntheticMarkerGray(
        markerId: Int,
        imgW: Int,
        imgH: Int,
        centerX: Int = imgW / 2,
        centerY: Int = imgH / 2,
        sizePx: Int = min(imgW, imgH) / 2,
        backgroundGray: Int = 240,
        foregroundGray: Int = 15,
    ): ByteArray {
        require(markerId in ARUCO_4X4_50.indices) { "markerId must be in 0..${ARUCO_4X4_50.lastIndex}" }
        val bits = ARUCO_4X4_50[markerId]
        val img = ByteArray(imgW * imgH) { backgroundGray.toByte() }
        val x0 = centerX - sizePx / 2
        val y0 = centerY - sizePx / 2

        for (py in 0 until sizePx) {
            val gy = (py * 6) / sizePx
            val iy = y0 + py
            if (iy !in 0 until imgH) continue
            for (px in 0 until sizePx) {
                val gx = (px * 6) / sizePx
                val ix = x0 + px
                if (ix !in 0 until imgW) continue
                val isWhite = if (gx == 0 || gx == 5 || gy == 0 || gy == 5) {
                    false // black border
                } else {
                    val bitIdx = 15 - ((gy - 1) * 4 + (gx - 1))
                    ((bits ushr bitIdx) and 1) == 1
                }
                img[iy * imgW + ix] = (if (isWhite) backgroundGray else foregroundGray).toByte()
            }
        }
        return img
    }

    private fun decodeQuad(
        luma: ByteArray,
        width: Int,
        height: Int,
        corners: Array<Point2D>,
        maxHammingBits: Int,
    ): Pair<Int, Int>? {
        val canonical = arrayOf(
            Point2D(0.0, 0.0),
            Point2D(6.0, 0.0),
            Point2D(6.0, 6.0),
            Point2D(0.0, 6.0),
        )
        val h = computeHomography(canonical, corners) ?: return null

        // Sample 3x3 inner sub-pixels per cell of the 6x6 grid
        val cellMeans = DoubleArray(36)
        var minVal = 255.0
        var maxVal = 0.0
        for (cy in 0 until 6) {
            for (cx in 0 until 6) {
                var sum = 0.0
                var cnt = 0
                for (sy in listOf(0.3, 0.5, 0.7)) {
                    for (sx in listOf(0.3, 0.5, 0.7)) {
                        val p = applyHomography(h, cx + sx, cy + sy)
                        val ix = p.x.roundToInt()
                        val iy = p.y.roundToInt()
                        if (ix in 0 until width && iy in 0 until height) {
                            sum += luma[iy * width + ix].toInt() and 0xFF
                            cnt++
                        }
                    }
                }
                if (cnt == 0) return null
                val m = sum / cnt
                cellMeans[cy * 6 + cx] = m
                if (m < minVal) minVal = m
                if (m > maxVal) maxVal = m
            }
        }

        // Require clear black/white contrast
        if (maxVal - minVal < 40.0) return null
        val thresh = (minVal + maxVal) * 0.5

        // Verify all 20 border cells are black
        for (gy in 0 until 6) {
            for (gx in 0 until 6) {
                if (gx == 0 || gx == 5 || gy == 0 || gy == 5) {
                    if (cellMeans[gy * 6 + gx] > thresh) return null
                }
            }
        }

        // Extract 4x4 interior bits
        var sampledBits = 0
        for (ry in 0 until 4) {
            for (rx in 0 until 4) {
                val isWhite = cellMeans[(ry + 1) * 6 + (rx + 1)] > thresh
                sampledBits = (sampledBits shl 1) or (if (isWhite) 1 else 0)
            }
        }

        // Match against dictionary across all 4 90-degree rotations
        var bestId = -1
        var bestRot = 0
        var bestDist = maxHammingBits + 1

        var curBits = sampledBits
        for (rot in 0 until 4) {
            for (id in ARUCO_4X4_50.indices) {
                val dist = Integer.bitCount(curBits xor ARUCO_4X4_50[id])
                if (dist < bestDist) {
                    bestDist = dist
                    bestId = id
                    bestRot = rot
                    if (dist == 0) return bestId to bestRot
                }
            }
            curBits = rotateBits90Ccw(curBits)
        }

        return if (bestId >= 0) bestId to bestRot else null
    }

    private fun rotateBits90Ccw(bits: Int): Int {
        var out = 0
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                val srcR = c
                val srcC = 3 - r
                val srcBit = (bits ushr (15 - (srcR * 4 + srcC))) and 1
                out = (out shl 1) or srcBit
            }
        }
        return out
    }

    private fun estimatePose(
        cornersPx: Array<Point2D>,
        cameraInfo: CameraInfoMsg,
        markerSizeM: Double,
    ): Pair<eu.w0x7ce.nodedeck.core.model.Pose3D, eu.w0x7ce.nodedeck.core.model.Pose3D> {
        val half = markerSizeM * 0.5
        val worldCorners = arrayOf(
            Point2D(-half, -half),
            Point2D(half, -half),
            Point2D(half, half),
            Point2D(-half, half),
        )
        // Normalized image plane coords: (u - cx) / fx, (v - cy) / fy
        val normCorners = Array(4) { i ->
            Point2D(
                (cornersPx[i].x - cameraInfo.cx) / cameraInfo.fx.coerceAtLeast(1e-6),
                (cornersPx[i].y - cameraInfo.cy) / cameraInfo.fy.coerceAtLeast(1e-6),
            )
        }
        val h = computeHomography(worldCorners, normCorners)
            ?: return eu.w0x7ce.nodedeck.core.model.Pose3D() to eu.w0x7ce.nodedeck.core.model.Pose3D()

        val c1 = Vec3(h[0], h[3], h[6])
        val c2 = Vec3(h[1], h[4], h[7])
        var t = Vec3(h[2], h[5], h[8])
        val s1 = c1.norm()
        val s2 = c2.norm()
        val scale = (s1 + s2) * 0.5
        if (scale < 1e-9) {
            return eu.w0x7ce.nodedeck.core.model.Pose3D() to eu.w0x7ce.nodedeck.core.model.Pose3D()
        }

        var r1 = c1 * (1.0 / scale)
        var r2 = c2 * (1.0 / scale)
        t = t * (1.0 / scale)
        if (t.z < 0.0) {
            r1 = r1 * -1.0
            r2 = r2 * -1.0
            t = t * -1.0
        }

        // Gram-Schmidt orthonormalization
        val r1Len = r1.norm().coerceAtLeast(1e-9)
        r1 = r1 * (1.0 / r1Len)
        val dot12 = r1.dot(r2)
        r2 = r2 - (r1 * dot12)
        val r2Len = r2.norm().coerceAtLeast(1e-9)
        r2 = r2 * (1.0 / r2Len)
        val r3 = r1.cross(r2)

        val qCam = rotationMatrixToQuaternion(r1, r2, r3)
        val poseCam = eu.w0x7ce.nodedeck.core.model.Pose3D(position = t, orientation = qCam)

        // camera_optical -> REP-103 base_link (+X fwd = +Z_opt, +Y left = -X_opt, +Z up = -Y_opt)
        val posBase = Vec3(x = t.z, y = -t.x, z = -t.y)
        val qBaseFromOpt = Quaternion(0.5, -0.5, 0.5, -0.5).normalized()
        val qBase = (qBaseFromOpt * qCam).normalized()
        val poseBase = eu.w0x7ce.nodedeck.core.model.Pose3D(position = posBase, orientation = qBase)
        return poseCam to poseBase
    }

    private fun rotationMatrixToQuaternion(c1: Vec3, c2: Vec3, c3: Vec3): Quaternion {
        val m00 = c1.x; val m01 = c2.x; val m02 = c3.x
        val m10 = c1.y; val m11 = c2.y; val m12 = c3.y
        val m20 = c1.z; val m21 = c2.z; val m22 = c3.z
        val trace = m00 + m11 + m22
        return if (trace > 0.0) {
            val s = 0.5 / sqrt(trace + 1.0)
            Quaternion((m21 - m12) * s, (m02 - m20) * s, (m10 - m01) * s, 0.25 / s)
        } else if (m00 > m11 && m00 > m22) {
            val s = 2.0 * sqrt(1.0 + m00 - m11 - m22)
            Quaternion(0.25 * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
        } else if (m11 > m22) {
            val s = 2.0 * sqrt(1.0 + m11 - m00 - m22)
            Quaternion((m01 + m10) / s, 0.25 * s, (m12 + m21) / s, (m02 - m20) / s)
        } else {
            val s = 2.0 * sqrt(1.0 + m22 - m00 - m11)
            Quaternion((m02 + m20) / s, (m12 + m21) / s, 0.25 * s, (m10 - m01) / s)
        }.normalized()
    }

    /** Solves 8x8 linear system for planar homography mapping src[i] -> dst[i] with h22 = 1. */
    private fun computeHomography(src: Array<Point2D>, dst: Array<Point2D>): DoubleArray? {
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val sx = src[i].x; val sy = src[i].y
            val dx = dst[i].x; val dy = dst[i].y
            a[i * 2][0] = sx; a[i * 2][1] = sy; a[i * 2][2] = 1.0
            a[i * 2][6] = -dx * sx; a[i * 2][7] = -dx * sy; a[i * 2][8] = dx

            a[i * 2 + 1][3] = sx; a[i * 2 + 1][4] = sy; a[i * 2 + 1][5] = 1.0
            a[i * 2 + 1][6] = -dy * sx; a[i * 2 + 1][7] = -dy * sy; a[i * 2 + 1][8] = dy
        }
        // Gaussian elimination with partial pivoting
        for (col in 0 until 8) {
            var pivotRow = col
            var maxAbs = abs(a[col][col])
            for (r in col + 1 until 8) {
                val v = abs(a[r][col])
                if (v > maxAbs) { maxAbs = v; pivotRow = r }
            }
            if (maxAbs < 1e-12) return null
            if (pivotRow != col) {
                val tmp = a[col]; a[col] = a[pivotRow]; a[pivotRow] = tmp
            }
            val piv = a[col][col]
            for (j in col until 9) a[col][j] /= piv
            for (r in 0 until 8) {
                if (r == col) continue
                val factor = a[r][col]
                for (j in col until 9) a[r][j] -= factor * a[col][j]
            }
        }
        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0,
        )
    }

    private fun applyHomography(h: DoubleArray, x: Double, y: Double): Point2D {
        val w = (h[6] * x + h[7] * y + h[8]).takeIf { abs(it) > 1e-12 } ?: 1e-12
        return Point2D(
            x = (h[0] * x + h[1] * y + h[2]) / w,
            y = (h[3] * x + h[4] * y + h[5]) / w,
        )
    }
}
