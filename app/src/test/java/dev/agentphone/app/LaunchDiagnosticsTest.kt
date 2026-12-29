package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapSource
import dev.agentphone.contracts.IconSource
import dev.agentphone.contracts.LaunchResult
import org.junit.Assert.assertNull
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

    @Test fun missingRecordShowsUnavailableFieldsAndNextStep() {
        val id = AppId("browser.chrome")
        val failure = requireNotNull(launchDiagnostic(null, LaunchResult.NotReady(id, "仍在校验")))
        assertTrue(failure.body.contains("source：无"))
        assertTrue(failure.body.contains("baseApkPath：无"))
        assertTrue(failure.body.contains("包名：无"))
        assertTrue(failure.body.contains("下一步"))
    }

    @Test fun manualGuestFailuresIncludeCodeInTitleAndCopyableContextForEverySource() {
        val id = AppId("market.qqdownloader")
        val pkg = "com.tencent.android.qqdownloader"
        val raw = "原始原因\n" + "details ".repeat(500)
        for (source in BootstrapSource.entries.filterNot { it == BootstrapSource.LOCAL_RUNTIME }) {
            val record = CatalogRecord(id, "应用宝", IconSource.PackageIcon(pkg), 2, source, pkg,
                baseApkPath = "/data/base.apk", splitApkPaths = listOf("/data/split.apk"))
            for (code in listOf("ENGINE_UNAVAILABLE", "UNSUPPORTED_MODE", "SIGNING_MISMATCH", "LAUNCH_EXCEPTION")) {
                val diagnostic = requireNotNull(launchDiagnostic(record, LaunchResult.Failed(id, code, raw)))
                assertTrue(diagnostic.title.contains(record.displayName))
                assertTrue(diagnostic.title.contains(code))
                for (field in listOf(record.displayName, code, raw, source.name, pkg, "/data/base.apk", "/data/split.apk", "下一步：请")) {
                    assertTrue(diagnostic.body.contains(field))
                }
            }
        }
        assertNull(launchDiagnostic(null, LaunchResult.Accepted(id)))
    }

    @Test fun englishEngineTextKeepsOriginalCodeAndMessageInChineseExplanation() {
        val message = engineErrorMessage("ENGINE_UNAVAILABLE", "No guest kernel is configured")
        assertTrue(message.contains("ENGINE_UNAVAILABLE"))
        assertTrue(message.contains("No guest kernel is configured"))
        assertTrue(message.contains("容器 guest 内核"))
    }
}
