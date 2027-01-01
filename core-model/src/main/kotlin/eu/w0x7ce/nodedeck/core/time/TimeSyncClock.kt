package eu.w0x7ce.nodedeck.core.time

import eu.w0x7ce.nodedeck.core.model.FoxgloveTime
import java.util.concurrent.atomic.AtomicLong

enum class CameraTimestampSource {
    /** Camera sensor timestamps share CLOCK_BOOTTIME with elapsedRealtimeNanos() and IMU. */
    REALTIME_BOOTTIME,

    /** Legacy/Limited HALs emit CLOCK_MONOTONIC (System.nanoTime()), which drifts after sleep. */
    MONOTONIC_UNKNOWN,
}

data class TimestampPair(
    val publishTimeNs: Long,
    val logTimeNs: Long,
    val wallClockOffsetNs: Long,
)

/**
 * Unified monotonic nanosecond clock domain (CLOCK_BOOTTIME) for multi-modal sensor sync.
 * Automatically bridges CLOCK_MONOTONIC camera timestamps into CLOCK_BOOTTIME when HAL reports UNKNOWN.
 */
class TimeSyncClock(
    private val boottimeNsProvider: () -> Long = { System.nanoTime() },
    private val monotonicNsProvider: () -> Long = { System.nanoTime() },
    private val wallClockMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val initialBoottimeNs: Long = boottimeNsProvider()
    val wallClockOffsetNs: Long = wallClockMsProvider() * 1_000_000L - initialBoottimeNs

    private val boottimeMinusMonotonicNs = AtomicLong(
        boottimeNsProvider() - monotonicNsProvider(),
    )

    fun nowBoottimeNs(): Long = boottimeNsProvider()

    fun nowPair(publishTimeNs: Long = boottimeNsProvider()): TimestampPair = TimestampPair(
        publishTimeNs = publishTimeNs,
        logTimeNs = boottimeNsProvider(),
        wallClockOffsetNs = wallClockOffsetNs,
    )

    /**
     * Re-samples the offset between CLOCK_BOOTTIME and CLOCK_MONOTONIC using a low-jitter bracket.
     * Call periodically (e.g. every few seconds or on resume) on devices with MONOTONIC_UNKNOWN camera HALs.
     */
    fun recalibrateMonotonicOffset(): Long {
        val b1 = boottimeNsProvider()
        val m = monotonicNsProvider()
        val b2 = boottimeNsProvider()
        val midBoot = b1 + (b2 - b1) / 2L
        val measuredOffset = midBoot - m
        boottimeMinusMonotonicNs.set(measuredOffset)
        return measuredOffset
    }

    /**
     * Converts a raw camera frame timestamp into the unified CLOCK_BOOTTIME domain.
     */
    fun normalizeCameraTimestampNs(rawTimestampNs: Long, source: CameraTimestampSource): Long = when (source) {
        CameraTimestampSource.REALTIME_BOOTTIME -> rawTimestampNs
        CameraTimestampSource.MONOTONIC_UNKNOWN -> rawTimestampNs + boottimeMinusMonotonicNs.get()
    }

    /**
     * Converts a CLOCK_BOOTTIME timestamp to approximate Unix epoch nanoseconds using the boot-time wall offset.
     */
    fun toWallClockNs(boottimeNs: Long): Long = boottimeNs + wallClockOffsetNs

    companion object {
        fun toFoxgloveTime(timeNs: Long): FoxgloveTime {
            val sec = Math.floorDiv(timeNs, 1_000_000_000L)
            val nsec = Math.floorMod(timeNs, 1_000_000_000L)
            return FoxgloveTime(sec = sec, nsec = nsec)
        }
    }
}
