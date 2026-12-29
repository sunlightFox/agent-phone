package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapSource
import dev.agentphone.contracts.IconSource
import dev.agentphone.contracts.LaunchResult
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchDiagnosticsTest {
    @Test fun longFailureMessageAndAllSourceFieldsArePreserved() {
        val record = CatalogRecord(AppId("browser.chrome"), "Chrome", IconSource.BuiltIn("dsh"),
            1, BootstrapSource.PREINSTALLED_PACKAGE, "com.android.chrome", baseApkPath = "/private/chrome/base.apk")
        val longMessage = "完整错误信息".repeat(500)
        val diagnostic = requireNotNull(launchDiagnostic(record,
            LaunchResult.Failed(record.appId, "SOURCE_UNAVAILABLE", longMessage)))
        assertTrue(diagnostic.body.contains("Chrome"))
        assertTrue(diagnostic.body.contains("SOURCE_UNAVAILABLE"))
        assertTrue(diagnostic.body.contains(longMessage))
        assertTrue(diagnostic.body.contains("browser.chrome"))
        assertTrue(diagnostic.body.contains("PREINSTALLED_PACKAGE"))
        assertTrue(diagnostic.body.contains("/private/chrome/base.apk"))
        assertTrue(diagnostic.body.contains("com.android.chrome"))
        assertTrue(diagnostic.body.endsWith("包名：com.android.chrome"))
    }

    @Test fun missingRecordShowsUnavailableFieldsAndInstallerIsClearlyDistinguished() {
        val id = AppId("browser.chrome")
        val failure = requireNotNull(launchDiagnostic(null, LaunchResult.NotReady(id, "仍在校验")))
        assertTrue(failure.body.contains("source：无"))
        assertTrue(failure.body.contains("baseApkPath：无"))
        assertTrue(failure.body.contains("包名：无"))
        val installer = requireNotNull(launchDiagnostic(null,
            LaunchResult.Accepted(id, dev.agentphone.contracts.LaunchPath.SYSTEM_INSTALLER)))
        assertTrue(installer.installerNotice)
        assertTrue(installer.body.contains("系统安装器"))
        assertTrue(installer.body.contains("不代表容器 guest 已打开"))
    }
}
