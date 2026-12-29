package dev.agentphone.desktop

import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapError
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapSnapshot
import dev.agentphone.contracts.BootstrapState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapProgressTest {
    private val ready = BootstrapState(AppId("a"), BootstrapPhase.READY)
    private val removed = BootstrapState(AppId("b"), BootstrapPhase.USER_REMOVED)

    @Test
    fun emptyAndCompletedSnapshotsHaveNoProgressArea() {
        assertFalse(showBootstrapArea(BootstrapSnapshot(emptyList())))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(ready))))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(removed))))
        assertFalse(showBootstrapArea(BootstrapSnapshot(listOf(ready, removed))))
    }

    @Test
    fun unfinishedItemsKeepAreaVisibleEvenWithUnknownProgressOrPermanentFailure() {
        for (phase in BootstrapPhase.entries) {
            if (phase == BootstrapPhase.READY || phase == BootstrapPhase.USER_REMOVED) continue
            val error = when (phase) {
                BootstrapPhase.FAILED, BootstrapPhase.NEEDS_USER, BootstrapPhase.WAITING_NETWORK ->
                    BootstrapError("blocked", "暂不可用", retryable = phase != BootstrapPhase.FAILED)
                else -> null
            }
            val state = BootstrapState(AppId("c"), phase, error = error)
            assertTrue(phase.name, showBootstrapArea(BootstrapSnapshot(listOf(ready, removed, state))))
        }
    }

    @Test
    fun builtInNamesAndUnknownFallbackAreStable() {
        assertEquals("DeepSeek Harness", bootstrapDisplayName(AppId("builtin.dsh")))
        assertEquals("Chrome", bootstrapDisplayName(AppId("browser.chrome")))
        assertEquals("应用宝", bootstrapDisplayName(AppId("market.qqdownloader")))
        assertEquals("custom.app", bootstrapDisplayName(AppId("custom.app")))
    }

    @Test
    fun downloadProgressFormatsPercentAndMegabytes() {
        assertEquals("25%（已下载 1.0/4.0 MB）", formatDownloadProgress(0.25f, 1L * 1024 * 1024, 4L * 1024 * 1024))
        assertEquals("100%", formatDownloadProgress(1f, null, null))
        assertEquals("0.0", formatMegabytes(0))
        assertEquals("1.5", formatMegabytes(1_572_864))
    }
}
