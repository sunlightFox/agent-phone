package dev.agentphone.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualOpenFallbackTest {
    @Test fun fallbackDecisionSeparatesHostSignatureInstallerAndUnavailable() {
        assertEquals(ManualFallbackDecision.OPEN_HOST, manualFallbackDecision(true, true, false))
        assertEquals(ManualFallbackDecision.SIGNATURE_MISMATCH, manualFallbackDecision(true, false, true))
        assertEquals(ManualFallbackDecision.INSTALL_ARCHIVE, manualFallbackDecision(false, true, true))
        assertEquals(ManualFallbackDecision.UNAVAILABLE, manualFallbackDecision(false, true, false))
    }

    @Test fun englishEngineTextKeepsOriginalCodeAndMessageInChineseExplanation() {
        val message = engineErrorMessage("ENGINE_UNAVAILABLE", "No guest kernel is configured")
        assertTrue(message.contains("ENGINE_UNAVAILABLE"))
        assertTrue(message.contains("No guest kernel is configured"))
        assertTrue(message.contains("容器 guest 内核"))
    }
}
