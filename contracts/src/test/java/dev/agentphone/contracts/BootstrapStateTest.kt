package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapStateTest {
    private val acquiring = BootstrapState(AppId("first"), BootstrapPhase.ACQUIRING)
    private val ready = BootstrapState(AppId("second"), BootstrapPhase.READY)

    @Test
    fun reportsFractionOnlyForKnownLength() {
        assertEquals(BootstrapSource.HOST_REFERENCE, acquiring.source)
        assertNull(acquiring.progressFraction)
        assertThrows(IllegalArgumentException::class.java) { acquiring.copy(progressFraction = 0f) }
        for (bytes in listOf(0L, 50L, 100L)) {
            val fraction = bytes / 100f
            val state = acquiring.copy(progressFraction = fraction, downloadedBytes = bytes, totalBytes = 100)
            assertEquals(fraction, state.progressFraction)
        }
        for (fraction in listOf(-0.01f, 1.01f, Float.NaN)) {
            assertThrows(IllegalArgumentException::class.java) {
                acquiring.copy(progressFraction = fraction, totalBytes = 100)
            }
        }
    }

    @Test
    fun recordsExplicitBootstrapSource() {
        val preinstalled = acquiring.copy(source = BootstrapSource.PREINSTALLED_PACKAGE)
        assertEquals(BootstrapSource.PREINSTALLED_PACKAGE, preinstalled.source)
    }

    @Test
    fun rejectsInvalidByteCountsAndAttempt() {
        assertThrows(IllegalArgumentException::class.java) { acquiring.copy(downloadedBytes = -1) }
        assertThrows(IllegalArgumentException::class.java) { acquiring.copy(totalBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { acquiring.copy(attempt = -1) }
    }

    @Test
    fun blockedItemsRequireReasonAndRemainIncomplete() {
        val error = BootstrapError("SOURCE", "Source unavailable", retryable = true)
        for (phase in listOf(BootstrapPhase.FAILED, BootstrapPhase.NEEDS_USER, BootstrapPhase.WAITING_NETWORK)) {
            assertThrows(IllegalArgumentException::class.java) { acquiring.copy(phase = phase) }
            val blocked = acquiring.copy(phase = phase, error = error, attempt = 1)
            val snapshot = BootstrapSnapshot(listOf(ready, blocked))
            assertFalse(snapshot.isComplete)
            assertEquals(error, snapshot.stateFor(BootstrapRetryRequest(blocked.appId).appId)?.error)
        }
    }

    @Test
    fun onlyReadyAndUserRemovedCountAsComplete() {
        assertTrue(BootstrapSnapshot(emptyList()).isComplete)
        assertTrue(BootstrapSnapshot(listOf(ready)).isComplete)
        val removed = acquiring.copy(phase = BootstrapPhase.USER_REMOVED)
        assertTrue(BootstrapSnapshot(listOf(removed, ready)).isComplete)
        for (phase in listOf(BootstrapPhase.PENDING, BootstrapPhase.ACQUIRING, BootstrapPhase.VERIFYING, BootstrapPhase.PREPARING)) {
            assertFalse(BootstrapSnapshot(listOf(ready, acquiring.copy(phase = phase))).isComplete)
        }
    }

    @Test
    fun statesAreUniqueAndIndependentOfProducerMutations() {
        assertThrows(IllegalArgumentException::class.java) {
            BootstrapSnapshot(listOf(acquiring, acquiring.copy(attempt = 2)))
        }
        val source = mutableListOf(acquiring)
        val snapshot = BootstrapSnapshot(source)
        source.clear()
        assertEquals(listOf(acquiring), snapshot.states)
        assertEquals(acquiring, snapshot.stateFor(acquiring.appId))
        assertNull(snapshot.stateFor(ready.appId))
        assertFalse(snapshot.isComplete)
        assertThrows(UnsupportedOperationException::class.java) {
            (snapshot.states as MutableList).clear()
        }
    }
}
