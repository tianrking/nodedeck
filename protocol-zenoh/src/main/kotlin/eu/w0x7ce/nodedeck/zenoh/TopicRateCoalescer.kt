package eu.w0x7ce.nodedeck.zenoh

import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-topic rate limiter with latest-value coalescing.
 *
 * When messages arrive faster than `minIntervalMs` for a topic:
 * - The first eligible envelope is emitted immediately.
 * - Subsequent envelopes within the interval are held as a single pending slot (latest wins);
 *   every superseded envelope triggers [onDropped].
 * - Once the interval elapses, the latest coalesced envelope is flushed automatically so the
 *   downstream observer always converges to the most recent state.
 */
class TopicRateCoalescer(
    private val minIntervalProvider: (topic: String) -> Long,
    private val scope: CoroutineScope,
    private val onDropped: () -> Unit,
    private val onEmit: suspend (NodeEnvelope) -> Unit,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class TopicSlot {
        val lock = Any()
        var lastEmitMs: Long = Long.MIN_VALUE
        var pending: NodeEnvelope? = null
        var flushJob: Job? = null
    }

    private val slots = ConcurrentHashMap<String, TopicSlot>()

    suspend fun submit(envelope: NodeEnvelope) {
        val minIntervalMs = minIntervalProvider(envelope.topic)
        if (minIntervalMs <= 0L) {
            onEmit(envelope)
            return
        }

        val slot = slots.computeIfAbsent(envelope.topic) { TopicSlot() }
        var emitImmediately = false
        var superseded = false

        synchronized(slot.lock) {
            val now = nowMs()
            val elapsed = if (slot.lastEmitMs == Long.MIN_VALUE) {
                Long.MAX_VALUE
            } else {
                now - slot.lastEmitMs
            }

            if (elapsed >= minIntervalMs && slot.pending == null) {
                slot.lastEmitMs = now
                emitImmediately = true
            } else {
                if (slot.pending != null) {
                    superseded = true
                }
                slot.pending = envelope
                val jobActive = slot.flushJob?.isActive == true
                if (!jobActive) {
                    val waitMs = (minIntervalMs - elapsed).coerceAtLeast(1L)
                    slot.flushJob = scope.launch {
                        flushLoop(slot, minIntervalMs, waitMs)
                    }
                }
            }
        }

        if (superseded) {
            onDropped()
        }
        if (emitImmediately) {
            onEmit(envelope)
        }
    }

    private suspend fun flushLoop(slot: TopicSlot, minIntervalMs: Long, initialWaitMs: Long) {
        delay(initialWaitMs)
        while (true) {
            var next: NodeEnvelope? = null
            var extraWaitMs = 0L

            synchronized(slot.lock) {
                val pending = slot.pending
                if (pending == null) {
                    slot.flushJob = null
                    return
                }
                val now = nowMs()
                val elapsed = if (slot.lastEmitMs == Long.MIN_VALUE) {
                    Long.MAX_VALUE
                } else {
                    now - slot.lastEmitMs
                }
                if (elapsed >= minIntervalMs) {
                    slot.pending = null
                    slot.lastEmitMs = now
                    next = pending
                } else {
                    extraWaitMs = (minIntervalMs - elapsed).coerceAtLeast(1L)
                }
            }

            if (next != null) {
                onEmit(next!!)
                val nextWaitMs = synchronized(slot.lock) {
                    if (slot.pending == null) {
                        slot.flushJob = null
                        return
                    }
                    val elapsed = nowMs() - slot.lastEmitMs
                    (minIntervalMs - elapsed).coerceAtLeast(1L)
                }
                delay(nextWaitMs)
            } else {
                delay(extraWaitMs)
            }
        }
    }

    fun cancelAll() {
        for (slot in slots.values) {
            synchronized(slot.lock) {
                slot.flushJob?.cancel()
                slot.flushJob = null
                slot.pending = null
            }
        }
        slots.clear()
    }
}
