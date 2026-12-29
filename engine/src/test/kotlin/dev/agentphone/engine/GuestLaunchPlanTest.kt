package dev.agentphone.engine

import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.guest.GuestLaunchPlan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestLaunchPlanTest {
    @get:Rule val temp = TemporaryFolder()
    private val entryName = "dev.agentphone.engine.guestprobe.ProbeGuestEntry"

    @Test
    fun rejectsHostReferenceMissingBaseInvalidClassAndEscapingDataDirectory() {
        val host = installed(PackageSource.HOST_REFERENCE)
        reject(host, entryName, OpenMode.MANUAL_FOREGROUND, null, dataDir(host), InstallErrorCode.SOURCE_UNAVAILABLE)
        val missing = installed(apk = File(temp.root, "absent.apk"))
        reject(missing, entryName, OpenMode.MANUAL_FOREGROUND, null, dataDir(missing), InstallErrorCode.SOURCE_UNAVAILABLE)
        val valid = installed()
        reject(valid, "SimpleName", OpenMode.MANUAL_FOREGROUND, null, dataDir(valid), InstallErrorCode.INVALID_PACKAGE)
        reject(valid, "bad-name.Entry", OpenMode.MANUAL_FOREGROUND, null, dataDir(valid), InstallErrorCode.INVALID_PACKAGE)
        reject(valid, entryName, OpenMode.MANUAL_FOREGROUND, null, File(temp.root, "data-spaces/other/id"), InstallErrorCode.INVALID_PACKAGE)
    }

    @Test
    fun rejectsInvalidDisplayRulesAndAcceptsManualAndExplicitOffscreen() {
        val valid = installed()
        reject(valid, entryName, OpenMode.AGENT_OFFSCREEN, null, dataDir(valid), InstallErrorCode.UNSUPPORTED_MODE)
        reject(valid, entryName, OpenMode.AGENT_OFFSCREEN, 0, dataDir(valid), InstallErrorCode.UNSUPPORTED_MODE)
        reject(valid, entryName, OpenMode.MANUAL_FOREGROUND, 4, dataDir(valid), InstallErrorCode.UNSUPPORTED_MODE)
        assertTrue(GuestLaunchPlan.create(valid, entryName, OpenMode.MANUAL_FOREGROUND, null, temp.root, dataDir(valid)) is GuestLaunchPlan.Result.Ready)
        val offscreen = GuestLaunchPlan.create(valid, entryName, OpenMode.AGENT_OFFSCREEN, 4, temp.root, dataDir(valid))
        assertEquals(4, (offscreen as GuestLaunchPlan.Result.Ready).launch.displayId)
    }

    private fun reject(
        installed: InstalledPackage, entry: String?, mode: OpenMode, display: Int?, dataDir: File, code: InstallErrorCode,
    ) {
        val result = GuestLaunchPlan.create(installed, entry, mode, display, temp.root, dataDir)
        assertTrue("Expected rejection, got $result", result is GuestLaunchPlan.Result.Rejected)
        assertEquals(code, (result as GuestLaunchPlan.Result.Rejected).code)
    }

    private fun dataDir(installed: InstalledPackage) = File(temp.root, "data-spaces/${installed.appId}/${installed.dataSpaceId}")

    private fun installed(
        source: PackageSource = PackageSource.IMPORTED_FILES,
        apk: File = File.createTempFile("guest", ".apk", temp.root),
    ) = InstalledPackage(
        AppId("cooperative-probe"), PackageIdentity("dev.agentphone.probe", 1, "1", setOf("a".repeat(64))),
        ApkArtifact(ApkRole.BASE, null, apk.absolutePath, apk.length()), emptyList(), source, 1, 1, "probe-data",
    )
}
