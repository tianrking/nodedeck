package eu.w0x7ce.nodedeck.mavlink

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * MAVLink v2 protocol constants (common.xml / minimal.xml).
 */
object MavlinkConstants {
    const val STX_V2: Byte = 0xFD.toByte()
    const val HEADER_LEN_V2: Int = 10
    const val CHECKSUM_LEN: Int = 2
    const val SIGNATURE_LEN: Int = 13
    const val IFLAG_SIGNED: Int = 0x01
    const val PROTOCOL_VERSION: Int = 3

    // Message IDs
    const val MSG_ID_HEARTBEAT: Int = 0
    const val MSG_ID_ATTITUDE: Int = 30
    const val MSG_ID_MANUAL_CONTROL: Int = 69
    const val MSG_ID_COMMAND_LONG: Int = 76
    const val MSG_ID_SET_POSITION_TARGET_LOCAL_NED: Int = 84
    const val MSG_ID_VISION_POSITION_ESTIMATE: Int = 102
    const val MSG_ID_HIGHRES_IMU: Int = 105
    const val MSG_ID_ODOMETRY: Int = 331

    // Official MAVLink CRC_EXTRA seeds
    const val CRC_EXTRA_HEARTBEAT: Int = 50
    const val CRC_EXTRA_ATTITUDE: Int = 39
    const val CRC_EXTRA_MANUAL_CONTROL: Int = 243
    const val CRC_EXTRA_COMMAND_LONG: Int = 152
    const val CRC_EXTRA_SET_POSITION_TARGET_LOCAL_NED: Int = 143
    const val CRC_EXTRA_VISION_POSITION_ESTIMATE: Int = 158
    const val CRC_EXTRA_HIGHRES_IMU: Int = 93
    const val CRC_EXTRA_ODOMETRY: Int = 91

    // Official payload lengths (wire bytes before v2 trailing-zero truncation)
    const val PAYLOAD_LEN_HEARTBEAT: Int = 9
    const val PAYLOAD_LEN_ATTITUDE: Int = 28
    const val PAYLOAD_LEN_MANUAL_CONTROL: Int = 11
    const val PAYLOAD_LEN_COMMAND_LONG: Int = 33
    const val PAYLOAD_LEN_SET_POSITION_TARGET_LOCAL_NED: Int = 53
    const val PAYLOAD_LEN_VISION_POSITION_ESTIMATE: Int = 32
    const val PAYLOAD_LEN_HIGHRES_IMU: Int = 62
    const val PAYLOAD_LEN_ODOMETRY: Int = 232

    // MAV_TYPE / MAV_AUTOPILOT / MAV_STATE
    const val MAV_TYPE_ONBOARD_CONTROLLER: Int = 18
    const val MAV_AUTOPILOT_INVALID: Int = 8
    const val MAV_STATE_ACTIVE: Int = 4
    const val MAV_COMP_ID_AUTOPILOT1: Int = 1
    const val MAV_COMP_ID_ONBOARD_COMPUTER: Int = 191

    // MAV_FRAME
    const val MAV_FRAME_LOCAL_NED: Int = 1
    const val MAV_FRAME_BODY_NED: Int = 8
    const val MAV_FRAME_BODY_FRD: Int = 12
    const val MAV_FRAME_LOCAL_FRD: Int = 20

    // MAV_ESTIMATOR_TYPE
    const val MAV_ESTIMATOR_TYPE_VISION: Int = 3
    const val MAV_ESTIMATOR_TYPE_VIO: Int = 4

    // MAV_CMD
    const val MAV_CMD_DO_FLIGHTTERMINATION: Int = 185
    const val MAV_CMD_COMPONENT_ARM_DISARM: Int = 400

    // POSITION_TARGET_TYPEMASK bitmask flags
    const val POSITION_TARGET_TYPEMASK_X_IGNORE: Int = 1 shl 0
    const val POSITION_TARGET_TYPEMASK_Y_IGNORE: Int = 1 shl 1
    const val POSITION_TARGET_TYPEMASK_Z_IGNORE: Int = 1 shl 2
    const val POSITION_TARGET_TYPEMASK_VX_IGNORE: Int = 1 shl 3
    const val POSITION_TARGET_TYPEMASK_VY_IGNORE: Int = 1 shl 4
    const val POSITION_TARGET_TYPEMASK_VZ_IGNORE: Int = 1 shl 5
    const val POSITION_TARGET_TYPEMASK_AX_IGNORE: Int = 1 shl 6
    const val POSITION_TARGET_TYPEMASK_AY_IGNORE: Int = 1 shl 7
    const val POSITION_TARGET_TYPEMASK_AZ_IGNORE: Int = 1 shl 8
    const val POSITION_TARGET_TYPEMASK_FORCE_SET: Int = 1 shl 9
    const val POSITION_TARGET_TYPEMASK_YAW_IGNORE: Int = 1 shl 10
    const val POSITION_TARGET_TYPEMASK_YAW_RATE_IGNORE: Int = 1 shl 11

