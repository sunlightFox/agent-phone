package dev.agentphone.app

import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.LaunchOrigin
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidDesktopEntryRouterTest {
    @Test
    fun missingBackendReportsUnsupportedForEveryOriginAndApp() {
        val router = AndroidDesktopEntryRouter()
        for (origin in LaunchOrigin.entries) {
            for (appId in listOf(AppId("builtin.dsh"), AppId("guest.example"))) {
                val result = router.route(LaunchRequest(appId, origin))
                assertEquals(appId, result.appId)
                assertTrue(result is LaunchResult.Unsupported && result.reason.isNotBlank())
            }
        }
    }
}
