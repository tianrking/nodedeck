package eu.w0x7ce.nodedeck.ai

import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CameraInfoMsg
import eu.w0x7ce.nodedeck.core.model.DetectionsMsg
import eu.w0x7ce.nodedeck.core.model.Object3D
import eu.w0x7ce.nodedeck.core.model.Objects3DMsg
import eu.w0x7ce.nodedeck.core.model.OdometryMsg
import kotlin.math.roundToInt

/**
 * Fuses 2D detections with 16-bit depth maps (in millimeters) and camera intrinsics
 * to back-project 3D target coordinates into camera_optical, REP-103 base_link, and odom world frames.
 */
object Depth3DProjector {
    /**
     * @param depthMmLittleEndian Unsigned 16-bit depth image in millimeters, little-endian byte order.
     */
    fun project(
        detections: DetectionsMsg,
        cameraInfo: CameraInfoMsg,
        depthMmLittleEndian: ByteArray,
        depthWidth: Int,
        depthHeight: Int,
        rgbWidth: Int = cameraInfo.width,
        rgbHeight: Int = cameraInfo.height,
        odom: OdometryMsg? = null,
        maxRangeMm: Int = 15_000,
    ): Objects3DMsg {
        val shortCount = depthWidth * depthHeight
        if (depthWidth <= 0 || depthHeight <= 0 || depthMmLittleEndian.size < shortCount * 2) {
            return Objects3DMsg(timestamp = detections.timestamp, objects = emptyList())
        }
        val depthShorts = ShortArray(shortCount)
        for (i in 0 until shortCount) {
            val lo = depthMmLittleEndian[i * 2].toInt() and 0xFF
            val hi = depthMmLittleEndian[i * 2 + 1].toInt() and 0xFF
            depthShorts[i] = ((hi shl 8) or lo).toShort()
        }
        return project(
            detections = detections,
            cameraInfo = cameraInfo,
            depthMm = depthShorts,
            depthWidth = depthWidth,
            depthHeight = depthHeight,
            rgbWidth = rgbWidth,
            rgbHeight = rgbHeight,
            odom = odom,
            maxRangeMm = maxRangeMm,
        )
    }

    /**
     * @param depthMm Unsigned 16-bit depth values stored in `ShortArray` (mask with `0xFFFF`).
     */
    fun project(
        detections: DetectionsMsg,
        cameraInfo: CameraInfoMsg,
        depthMm: ShortArray,
        depthWidth: Int,
        depthHeight: Int,
        rgbWidth: Int = cameraInfo.width,
        rgbHeight: Int = cameraInfo.height,
        odom: OdometryMsg? = null,
        maxRangeMm: Int = 15_000,
    ): Objects3DMsg {
        if (depthWidth <= 0 || depthHeight <= 0 || depthMm.size < depthWidth * depthHeight) {
            return Objects3DMsg(timestamp = detections.timestamp, objects = emptyList())
        }
        if (cameraInfo.fx <= 1e-6 || cameraInfo.fy <= 1e-6) {
            return Objects3DMsg(timestamp = detections.timestamp, objects = emptyList())
        }

        val scaleX = depthWidth.toDouble() / rgbWidth.coerceAtLeast(1)
        val scaleY = depthHeight.toDouble() / rgbHeight.coerceAtLeast(1)
        val results = ArrayList<Object3D>(detections.detections.size)

        for (det in detections.detections) {
            val roiW = (det.w * 0.30 * scaleX).coerceAtLeast(1.0)
            val roiH = (det.h * 0.30 * scaleY).coerceAtLeast(1.0)
            val dcx = det.cx * scaleX
            val dcy = det.cy * scaleY

            val x0 = (dcx - roiW * 0.5).roundToInt().coerceIn(0, depthWidth - 1)
            val x1 = (dcx + roiW * 0.5).roundToInt().coerceIn(x0, depthWidth - 1)
            val y0 = (dcy - roiH * 0.5).roundToInt().coerceIn(0, depthHeight - 1)
            val y1 = (dcy + roiH * 0.5).roundToInt().coerceIn(y0, depthHeight - 1)

            val samples = ArrayList<Int>((x1 - x0 + 1) * (y1 - y0 + 1))
            for (y in y0..y1) {
                val rowOff = y * depthWidth
                for (x in x0..x1) {
                    val mm = depthMm[rowOff + x].toInt() and 0xFFFF
                    if (mm in 1..maxRangeMm) {
                        samples.add(mm)
                    }
                }
            }
            if (samples.isEmpty()) continue
            samples.sort()
            val medianMm = samples[samples.size / 2]
            val zCam = medianMm / 1000.0

            // Pinhole back-projection into camera_optical (+X right, +Y down, +Z forward)
            val xCam = (det.cx - cameraInfo.cx) * zCam / cameraInfo.fx
            val yCam = (det.cy - cameraInfo.cy) * zCam / cameraInfo.fy
            val posCam = Vec3(xCam, yCam, zCam)

            // camera_optical -> REP-103 base_link (+X forward, +Y left, +Z up)
            val posBase = Vec3(
                x = zCam,
                y = -xCam,
                z = -yCam,
            )

            val posWorld = odom?.let {
                it.pose.position + it.pose.orientation.rotate(posBase)
            }

            results.add(
                Object3D(
                    class_id = det.class_id,
                    label = det.label,
                    score = det.score,
                    track_id = det.track_id,
                    position_camera = posCam,
                    position_base = posBase,
                    position_world = posWorld,
                    depth_m = zCam,
                ),
            )
        }

        return Objects3DMsg(
            timestamp = detections.timestamp,
            frame_id = "base_link",
            objects = results,
        )
    }
}