    /** Ignore position, acceleration, and yaw angle; control linear velocity + yaw_rate only (0x05C7). */
    const val POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY: Int =
        POSITION_TARGET_TYPEMASK_X_IGNORE or
            POSITION_TARGET_TYPEMASK_Y_IGNORE or
            POSITION_TARGET_TYPEMASK_Z_IGNORE or
            POSITION_TARGET_TYPEMASK_AX_IGNORE or
            POSITION_TARGET_TYPEMASK_AY_IGNORE or
            POSITION_TARGET_TYPEMASK_AZ_IGNORE or
            POSITION_TARGET_TYPEMASK_YAW_IGNORE

    /** HIGHRES_IMU fields_updated bitmask for xacc, yacc, zacc, xgyro, ygyro, zgyro. */
    const val HIGHRES_IMU_FIELDS_ACCEL_GYRO: Int = 0x003F
}

/**
 * Explicit coordinate frame conversions between:
 *  - NodeDeck REP-103 body frame (FLU: +X forward, +Y left, +Z up) and world frame (ENU or local FLU)
 *  - MAVLink body frame (FRD: +X forward, +Y right, +Z down) and world frame (NED: +X north, +Y east, +Z down)
 */
object MavlinkCoordinates {
    private val SQRT_HALF: Double = sqrt(0.5)

    // 180 deg rotation about X: maps FLU (+X fwd, +Y left, +Z up) <-> FRD (+X fwd, +Y right, +Z down).
    private val Q_FLU_FRD: Quaternion = Quaternion(1.0, 0.0, 0.0, 0.0)

    // 180 deg rotation about (1/sqrt(2), 1/sqrt(2), 0): maps ENU (+X east, +Y north, +Z up) <-> NED (+X north, +Y east, +Z down).
    private val Q_ENU_NED: Quaternion = Quaternion(SQRT_HALF, SQRT_HALF, 0.0, 0.0)

    /** Converts a 3D vector from REP-103 FLU (+X fwd, +Y left, +Z up) to MAVLink FRD (+X fwd, +Y right, +Z down). */
    fun fluToFrd(v: Vec3): Vec3 = Vec3(v.x, -v.y, -v.z)

    /** Converts a 3D vector from MAVLink FRD (+X fwd, +Y right, +Z down) to REP-103 FLU (+X fwd, +Y left, +Z up). */
    fun frdToFlu(v: Vec3): Vec3 = Vec3(v.x, -v.y, -v.z)

    /** Converts ZYX Euler angles (roll, pitch, yaw) from REP-103 FLU to MAVLink FRD. */
    fun fluEulerToFrd(rpy: Vec3): Vec3 = Vec3(rpy.x, -rpy.y, -rpy.z)

    /** Converts ZYX Euler angles (roll, pitch, yaw) from MAVLink FRD to REP-103 FLU. */
    fun frdEulerToFlu(rpy: Vec3): Vec3 = Vec3(rpy.x, -rpy.y, -rpy.z)

    /**
     * Converts a local orientation quaternion from REP-103 (local FLU -> body FLU)
     * to MAVLink local FRD (local FRD -> body FRD): q_frd = Q_x180 * q_flu * Q_x180^{-1}.
     */
    fun fluQuatToFrd(q: Quaternion): Quaternion = Quaternion(q.x, -q.y, -q.z, q.w).normalized()

    /**
     * Converts a local orientation quaternion from MAVLink local FRD (local FRD -> body FRD)
     * to REP-103 (local FLU -> body FLU).
     */
    fun frdQuatToFlu(q: Quaternion): Quaternion = Quaternion(q.x, -q.y, -q.z, q.w).normalized()

    /** Converts a geographic world vector from ENU (+X east, +Y north, +Z up) to NED (+X north, +Y east, +Z down). */
    fun enuToNed(v: Vec3): Vec3 = Vec3(v.y, v.x, -v.z)

    /** Converts a geographic world vector from NED (+X north, +Y east, +Z down) to ENU (+X east, +Y north, +Z up). */
    fun nedToEnu(v: Vec3): Vec3 = Vec3(v.y, v.x, -v.z)

    /**
     * Converts an attitude quaternion representing body-FLU in world-ENU
     * to body-FRD in world-NED: q_ned_frd = Q_enu_ned * q_enu_flu * Q_flu_frd.
     */
    fun enuFluQuatToNedFrd(q: Quaternion): Quaternion =
        (Q_ENU_NED * q * Q_FLU_FRD).normalized()

    /**
     * Converts an attitude quaternion representing body-FRD in world-NED
     * to body-FLU in world-ENU: q_enu_flu = Q_enu_ned^{-1} * q_ned_frd * Q_flu_frd^{-1}.
     */
    fun nedFrdQuatToEnuFlu(q: Quaternion): Quaternion =
        (Q_ENU_NED.conjugate() * q * Q_FLU_FRD.conjugate()).normalized()

    /** Converts NodeDeck Quaternion (x, y, z, w) into MAVLink float[4] wire order [w, x, y, z]. */
    fun toMavlinkQuatArray(q: Quaternion): FloatArray {
        val n = q.normalized()
        return floatArrayOf(n.w.toFloat(), n.x.toFloat(), n.y.toFloat(), n.z.toFloat())
    }

