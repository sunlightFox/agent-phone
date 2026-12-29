package dev.agentphone.offscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagQueueTest {
    @Test fun readinessWaitBackoffIsBoundedByRemainingDeadline() {
        assertEquals(20L, waitPollDelayMs(0, 5_000))
        assertEquals(40L, waitPollDelayMs(1, 5_000))
        assertEquals(80L, waitPollDelayMs(2, 5_000))
        assertEquals(200L, waitPollDelayMs(9, 5_000))
        assertEquals(7L, waitPollDelayMs(4, 7))
        assertEquals(1L, waitPollDelayMs(4, 0))
    }

    @Test fun ordinaryLinesLeaveReservedCapacityForLifecycleStages() {
        val queue = DiagQueue(capacity = 4, criticalReserve = 2)
        assertTrue(queue.offer(DiagLine("info", "one", false)))
        assertTrue(queue.offer(DiagLine("info", "two", false)))
        assertFalse(queue.offer(DiagLine("info", "three", false)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=launch", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=session_ready", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=session_failed", true)))
        assertEquals(1L, queue.droppedCount())
        assertEquals(5, queue.takeBatch(8, 1).size)
    }

    @Test fun batchDrainResetsVisibleDropCounter() {
        val queue = DiagQueue(capacity = 2, criticalReserve = 1)
        assertTrue(queue.offer(DiagLine("offscreen", "stage=launch", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=session_ready", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=session_failed", true)))
        assertEquals(0L, queue.takeDropped())
        val batch = queue.takeBatch(8, 1)
        assertEquals(3, batch.size)
        assertTrue(batch.any { it.detail.contains("stage=session_failed") })
    }

    @Test fun criticalFallbackDrainsAfterOrdinaryQueueBecomesEmpty() {
        val queue = DiagQueue(capacity = 2, criticalReserve = 0)
        assertTrue(queue.offer(DiagLine("offscreen", "stage=window_wait app=one", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=window_wait app=two", true)))
        assertTrue(queue.offer(DiagLine("offscreen", "stage=launch app=three", true)))

        val ordinary = queue.takeBatch(2, 1)
        assertEquals(2, ordinary.size)
        // The next call has no ordinary line to wake it. Fallback stage still
        // needs to be delivered to the asynchronous file writer.
        val fallback = queue.takeBatch(2, 1)
        assertEquals(1, fallback.size)
        assertEquals("stage=launch app=three", fallback.single().detail)
    }
}
