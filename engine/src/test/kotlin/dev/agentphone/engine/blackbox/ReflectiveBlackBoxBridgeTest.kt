package dev.agentphone.engine.blackbox

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReflectiveBlackBoxBridgeTest {
    @Test
    fun absentEntryPointFailsClosedForEveryOperation() {
        val bridge = ReflectiveBlackBoxBridge()
        val installed = InstalledPackage(
            AppId("probe"),
            PackageIdentity("dev.agentphone.probe", 1, null, setOf("a".repeat(64))),
            ApkArtifact(ApkRole.BASE, null, "/tmp/probe.apk", 1),
            emptyList(),
            PackageSource.IMPORTED_FILES,
            1,
            1,
            "probe-data",
        )
        assertFalse(bridge.isAvailable())
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (bridge.install(installed) as EngineResult.Failed).code)
        assertEquals(
            InstallErrorCode.ENGINE_UNAVAILABLE,
            (bridge.launch(installed.appId, OpenMode.MANUAL_FOREGROUND, null) as OpenResult.Failed).code,
        )
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (bridge.stop(installed.appId) as EngineResult.Failed).code)
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, (bridge.revoke(installed.appId) as EngineResult.Failed).code)
    }
}