    /** Converts MAVLink float[4] wire order [w, x, y, z] into NodeDeck Quaternion (x, y, z, w). */
    fun fromMavlinkQuatArray(q: FloatArray): Quaternion {
        require(q.size >= 4) { "MAVLink quaternion array must have at least 4 elements" }
        return Quaternion(
            x = q[1].toDouble(),
            y = q[2].toDouble(),
            z = q[3].toDouble(),
            w = q[0].toDouble(),
        ).normalized()
    }
}

/**
 * Raw decoded MAVLink v2 frame from the wire.
 */
data class MavlinkFrame(
    val payloadLen: Int,
    val incompatFlags: Int,
    val compatFlags: Int,
    val seq: Int,
    val sysId: Int,
    val compId: Int,
    val msgId: Int,
    val payload: ByteArray,
    val crc: Int,
    val signature: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MavlinkFrame) return false
        return payloadLen == other.payloadLen &&
            incompatFlags == other.incompatFlags &&
            compatFlags == other.compatFlags &&
            seq == other.seq &&
            sysId == other.sysId &&
            compId == other.compId &&
            msgId == other.msgId &&
            payload.contentEquals(other.payload) &&
            crc == other.crc &&
            ((signature == null && other.signature == null) ||
                (signature != null && other.signature != null && signature.contentEquals(other.signature)))
    }

    override fun hashCode(): Int {
        var result = payloadLen
        result = 31 * result + incompatFlags
        result = 31 * result + compatFlags
        result = 31 * result + seq
        result = 31 * result + sysId
        result = 31 * result + compId
        result = 31 * result + msgId
        result = 31 * result + payload.contentHashCode()
        result = 31 * result + crc
        result = 31 * result + (signature?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Common interface for strongly typed MAVLink v2 messages.
 */
sealed interface MavlinkMessage {
    val msgId: Int
    val crcExtra: Int
    val payloadLen: Int
    fun encodePayload(): ByteArray
}

/** HEARTBEAT (id=0, crcExtra=50, payloadLen=9). */
data class MavlinkHeartbeat(
    val customMode: Long = 0L,
    val type: Int = MavlinkConstants.MAV_TYPE_ONBOARD_CONTROLLER,
    val autopilot: Int = MavlinkConstants.MAV_AUTOPILOT_INVALID,
    val baseMode: Int = 0,
    val systemStatus: Int = MavlinkConstants.MAV_STATE_ACTIVE,
    val mavlinkVersion: Int = MavlinkConstants.PROTOCOL_VERSION,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_HEARTBEAT
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_HEARTBEAT
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_HEARTBEAT

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putInt(customMode.toInt())
        buf.put(type.toByte())
        buf.put(autopilot.toByte())
        buf.put(baseMode.toByte())
        buf.put(systemStatus.toByte())
        buf.put(mavlinkVersion.toByte())
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkHeartbeat {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_HEARTBEAT))
            return MavlinkHeartbeat(
                customMode = buf.int.toLong() and 0xFFFF_FFFFL,
                type = buf.get().toInt() and 0xFF,
                autopilot = buf.get().toInt() and 0xFF,
                baseMode = buf.get().toInt() and 0xFF,
                systemStatus = buf.get().toInt() and 0xFF,
                mavlinkVersion = buf.get().toInt() and 0xFF,
            )
        }
    }
}

/** ATTITUDE (id=30, crcExtra=39, payloadLen=28). */
data class MavlinkAttitude(
    val timeBootMs: Long,
    val roll: Float,
    val pitch: Float,
    val yaw: Float,
    val rollspeed: Float = 0f,
    val pitchspeed: Float = 0f,
    val yawspeed: Float = 0f,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_ATTITUDE
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_ATTITUDE
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_ATTITUDE

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putInt(timeBootMs.toInt())
        buf.putFloat(roll)
        buf.putFloat(pitch)
        buf.putFloat(yaw)
        buf.putFloat(rollspeed)
        buf.putFloat(pitchspeed)
        buf.putFloat(yawspeed)
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkAttitude {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_ATTITUDE))
            return MavlinkAttitude(
                timeBootMs = buf.int.toLong() and 0xFFFF_FFFFL,
                roll = buf.float,
                pitch = buf.float,
                yaw = buf.float,
                rollspeed = buf.float,
                pitchspeed = buf.float,
                yawspeed = buf.float,
            )
        }
    }
}

/** MANUAL_CONTROL (id=69, crcExtra=243, payloadLen=11). */
data class MavlinkManualControl(
    val x: Short = 0,
    val y: Short = 0,
    val z: Short = 0,
    val r: Short = 0,
    val buttons: Int = 0,
    val target: Int = 1,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_MANUAL_CONTROL
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_MANUAL_CONTROL
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_MANUAL_CONTROL

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putShort(x)
        buf.putShort(y)
        buf.putShort(z)
        buf.putShort(r)
        buf.putShort(buttons.toShort())
        buf.put(target.toByte())
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkManualControl {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_MANUAL_CONTROL))
            return MavlinkManualControl(
                x = buf.short,
                y = buf.short,
                z = buf.short,
                r = buf.short,
                buttons = buf.short.toInt() and 0xFFFF,
                target = buf.get().toInt() and 0xFF,
            )
        }
    }
}

