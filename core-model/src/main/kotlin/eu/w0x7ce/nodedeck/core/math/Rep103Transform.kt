package eu.w0x7ce.nodedeck.core.math

import eu.w0x7ce.nodedeck.core.model.FrameTransform
import eu.w0x7ce.nodedeck.core.model.FrameTransformsMsg
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.serialization.Serializable
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class Vec3(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    fun norm(): Double = sqrt(x * x + y * y + z * z)
    fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x,
    )
}

@Serializable
data class Quaternion(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val w: Double = 1.0,
) {
    fun norm(): Double = sqrt(x * x + y * y + z * z + w * w)

    fun normalized(): Quaternion {
        val n = norm()
        if (n < 1e-12) return IDENTITY
        return Quaternion(x / n, y / n, z / n, w / n)
    }

    fun conjugate(): Quaternion = Quaternion(-x, -y, -z, w)

    operator fun times(o: Quaternion): Quaternion = Quaternion(
        x = w * o.x + x * o.w + y * o.z - z * o.y,
        y = w * o.y - x * o.z + y * o.w + z * o.x,
        z = w * o.z + x * o.y - y * o.x + z * o.w,
        w = w * o.w - x * o.x - y * o.y - z * o.z,
    )

    fun rotate(v: Vec3): Vec3 {
        val qv = Quaternion(v.x, v.y, v.z, 0.0)
        val res = this * qv * conjugate()
        return Vec3(res.x, res.y, res.z)
    }

    /** Returns (roll, pitch, yaw) in radians using ZYX aerospace / REP-103 convention. */
    fun toEulerRpy(): Vec3 {
        val sinrCosp = 2.0 * (w * x + y * z)
        val cosrCosp = 1.0 - 2.0 * (x * x + y * y)
        val roll = atan2(sinrCosp, cosrCosp)

        val sinp = (2.0 * (w * y - z * x)).coerceIn(-1.0, 1.0)
        val pitch = asin(sinp)

        val sinyCosp = 2.0 * (w * z + x * y)
        val cosyCosp = 1.0 - 2.0 * (y * y + z * z)
        val yaw = atan2(sinyCosp, cosyCosp)
        return Vec3(roll, pitch, yaw)
    }

    companion object {
        val IDENTITY = Quaternion(0.0, 0.0, 0.0, 1.0)

        fun fromAxisAngle(axis: Vec3, angleRad: Double): Quaternion {
            val n = axis.norm()
            if (n < 1e-12) return IDENTITY
            val half = angleRad * 0.5
            val s = sin(half) / n
            return Quaternion(axis.x * s, axis.y * s, axis.z * s, cos(half)).normalized()
        }

        fun fromEulerRpy(roll: Double, pitch: Double, yaw: Double): Quaternion {
            val cr = cos(roll * 0.5)
            val sr = sin(roll * 0.5)
            val cp = cos(pitch * 0.5)
            val sp = sin(pitch * 0.5)
            val cy = cos(yaw * 0.5)
            val sy = sin(yaw * 0.5)
            return Quaternion(
                x = sr * cp * cy - cr * sp * sy,
                y = cr * sp * cy + sr * cp * sy,
                z = cr * cp * sy - sr * sp * cy,
                w = cr * cp * cy + sr * sp * sy,
            ).normalized()
        }
    }
}

/**
 * Physical mounting orientation of the phone on the robot chassis.
 */
@Serializable
enum class MountOrientation(val label: String) {
    /** Phone upright in portrait, rear camera facing robot +X forward, screen facing -X back. */
    PORTRAIT_UPRIGHT("Portrait Upright (Rear Cam Forward)"),

    /** Phone rotated 90 deg CCW into landscape, rear camera facing +X forward, USB port on right. */
    LANDSCAPE_LEFT("Landscape Left (Rear Cam Forward)"),

    /** Phone rotated 90 deg CW into landscape, rear camera facing +X forward, USB port on left. */
    LANDSCAPE_RIGHT("Landscape Right (Rear Cam Forward)"),

    /** Phone lying flat screen-up, top of phone facing robot +X forward. */
    FLAT_SCREEN_UP("Flat Screen-Up (Top Edge Forward)"),
}

/**
 * Converts Android Sensor & ARCore OpenGL coordinates into ROS REP-103 right-handed frame:
 *   +X = Forward, +Y = Left, +Z = Up.
 *
 * Android device sensor frame (portrait):
 *   +X_a = Right, +Y_a = Up (top edge), +Z_a = Out of screen (towards viewer).
 *
 * ARCore world / camera frame (OpenGL right-handed):
 *   +X_gl = Right, +Y_gl = Up, +Z_gl = Out of screen (-Z_gl = Rear camera forward).
 */
