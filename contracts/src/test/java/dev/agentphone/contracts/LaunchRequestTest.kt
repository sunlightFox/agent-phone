package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchRequestTest {
    @Test
    fun everyResultRetainsTheRequestedAppId() {
        val request = LaunchRequest(AppId("guest.example"), LaunchOrigin.MANUAL_DESKTOP)
        val id = request.appId
        val outcomes = listOf(
            LaunchResult.Accepted(id),
            LaunchResult.NotReady(id, "Preparing"),
            LaunchResult.Unsupported(id, "No backend"),
            LaunchResult.Failed(id, "TIMEOUT", "Timed out"),
        )
        outcomes.forEach { assertEquals(id, it.appId) }
    }
}