/** COMMAND_LONG (id=76, crcExtra=152, payloadLen=33). */
data class MavlinkCommandLong(
    val command: Int,
    val targetSystem: Int = 1,
    val targetComponent: Int = 1,
    val confirmation: Int = 0,
    val param1: Float = 0f,
    val param2: Float = 0f,
    val param3: Float = 0f,
    val param4: Float = 0f,
    val param5: Float = 0f,
    val param6: Float = 0f,
    val param7: Float = 0f,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_COMMAND_LONG
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_COMMAND_LONG
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_COMMAND_LONG

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putFloat(param1)
        buf.putFloat(param2)
        buf.putFloat(param3)
        buf.putFloat(param4)
        buf.putFloat(param5)
        buf.putFloat(param6)
        buf.putFloat(param7)
        buf.putShort(command.toShort())
        buf.put(targetSystem.toByte())
        buf.put(targetComponent.toByte())
        buf.put(confirmation.toByte())
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkCommandLong {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_COMMAND_LONG))
            val p1 = buf.float
            val p2 = buf.float
            val p3 = buf.float
            val p4 = buf.float
            val p5 = buf.float
            val p6 = buf.float
            val p7 = buf.float
            val cmd = buf.short.toInt() and 0xFFFF
            val targetSys = buf.get().toInt() and 0xFF
            val targetComp = buf.get().toInt() and 0xFF
            val conf = buf.get().toInt() and 0xFF
            return MavlinkCommandLong(
                command = cmd,
                targetSystem = targetSys,
                targetComponent = targetComp,
                confirmation = conf,
                param1 = p1,
                param2 = p2,
                param3 = p3,
                param4 = p4,
                param5 = p5,
                param6 = p6,
                param7 = p7,
            )
        }
    }
}

/** SET_POSITION_TARGET_LOCAL_NED (id=84, crcExtra=143, payloadLen=53). */
data class MavlinkSetPositionTargetLocalNed(
    val timeBootMs: Long = 0L,
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val vz: Float = 0f,
    val afx: Float = 0f,
    val afy: Float = 0f,
    val afz: Float = 0f,
    val yaw: Float = 0f,
    val yawRate: Float = 0f,
    val typeMask: Int = MavlinkConstants.POSITION_TARGET_TYPEMASK_VELOCITY_YAW_RATE_ONLY,
    val targetSystem: Int = 1,
    val targetComponent: Int = 1,
    val coordinateFrame: Int = MavlinkConstants.MAV_FRAME_BODY_NED,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_SET_POSITION_TARGET_LOCAL_NED
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_SET_POSITION_TARGET_LOCAL_NED
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_SET_POSITION_TARGET_LOCAL_NED

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putInt(timeBootMs.toInt())
        buf.putFloat(x)
        buf.putFloat(y)
        buf.putFloat(z)
        buf.putFloat(vx)
        buf.putFloat(vy)
        buf.putFloat(vz)
        buf.putFloat(afx)
        buf.putFloat(afy)
        buf.putFloat(afz)
        buf.putFloat(yaw)
        buf.putFloat(yawRate)
        buf.putShort(typeMask.toShort())
        buf.put(targetSystem.toByte())
        buf.put(targetComponent.toByte())
        buf.put(coordinateFrame.toByte())
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkSetPositionTargetLocalNed {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_SET_POSITION_TARGET_LOCAL_NED))
            return MavlinkSetPositionTargetLocalNed(
                timeBootMs = buf.int.toLong() and 0xFFFF_FFFFL,
                x = buf.float,
                y = buf.float,
                z = buf.float,
                vx = buf.float,
                vy = buf.float,
                vz = buf.float,
                afx = buf.float,
                afy = buf.float,
                afz = buf.float,
                yaw = buf.float,
                yawRate = buf.float,
                typeMask = buf.short.toInt() and 0xFFFF,
                targetSystem = buf.get().toInt() and 0xFF,
                targetComponent = buf.get().toInt() and 0xFF,
                coordinateFrame = buf.get().toInt() and 0xFF,
            )
        }
    }
}

/** VISION_POSITION_ESTIMATE (id=102, crcExtra=158, payloadLen=32). */
data class MavlinkVisionPositionEstimate(
    val usec: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val roll: Float,
    val pitch: Float,
    val yaw: Float,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_VISION_POSITION_ESTIMATE
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_VISION_POSITION_ESTIMATE
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_VISION_POSITION_ESTIMATE

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putLong(usec)
        buf.putFloat(x)
        buf.putFloat(y)
        buf.putFloat(z)
        buf.putFloat(roll)
        buf.putFloat(pitch)
        buf.putFloat(yaw)
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkVisionPositionEstimate {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_VISION_POSITION_ESTIMATE))
            return MavlinkVisionPositionEstimate(
                usec = buf.long,
                x = buf.float,
                y = buf.float,
                z = buf.float,
                roll = buf.float,
                pitch = buf.float,
                yaw = buf.float,
            )
        }
    }
}

