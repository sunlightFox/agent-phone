package dev.agentphone.offscreen

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.concurrent.atomic.AtomicLong

internal data class DiagLine(val stage: String, val detail: String, val critical: Boolean)

/** Bounded, non-blocking producer queue. Ordinary diagnostics leave room for
 * session lifecycle records so a burst of informational lines cannot crowd
 * out launch/failure/readiness stages. */
internal class DiagQueue(private val capacity: Int = 512, private val criticalReserve: Int = 64) {
    private val lines = ArrayBlockingQueue<DiagLine>(capacity)
    private val pendingCritical = AtomicReferenceArray<DiagLine>(4)
    private val dropped = AtomicLong()

    init { require(capacity > 0 && criticalReserve in 0 until capacity) }

    @Synchronized fun offer(line: DiagLine): Boolean {
        if (!line.critical) {
            val accepted = lines.size < capacity - criticalReserve && lines.offer(line)
            if (!accepted) dropped.incrementAndGet()
            return accepted
        }
        if (lines.offer(line)) return true
        val key = when {
            line.detail.contains("stage=session_failed") -> 3
            line.detail.contains("stage=session_ready") -> 2
            line.detail.contains("stage=frame_check") -> 1
            else -> 0
        }
        if (pendingCritical.getAndSet(key, line) != null) dropped.incrementAndGet()
        return true
    }

    fun takeBatch(limit: Int, waitMs: Long): List<DiagLine> {
        val batchLimit = limit.coerceAtLeast(1)
        val result = ArrayList<DiagLine>(batchLimit)
        // Critical fallback entries can outlive the ordinary queue. Check them
        // after the bounded wait as well, or the writer can sleep forever once
        // the ordinary queue has drained.
        lines.poll(waitMs, TimeUnit.MILLISECONDS)?.let(result::add)
        if (result.isNotEmpty()) lines.drainTo(result, batchLimit - result.size)
        for (index in 0 until pendingCritical.length()) {
            if (result.size >= batchLimit) break
            pendingCritical.getAndSet(index, null)?.let(result::add)
        }
        return result
    }

    fun takeDropped(): Long = dropped.getAndSet(0)
    fun droppedCount(): Long = dropped.get()
}
