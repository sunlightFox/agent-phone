package dev.agentphone.engine.blackbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackbox.utils.NativeCrashEvidence

class NativeCrashEvidenceTest {
    @Test
    fun extractsNativeSignalsFromDescriptionAndTrace() {
        assertEquals("SIGSEGV", NativeCrashEvidence.signal("Fatal signal 11 (SIGSEGV), code 1"))
        assertEquals("SIGABRT", NativeCrashEvidence.signal("tombstone: SIGABRT in libchrome.so"))
        assertTrue(NativeCrashEvidence.isNativeReason(5))
        assertTrue(NativeCrashEvidence.isNativeEvidence(2, "signal 31 (SIGSYS)"))
    }

    @Test
    fun traceSummaryKeepsSignalThreadAndChromeFrameBounded() {
        val trace = """
            signal 11 (SIGSEGV)
            thread: 42 (Chrome_IOThread)
            #00 pc 00012345 /data/app/lib/arm64/libchrome.so
            unrelated line
        """.trimIndent()
        val summary = NativeCrashEvidence.summarizeTrace(trace)
        assertTrue(summary.contains("SIGSEGV"))
        assertTrue(summary.contains("libchrome.so"))
        assertEquals("#00_pc_00012345_/data/app/lib/arm64/libchrome.so", NativeCrashEvidence.libraryFrame(trace))
        assertEquals("00012345", NativeCrashEvidence.libraryOffset(trace))
        assertEquals("Chrome_IOThread", NativeCrashEvidence.threadName(trace))
        assertTrue(summary.length <= 4096)
    }
}