/** HIGHRES_IMU (id=105, crcExtra=93, payloadLen=62). */
data class MavlinkHighresImu(
    val timeUsec: Long,
    val xacc: Float,
    val yacc: Float,
    val zacc: Float,
    val xgyro: Float,
    val ygyro: Float,
    val zgyro: Float,
    val xmag: Float = 0f,
    val ymag: Float = 0f,
    val zmag: Float = 0f,
    val absPressure: Float = 0f,
    val diffPressure: Float = 0f,
    val pressureAlt: Float = 0f,
    val temperature: Float = 0f,
    val fieldsUpdated: Int = MavlinkConstants.HIGHRES_IMU_FIELDS_ACCEL_GYRO,
) : MavlinkMessage {
    override val msgId: Int get() = MavlinkConstants.MSG_ID_HIGHRES_IMU
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_HIGHRES_IMU
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_HIGHRES_IMU

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putLong(timeUsec)
        buf.putFloat(xacc)
        buf.putFloat(yacc)
        buf.putFloat(zacc)
        buf.putFloat(xgyro)
        buf.putFloat(ygyro)
        buf.putFloat(zgyro)
        buf.putFloat(xmag)
        buf.putFloat(ymag)
        buf.putFloat(zmag)
        buf.putFloat(absPressure)
        buf.putFloat(diffPressure)
        buf.putFloat(pressureAlt)
        buf.putFloat(temperature)
        buf.putShort(fieldsUpdated.toShort())
        return buf.array()
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkHighresImu {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_HIGHRES_IMU))
            return MavlinkHighresImu(
                timeUsec = buf.long,
                xacc = buf.float,
                yacc = buf.float,
                zacc = buf.float,
                xgyro = buf.float,
                ygyro = buf.float,
                zgyro = buf.float,
                xmag = buf.float,
                ymag = buf.float,
                zmag = buf.float,
                absPressure = buf.float,
                diffPressure = buf.float,
                pressureAlt = buf.float,
                temperature = buf.float,
                fieldsUpdated = buf.short.toInt() and 0xFFFF,
            )
        }
    }
}

/**
 * ODOMETRY (id=331, crcExtra=91, payloadLen=232).
 * Quaternion [q] follows MAVLink convention [w, x, y, z].
 */
data class MavlinkOdometry(
    val timeUsec: Long,
    val x: Float,
    val y: Float,
    val z: Float,
    val q: FloatArray = floatArrayOf(1f, 0f, 0f, 0f),
    val vx: Float = 0f,
    val vy: Float = 0f,
    val vz: Float = 0f,
    val rollspeed: Float = 0f,
    val pitchspeed: Float = 0f,
    val yawspeed: Float = 0f,
    val poseCovariance: FloatArray = FloatArray(21),
    val velocityCovariance: FloatArray = FloatArray(21),
    val frameId: Int = MavlinkConstants.MAV_FRAME_LOCAL_FRD,
    val childFrameId: Int = MavlinkConstants.MAV_FRAME_BODY_FRD,
    val resetCounter: Int = 0,
    val estimatorType: Int = MavlinkConstants.MAV_ESTIMATOR_TYPE_VIO,
) : MavlinkMessage {
    init {
        require(q.size == 4) { "q must have 4 elements [w, x, y, z]" }
        require(poseCovariance.size == 21) { "poseCovariance must have 21 elements" }
        require(velocityCovariance.size == 21) { "velocityCovariance must have 21 elements" }
    }

    override val msgId: Int get() = MavlinkConstants.MSG_ID_ODOMETRY
    override val crcExtra: Int get() = MavlinkConstants.CRC_EXTRA_ODOMETRY
    override val payloadLen: Int get() = MavlinkConstants.PAYLOAD_LEN_ODOMETRY

    override fun encodePayload(): ByteArray {
        val buf = leBuffer(payloadLen)
        buf.putLong(timeUsec)
        buf.putFloat(x)
        buf.putFloat(y)
        buf.putFloat(z)
        for (i in 0 until 4) buf.putFloat(q[i])
        buf.putFloat(vx)
        buf.putFloat(vy)
        buf.putFloat(vz)
        buf.putFloat(rollspeed)
        buf.putFloat(pitchspeed)
        buf.putFloat(yawspeed)
        for (i in 0 until 21) buf.putFloat(poseCovariance[i])
        for (i in 0 until 21) buf.putFloat(velocityCovariance[i])
        buf.put(frameId.toByte())
        buf.put(childFrameId.toByte())
        buf.put(resetCounter.toByte())
        buf.put(estimatorType.toByte())
        return buf.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MavlinkOdometry) return false
        return timeUsec == other.timeUsec &&
            x == other.x &&
            y == other.y &&
            z == other.z &&
            q.contentEquals(other.q) &&
            vx == other.vx &&
            vy == other.vy &&
            vz == other.vz &&
            rollspeed == other.rollspeed &&
            pitchspeed == other.pitchspeed &&
            yawspeed == other.yawspeed &&
            poseCovariance.contentEquals(other.poseCovariance) &&
            velocityCovariance.contentEquals(other.velocityCovariance) &&
            frameId == other.frameId &&
            childFrameId == other.childFrameId &&
            resetCounter == other.resetCounter &&
            estimatorType == other.estimatorType
    }

    override fun hashCode(): Int {
        var result = timeUsec.hashCode()
        result = 31 * result + x.hashCode()
        result = 31 * result + y.hashCode()
        result = 31 * result + z.hashCode()
        result = 31 * result + q.contentHashCode()
        result = 31 * result + vx.hashCode()
        result = 31 * result + vy.hashCode()
        result = 31 * result + vz.hashCode()
        result = 31 * result + rollspeed.hashCode()
        result = 31 * result + pitchspeed.hashCode()
        result = 31 * result + yawspeed.hashCode()
        result = 31 * result + poseCovariance.contentHashCode()
        result = 31 * result + velocityCovariance.contentHashCode()
        result = 31 * result + frameId
        result = 31 * result + childFrameId
        result = 31 * result + resetCounter
        result = 31 * result + estimatorType
        return result
    }

    companion object {
        fun decode(payload: ByteArray): MavlinkOdometry {
            val buf = leWrap(zeroExtend(payload, MavlinkConstants.PAYLOAD_LEN_ODOMETRY))
            val timeUsec = buf.long
            val x = buf.float
            val y = buf.float
            val z = buf.float
            val q = FloatArray(4) { buf.float }
            val vx = buf.float
            val vy = buf.float
            val vz = buf.float
            val rollspeed = buf.float
            val pitchspeed = buf.float
            val yawspeed = buf.float
            val poseCov = FloatArray(21) { buf.float }
            val velCov = FloatArray(21) { buf.float }
            val frameId = buf.get().toInt() and 0xFF
            val childFrameId = buf.get().toInt() and 0xFF
            val resetCounter = buf.get().toInt() and 0xFF
            val estimatorType = buf.get().toInt() and 0xFF
            return MavlinkOdometry(
                timeUsec = timeUsec,
                x = x,
                y = y,
                z = z,
                q = q,
                vx = vx,
                vy = vy,
                vz = vz,
                rollspeed = rollspeed,
                pitchspeed = pitchspeed,
                yawspeed = yawspeed,
                poseCovariance = poseCov,
                velocityCovariance = velCov,
                frameId = frameId,
                childFrameId = childFrameId,
                resetCounter = resetCounter,
                estimatorType = estimatorType,
            )
        }
    }
}