object Rep103Transform {
    // Fixed rotation from Android/OpenGL portrait frame (X right, Y up, Z back)
    // to REP-103 frame (X forward = -Z_a, Y left = -X_a, Z up = +Y_a).
    // Matrix R_rep_from_gl:
    //   x_rep = -z_gl
    //   y_rep = -x_gl
    //   z_rep = +y_gl
    // Exact unit quaternion: (0.5, -0.5, -0.5, 0.5)
    val Q_REP103_FROM_OPENGL: Quaternion = Quaternion(0.5, -0.5, -0.5, 0.5).normalized()

    /**
     * Rotation mapping a vector in the Android sensor frame to the robot base_link REP-103 frame
     * for the given physical phone mount.
     */
    fun mountRotation(mount: MountOrientation): Quaternion = when (mount) {
        MountOrientation.PORTRAIT_UPRIGHT -> Q_REP103_FROM_OPENGL
        MountOrientation.LANDSCAPE_LEFT -> {
            // Phone turned 90 deg CCW around rear-cam forward (+X_rep) means phone's +Y_a points +Y_rep (left),
            // +X_a points -Z_rep (down), -Z_a still points +X_rep (forward).
            val rollCorrection = Quaternion.fromAxisAngle(Vec3(1.0, 0.0, 0.0), -Math.PI / 2.0)
            (rollCorrection * Q_REP103_FROM_OPENGL).normalized()
        }
        MountOrientation.LANDSCAPE_RIGHT -> {
            val rollCorrection = Quaternion.fromAxisAngle(Vec3(1.0, 0.0, 0.0), Math.PI / 2.0)
            (rollCorrection * Q_REP103_FROM_OPENGL).normalized()
        }
        MountOrientation.FLAT_SCREEN_UP -> {
            // Phone flat screen up: +Y_a -> +X_rep (forward), +X_a -> -Y_rep (right), +Z_a -> +Z_rep (up).
            // Rotating PORTRAIT_UPRIGHT by -90 deg about Y_rep brings -Z_a up to +Z_rep? Let's use exact:
            // R_flat: x_rep = y_a, y_rep = -x_a, z_rep = z_a => rotation by -90 deg about Z!
            Quaternion.fromAxisAngle(Vec3(0.0, 0.0, 1.0), -Math.PI / 2.0)
        }
    }

    fun androidSensorToRep103(vec: Vec3, mount: MountOrientation): Vec3 =
        mountRotation(mount).rotate(vec)

    fun androidQuatToRep103(q: Quaternion, mount: MountOrientation): Quaternion {
        val m = mountRotation(mount)
        return (m * q * m.conjugate()).normalized()
    }

    /**
     * Converts an ARCore OpenGL world-frame pose (position in meters, quaternion)
     * into REP-103 odom -> base_link pose.
     */
    fun arCorePoseToRep103(
        posGl: Vec3,
        quatGl: Quaternion,
        mount: MountOrientation,
    ): Pair<Vec3, Quaternion> {
        // World conversion: OpenGL world (+X right, +Y up, -Z forward) -> REP-103 odom (+X fwd, +Y left, +Z up)
        val posRep = Q_REP103_FROM_OPENGL.rotate(posGl)
        val bodyFromGl = mountRotation(mount)
        val quatRep = (Q_REP103_FROM_OPENGL * quatGl * bodyFromGl.conjugate()).normalized()
        return posRep to quatRep
    }

    /**
     * Publishes standard static TF tree:
     *   base_link -> imu_link
     *   base_link -> camera_optical (REP-103 optical frame: +Z forward, +X right, +Y down)
     */
    fun staticTransforms(mount: MountOrientation, timestampNs: Long): FrameTransformsMsg {
        val ts = TimeSyncClock.toFoxgloveTime(timestampNs)
        // REP-103 camera_optical: +X_opt = -Y_base, +Y_opt = -Z_base, +Z_opt = +X_base
        val qBaseToOptical = Quaternion(-0.5, 0.5, -0.5, 0.5).normalized()
        val qBaseToImu = mountRotation(mount).conjugate()
        return FrameTransformsMsg(
            transforms = listOf(
                FrameTransform(
                    timestamp = ts,
                    parent_frame_id = "base_link",
                    child_frame_id = "imu_link",
                    translation = Vec3(0.0, 0.0, 0.0),
                    rotation = qBaseToImu,
                ),
                FrameTransform(
                    timestamp = ts,
                    parent_frame_id = "base_link",
                    child_frame_id = "camera_optical",
                    translation = Vec3(0.0, 0.0, 0.0),
                    rotation = qBaseToOptical,
                ),
            ),
        )
    }
}
