package eu.w0x7ce.nodedeck.hardware

import eu.w0x7ce.nodedeck.core.model.CmdVelMsg
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SafetyLimits(
    val maxLinearMps: Double = 1.5,
    val maxAngularRadPs: Double = 2.5,
    val defaultWatchdogTimeoutMs: Long = 500L,
) {
    init {
        require(maxLinearMps >= 0.0 && maxLinearMps.isFinite()) {
            "maxLinearMps must be finite and >= 0"
        }
        require(maxAngularRadPs >= 0.0 && maxAngularRadPs.isFinite()) {
            "maxAngularRadPs must be finite and >= 0"
        }
        require(defaultWatchdogTimeoutMs > 0L) {
            "defaultWatchdogTimeoutMs must be > 0"
        }
    }
}

/**
 * Enforces robot motion safety invariants before commands reach hardware:
 * 1. Linear & angular velocity clamping (plus NaN/Infinity sanitization).
 * 2. Latching E-STOP override (immediately zeroes output and blocks all motion until explicitly cleared).
 * 3. Watchdog dead-man timeout (emits an automatic zero-velocity stop command if no fresh `cmd_vel` arrives in time).
 */
class SafetyController(
    initialLimits: SafetyLimits = SafetyLimits(),
    private val clockNs: () -> Long = { System.nanoTime() },
) {
    private val lock = Any()

    private val _limits = MutableStateFlow(initialLimits)
    val limits: StateFlow<SafetyLimits> = _limits.asStateFlow()

    private val _estopLatched = MutableStateFlow(false)
    val estopLatched: StateFlow<Boolean> = _estopLatched.asStateFlow()

    private val _watchdogTripped = MutableStateFlow(false)
    val watchdogTripped: StateFlow<Boolean> = _watchdogTripped.asStateFlow()

    private var lastCommandTimeNs: Long = 0L
    private var activeTimeoutMs: Long = initialLimits.defaultWatchdogTimeoutMs
    private var motionActive: Boolean = false

    fun updateLimits(newLimits: SafetyLimits) {
        synchronized(lock) {
            _limits.value = newLimits
        }
    }

    /**
     * Latches E-STOP immediately and returns a zero-velocity stop command to transmit at once.
     */
    fun triggerEstop(nowNs: Long = clockNs()): CmdVelMsg = synchronized(lock) {
        _estopLatched.value = true
        motionActive = false
        zeroCommand(nowNs, source = "estop")
    }

    /**
     * Explicitly clears the E-STOP latch. Motion remains zero until a new `cmd_vel` arrives.
     */
    fun clearEstop() {
        synchronized(lock) {
            _estopLatched.value = false
            motionActive = false
        }
    }

    /**
     * Validates, clamps, and records an inbound velocity command.
     * If E-STOP is latched, output is forced to zero regardless of requested velocities.
     */
    fun processCommand(cmd: CmdVelMsg, nowNs: Long = clockNs()): CmdVelMsg = synchronized(lock) {
        val currentLimits = _limits.value
        lastCommandTimeNs = nowNs
        activeTimeoutMs = if (cmd.timeout_ms > 0L) cmd.timeout_ms else currentLimits.defaultWatchdogTimeoutMs
        _watchdogTripped.value = false

        if (_estopLatched.value) {
            motionActive = false
            return@synchronized cmd.copy(
                timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
                linear_x = 0.0,
                linear_y = 0.0,
                angular_z = 0.0,
                source = "estop_clamped",
            )
        }

        val clampedVx = clampFinite(cmd.linear_x, currentLimits.maxLinearMps)
        val clampedVy = clampFinite(cmd.linear_y, currentLimits.maxLinearMps)
        val clampedWz = clampFinite(cmd.angular_z, currentLimits.maxAngularRadPs)

        val safeCmd = cmd.copy(
            linear_x = clampedVx,
            linear_y = clampedVy,
            angular_z = clampedWz,
            timeout_ms = activeTimeoutMs,
        )
        motionActive = clampedVx != 0.0 || clampedVy != 0.0 || clampedWz != 0.0
        safeCmd
    }

    /**
     * Checks whether the motion watchdog has expired.
     * If the robot was commanded to move and no fresh command arrived within the active timeout,
     * marks [watchdogTripped] = true and returns a zero-velocity stop command (once per timeout event).
     */
    fun checkWatchdog(nowNs: Long = clockNs()): CmdVelMsg? = synchronized(lock) {
        if (!motionActive) return@synchronized null
        val elapsedNs = nowNs - lastCommandTimeNs
        val timeoutNs = activeTimeoutMs * 1_000_000L
        if (elapsedNs >= timeoutNs) {
            motionActive = false
            _watchdogTripped.value = true
            zeroCommand(nowNs, source = "watchdog_timeout")
        } else {
            null
        }
    }

    private fun clampFinite(value: Double, limit: Double): Double {
        if (!value.isFinite()) return 0.0
        return value.coerceIn(-limit, limit)
    }

    private fun zeroCommand(nowNs: Long, source: String): CmdVelMsg = CmdVelMsg(
        timestamp = TimeSyncClock.toFoxgloveTime(nowNs),
        linear_x = 0.0,
        linear_y = 0.0,
        angular_z = 0.0,
        timeout_ms = 0L,
        source = source,
    )
}