/**
 * Pure-Kotlin MAVLink v2 binary packet encoder, decoder, and X.25 CRC16 implementation.
 */
object MavlinkV2Codec {
    private val crcExtraMap: Map<Int, Int> = mapOf(
        MavlinkConstants.MSG_ID_HEARTBEAT to MavlinkConstants.CRC_EXTRA_HEARTBEAT,
        MavlinkConstants.MSG_ID_ATTITUDE to MavlinkConstants.CRC_EXTRA_ATTITUDE,
        MavlinkConstants.MSG_ID_MANUAL_CONTROL to MavlinkConstants.CRC_EXTRA_MANUAL_CONTROL,
        MavlinkConstants.MSG_ID_COMMAND_LONG to MavlinkConstants.CRC_EXTRA_COMMAND_LONG,
        MavlinkConstants.MSG_ID_SET_POSITION_TARGET_LOCAL_NED to MavlinkConstants.CRC_EXTRA_SET_POSITION_TARGET_LOCAL_NED,
        MavlinkConstants.MSG_ID_VISION_POSITION_ESTIMATE to MavlinkConstants.CRC_EXTRA_VISION_POSITION_ESTIMATE,
        MavlinkConstants.MSG_ID_HIGHRES_IMU to MavlinkConstants.CRC_EXTRA_HIGHRES_IMU,
        MavlinkConstants.MSG_ID_ODOMETRY to MavlinkConstants.CRC_EXTRA_ODOMETRY,
    )

    fun crcExtraFor(msgId: Int): Int? = crcExtraMap[msgId]

    /**
     * Single-byte X.25 CRC-16-MCRF4XX accumulator matching MAVLink reference `crc_accumulate`.
     */
    fun crcAccumulate(byte: Int, crc: Int): Int {
        val b = byte and 0xFF
        var tmp = b xor (crc and 0xFF)
        tmp = (tmp xor ((tmp shl 4) and 0xFF)) and 0xFF
        return ((crc ushr 8) xor (tmp shl 8) xor (tmp shl 3) xor (tmp ushr 4)) and 0xFFFF
    }

    /**
     * Computes 16-bit MAVLink X.25 CRC (initial seed 0xFFFF), optionally appending [crcExtra].
     */
    fun crc16Mavlink(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
        crcExtra: Int? = null,
    ): Int {
        var crc = 0xFFFF
        val end = offset + length
        for (i in offset until end) {
            crc = crcAccumulate(data[i].toInt(), crc)
        }
        if (crcExtra != null) {
            crc = crcAccumulate(crcExtra, crc)
        }
        return crc and 0xFFFF
    }

    /**
     * MAVLink v2 trailing-zero truncation.
     * Per MAVLink v2 spec, trailing zero bytes are removed while retaining at least 1 byte for non-empty payloads.
     */
    fun truncateTrailingZeros(payload: ByteArray): ByteArray {
        var len = payload.size
        while (len > 1 && payload[len - 1] == 0.toByte()) {
            len--
        }
        return if (len == payload.size) payload else payload.copyOf(len)
    }

    /**
     * Encodes a strongly typed [MavlinkMessage] into a complete MAVLink v2 wire packet
     * with trailing-zero truncation and X.25 CRC16 (+ CRC_EXTRA).
     */
    fun encode(
        message: MavlinkMessage,
        seq: Int = 0,
        sysId: Int = 1,
        compId: Int = MavlinkConstants.MAV_COMP_ID_ONBOARD_COMPUTER,
        compatFlags: Int = 0,
        incompatFlags: Int = 0,
    ): ByteArray = encodeRaw(
        msgId = message.msgId,
        crcExtra = message.crcExtra,
        payload = message.encodePayload(),
        seq = seq,
        sysId = sysId,
        compId = compId,
        compatFlags = compatFlags,
        incompatFlags = incompatFlags,
        truncateZeros = true,
    )

    /**
     * Encodes a raw MAVLink v2 payload into a wire packet.
     */
    fun encodeRaw(
        msgId: Int,
        crcExtra: Int,
        payload: ByteArray,
        seq: Int = 0,
        sysId: Int = 1,
        compId: Int = MavlinkConstants.MAV_COMP_ID_ONBOARD_COMPUTER,
        compatFlags: Int = 0,
        incompatFlags: Int = 0,
        truncateZeros: Boolean = true,
    ): ByteArray {
        val wirePayload = if (truncateZeros) truncateTrailingZeros(payload) else payload
        require(wirePayload.size <= 255) { "MAVLink v2 payload exceeds 255 bytes: ${wirePayload.size}" }
        require(msgId in 0..0xFF_FFFF) { "MAVLink v2 msgid out of 24-bit range: $msgId" }

        val frameLen = MavlinkConstants.HEADER_LEN_V2 + wirePayload.size + MavlinkConstants.CHECKSUM_LEN
        val out = ByteArray(frameLen)
        out[0] = MavlinkConstants.STX_V2
        out[1] = wirePayload.size.toByte()
        out[2] = (incompatFlags and 0xFF).toByte()
        out[3] = (compatFlags and 0xFF).toByte()
        out[4] = (seq and 0xFF).toByte()
        out[5] = (sysId and 0xFF).toByte()
        out[6] = (compId and 0xFF).toByte()
        out[7] = (msgId and 0xFF).toByte()
        out[8] = ((msgId ushr 8) and 0xFF).toByte()
        out[9] = ((msgId ushr 16) and 0xFF).toByte()
        wirePayload.copyInto(out, destinationOffset = MavlinkConstants.HEADER_LEN_V2)

        // CRC covers bytes [1 .. 9 + wirePayload.size] plus CRC_EXTRA
        val crc = crc16Mavlink(
            data = out,
            offset = 1,
            length = (MavlinkConstants.HEADER_LEN_V2 - 1) + wirePayload.size,
            crcExtra = crcExtra,
        )
        val crcOffset = MavlinkConstants.HEADER_LEN_V2 + wirePayload.size
        out[crcOffset] = (crc and 0xFF).toByte()
        out[crcOffset + 1] = ((crc ushr 8) and 0xFF).toByte()
        return out
    }

    /**
     * Decodes a validated [MavlinkFrame] into a strongly typed [MavlinkMessage],
     * applying MAVLink v2 zero-extension automatically. Returns null for unknown message IDs.
     */
    fun decode(frame: MavlinkFrame): MavlinkMessage? = when (frame.msgId) {
        MavlinkConstants.MSG_ID_HEARTBEAT -> MavlinkHeartbeat.decode(frame.payload)
        MavlinkConstants.MSG_ID_ATTITUDE -> MavlinkAttitude.decode(frame.payload)
        MavlinkConstants.MSG_ID_MANUAL_CONTROL -> MavlinkManualControl.decode(frame.payload)
        MavlinkConstants.MSG_ID_COMMAND_LONG -> MavlinkCommandLong.decode(frame.payload)
        MavlinkConstants.MSG_ID_SET_POSITION_TARGET_LOCAL_NED -> MavlinkSetPositionTargetLocalNed.decode(frame.payload)
        MavlinkConstants.MSG_ID_VISION_POSITION_ESTIMATE -> MavlinkVisionPositionEstimate.decode(frame.payload)
        MavlinkConstants.MSG_ID_HIGHRES_IMU -> MavlinkHighresImu.decode(frame.payload)
        MavlinkConstants.MSG_ID_ODOMETRY -> MavlinkOdometry.decode(frame.payload)
        else -> null
    }
}

/**
 * Stateful streaming MAVLink v2 byte parser with sliding-window resynchronization.
 * Safely handles fragmented byte arrivals, back-to-back frames, and noisy streams containing stray 0xFD bytes.
 */
class MavlinkV2Parser(
    private val crcExtraLookup: (Int) -> Int? = { MavlinkV2Codec.crcExtraFor(it) },
) {
    private var buffer = ByteArray(1024)
    private var bufferedLen = 0

    var parsedFrames: Long = 0L
        private set
    var crcErrors: Long = 0L
        private set
    var unknownMsgErrors: Long = 0L
        private set

    fun reset() {
        bufferedLen = 0
    }

    fun feed(byte: Byte): List<MavlinkFrame> = feed(byteArrayOf(byte), 0, 1)

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<MavlinkFrame> {
        if (length <= 0) return emptyList()
        ensureCapacity(bufferedLen + length)
        bytes.copyInto(buffer, destinationOffset = bufferedLen, startIndex = offset, endIndex = offset + length)
        bufferedLen += length

        val results = mutableListOf<MavlinkFrame>()
        while (bufferedLen > 0) {
            // Scan to the first STX (0xFD)
            var stxIdx = -1
            for (i in 0 until bufferedLen) {
                if (buffer[i] == MavlinkConstants.STX_V2) {
                    stxIdx = i
                    break
                }
            }
            if (stxIdx < 0) {
                bufferedLen = 0
                break
            }
            if (stxIdx > 0) {
                shiftBuffer(stxIdx)
            }

            if (bufferedLen < MavlinkConstants.HEADER_LEN_V2) {
                break
            }

            val payloadLen = buffer[1].toInt() and 0xFF
            val incompatFlags = buffer[2].toInt() and 0xFF
            val compatFlags = buffer[3].toInt() and 0xFF
            val seq = buffer[4].toInt() and 0xFF
            val sysId = buffer[5].toInt() and 0xFF
            val compId = buffer[6].toInt() and 0xFF
            val msgId = (buffer[7].toInt() and 0xFF) or
                ((buffer[8].toInt() and 0xFF) shl 8) or
                ((buffer[9].toInt() and 0xFF) shl 16)

            // Reject unsupported incompatibility flags and resync at next byte
            if ((incompatFlags and MavlinkConstants.IFLAG_SIGNED.inv()) != 0) {
                shiftBuffer(1)
                continue
            }

            val crcExtra = crcExtraLookup(msgId)
            if (crcExtra == null) {
                unknownMsgErrors++
                shiftBuffer(1)
                continue
            }

            val hasSignature = (incompatFlags and MavlinkConstants.IFLAG_SIGNED) != 0
            val totalFrameLen = MavlinkConstants.HEADER_LEN_V2 +
                payloadLen +
                MavlinkConstants.CHECKSUM_LEN +
                (if (hasSignature) MavlinkConstants.SIGNATURE_LEN else 0)

            if (bufferedLen < totalFrameLen) {
                break
            }

            val crcOffset = MavlinkConstants.HEADER_LEN_V2 + payloadLen
            val receivedCrc = (buffer[crcOffset].toInt() and 0xFF) or
                ((buffer[crcOffset + 1].toInt() and 0xFF) shl 8)
            val expectedCrc = MavlinkV2Codec.crc16Mavlink(
                data = buffer,
                offset = 1,
                length = (MavlinkConstants.HEADER_LEN_V2 - 1) + payloadLen,
                crcExtra = crcExtra,
            )

            if (receivedCrc != expectedCrc) {
                crcErrors++
                // Resync from byte 1 so a real 0xFD inside a false start is never skipped
                shiftBuffer(1)
                continue
            }

            val payload = buffer.copyOfRange(MavlinkConstants.HEADER_LEN_V2, crcOffset)
            val signature = if (hasSignature) {
                buffer.copyOfRange(
                    crcOffset + MavlinkConstants.CHECKSUM_LEN,
                    crcOffset + MavlinkConstants.CHECKSUM_LEN + MavlinkConstants.SIGNATURE_LEN,
                )
            } else {
                null
            }

            results.add(
                MavlinkFrame(
                    payloadLen = payloadLen,
                    incompatFlags = incompatFlags,
                    compatFlags = compatFlags,
                    seq = seq,
                    sysId = sysId,
                    compId = compId,
                    msgId = msgId,
                    payload = payload,
                    crc = receivedCrc,
                    signature = signature,
                ),
            )
            parsedFrames++
            shiftBuffer(totalFrameLen)
        }
        return results
    }

    private fun ensureCapacity(required: Int) {
        if (required <= buffer.size) return
        var newSize = buffer.size * 2
        while (newSize < required) newSize *= 2
        buffer = buffer.copyOf(newSize)
    }

    private fun shiftBuffer(count: Int) {
        val remaining = bufferedLen - count
        if (remaining > 0) {
            buffer.copyInto(buffer, destinationOffset = 0, startIndex = count, endIndex = bufferedLen)
            bufferedLen = remaining
        } else {
            bufferedLen = 0
        }
    }
}

private fun leBuffer(size: Int): ByteBuffer =
    ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

private fun leWrap(bytes: ByteArray): ByteBuffer =
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

private fun zeroExtend(payload: ByteArray, expectedLen: Int): ByteArray {
    if (payload.size == expectedLen) return payload
    val out = ByteArray(expectedLen)
    payload.copyInto(
        destination = out,
        destinationOffset = 0,
        startIndex = 0,
        endIndex = minOf(payload.size, expectedLen),
    )
    return out
}
