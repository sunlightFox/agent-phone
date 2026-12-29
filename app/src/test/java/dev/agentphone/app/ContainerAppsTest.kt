package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.bridge.InstallStatus
import dev.agentphone.catalog.*
import dev.agentphone.contracts.*
import dev.agentphone.engine.api.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ContainerAppsTest {
    @get:Rule val temp = TemporaryFolder()
    private val worker = Executors.newSingleThreadExecutor()
    private val store = CatalogStore()
    private val pkg = "org.example.Mixed_App"
    private val id = appIdForPackage(pkg)
    private val signer = "a".repeat(64)
    private val host = HostPackageInfo(pkg, "示例", "1.0", 10, "/host/base.apk", emptyList(), signer, emptySet())
    private var visible = true
    private var registered: InstalledPackage? = null
    private var published = true
    private var publishHost = true
    private var reject = false
    private var failedRevoke = false
    private var accepted = false
    private var closeCount = 0
    private var windows = 0
    private var window: SessionInfo? = null
    private var sessionExpired = false
    private var allowWindow = false
    private var lastRequest: InstallRequest? = null
    private val engine = object : ManagedEngine {
        override fun status(appId: AppId): EngineStatus {
            val installed = registered?.takeIf { published && it.appId == appId } ?: return EngineStatus.NotRegistered
            return EngineStatus.Registered(RegistryEntry(installed, RegistryState.AVAILABLE))
        }

        override fun install(request: InstallRequest): InstallResult {
            lastRequest = request
            if (reject) return InstallResult.Rejected(InstallErrorCode.SIGNING_MISMATCH, "证书不符")
            val name = (request as? InstallRequest.HostReference)?.packageName ?: pkg
            val files = request is InstallRequest.ImportedFiles
            val installed = InstalledPackage(
                request.appId, PackageIdentity(name, 10, "1.0", setOf(signer)),
                ApkArtifact(ApkRole.BASE, null, "/published/base.apk", 10),
                if (files) listOf(ApkArtifact(ApkRole.SPLIT, "lang", "/published/lang.apk", 8)) else emptyList(),
                if (files) PackageSource.IMPORTED_FILES else PackageSource.HOST_REFERENCE, 1, 0, "test",
            )
            registered = installed
            return InstallResult.Installed(installed)
        }

        override fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult {
            assertEquals(OpenMode.AGENT_OFFSCREEN, mode)
            assertEquals(DisplayLease(appId, 1, 42, 1), displayLease)
            return if (accepted) OpenResult.Accepted(appId, 1)
            else OpenResult.Failed(appId, InstallErrorCode.ENGINE_UNAVAILABLE, "无 guest 内核")
        }

        override fun close(appId: AppId): EngineResult {
            closeCount++
            return EngineResult.Completed
        }

        override fun revoke(appId: AppId): EngineResult {
            if (failedRevoke) return EngineResult.Failed(InstallErrorCode.IO_FAILURE, "撤销失败")
            registered = null
            return EngineResult.Completed
        }
    }

    private val sessions = object : OffscreenSessionManager {
        override fun open(request: OpenSessionRequest): PortResult<SessionInfo> {
            val lease = SessionLease(SessionId("s"), 1)
            val opened = engine.open(request.appId, OpenMode.AGENT_OFFSCREEN,
                DisplayLease(request.appId, 1, 42, lease.epoch))
            if (opened is OpenResult.Failed) return PortResult(code = ErrorCode.ENGINE_UNAVAILABLE, message = opened.message)
            windows++
            if (!allowWindow) return PortResult(code = ErrorCode.NOT_READY)
            window = SessionInfo(lease, request.appId, SessionState.READY, "w", 42)
            return PortResult(window)
        }
        override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
            window = window?.copy(state = SessionState.CLOSED)
            return PortResult(Unit)
        }
        override fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo> {
            if (sessionExpired) return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "guest process exited")
            val current = window?.takeIf { it.lease == lease }
                ?: return PortResult(code = ErrorCode.SESSION_EXPIRED, message = "Lease expired")
            return PortResult(current)
        }
    }
    private val apps = ContainerApps(
        store, engine,
        sessions, { window }, worker, "org.container", { host.copy(packageName = it).takeIf { visible } }, { host }, { signer },
        { if (publishHost) ready(it) }, { store.markUserRemoved(it) },
    )
    private val auto = AppInstallRequest(pkg, null, InstallSource.AUTO, emptyList(), 5000)

    @After fun shutdown() {
        worker.shutdownNow()
    }

    private fun ready(record: CatalogRecord) {
        store.upsert(record.copy(ready = true), BootstrapState(record.appId, BootstrapPhase.READY, source = record.source))
    }

    @Test fun packageIdsAreStableCaseSensitiveAndKeepBuiltIns() {
        assertEquals(id, appIdForPackage(pkg))
        assertEquals(AppId("guest.org.example.app"), appIdForPackage("org.example.app"))
        assertNotEquals(id, appIdForPackage(pkg.lowercase()))
        assertEquals(BuiltInApps.CHROME.appId, appIdForPackage(requireNotNull(BuiltInApps.CHROME.packageName)))
        assertEquals(BuiltInApps.QQ_DOWNLOADER.appId, appIdForPackage(requireNotNull(BuiltInApps.QQ_DOWNLOADER.packageName)))
        assertThrows(IllegalArgumentException::class.java) { appIdForPackage("../app") }
    }

    @Test fun registrationIsIndependentFromOpeningAndCanBeReadBack() {
        assertEquals(ErrorCode.NOT_INSTALLED, apps.open(null, pkg, 5000).code)
        assertEquals(ErrorCode.NOT_READY, apps.open(BuiltInApps.CHROME.appId, null, 5000).code)
        val result = apps.install(auto)
        assertEquals(InstallStatus.INSTALLED, result.status)
        assertEquals(id, result.appId)
        assertEquals(result, apps.installStatus(result.installId, 1000).value)
        assertEquals(InstallRequest.HostReference(pkg, id), lastRequest)
        val record = requireNotNull(store.record(id))
        assertEquals(IconSource.PackageIcon(pkg, apkPath = "/published/base.apk"), record.iconSource)
        assertTrue(record.sortOrder > BuiltInApps.all.maxOf { it.sortOrder })
        assertEquals(id, store.snapshot().entries.single().appId)
        val listed = apps.list(1000).value.orEmpty()
        assertTrue(listed.any { it.appId == id && it.ready && it.packageName == pkg })
        assertTrue(listed.any { it.isSelf && it.appId == BuiltInAppIds.DSH })
        assertTrue(listed.any { !it.ready && it.state == "PENDING" })
        val failed = apps.open(null, pkg, 5000)
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, failed.code)
        assertNull(failed.value)
        assertEquals(0, windows)
        accepted = true
        assertEquals(ErrorCode.NOT_READY, apps.open(id, null, 5000).code)
        assertEquals(1, closeCount)
        allowWindow = true
        assertEquals(SessionState.READY, apps.open(id, null, 5000).value?.state)
        assertEquals("stopped", apps.stop(id, 5000).value?.status)
        assertEquals(2, closeCount)
        assertEquals(SessionState.CLOSED, window?.state)
    }

    @Test fun appsListKeepsInstallReadinessSeparateFromDeadSessionProcess() {
        ready(CatalogRecord(id, "示例", IconSource.PackageIcon(pkg), 4, BootstrapSource.HOST_REFERENCE,
            packageName = pkg, versionName = "1.0", versionCode = 10))
        accepted = true
        allowWindow = true
        assertEquals(SessionState.READY, apps.open(id, null, 5000).value?.state)

        sessionExpired = true
        val app = requireNotNull(apps.list(1_000).value).single { it.appId == id }
        assertTrue(app.ready)
        assertEquals("CLOSED", app.sessionState)
        assertEquals(false, app.sessionProcessAlive)
    }

    @Test fun failedEngineOrMissingReadbackCannotPublishReady() {
        reject = true
        val rejected = apps.install(auto)
        assertEquals("SIGNING_MISMATCH", rejected.code)
        assertEquals(InstallStatus.FAILED, rejected.status)
        reject = false
        published = false
        val missing = apps.install(auto)
        assertEquals("UNKNOWN_OUTCOME", missing.code)
        assertEquals(InstallStatus.FAILED, missing.status)
        assertNull(store.record(id))
        assertEquals("NEEDS_USER", apps.install(auto.copy(packageName = "org.container")).code)
    }

    @Test fun engineRegistrationAloneDoesNotProveCatalogPublication() {
        val chrome = BuiltInApps.CHROME
        store.markUserRemoved(chrome.appId)
        publishHost = false
        val result = apps.install(auto.copy(packageName = chrome.packageName))
        assertTrue(engine.status(chrome.appId) is EngineStatus.Registered)
        assertEquals(InstallStatus.FAILED, result.status)
        assertEquals("UNKNOWN_OUTCOME", result.code)
        assertFalse(store.containerApps().any { it.appId == chrome.appId })
    }

    @Test fun explicitPathsAreInspectedAndPassedToEngineBaseFirst() {
        val base = temp.newFile("base.apk")
        val split = temp.newFile("split.apk")
        val request = auto.copy(packageName = null, source = InstallSource.APK_PATH,
            apkPaths = listOf(base.absolutePath, split.absolutePath))
        assertEquals("INVALID_PACKAGE", apps.install(request.copy(packageName = "other.app")).code)
        val bad = temp.newFile("bad.txt")
        assertEquals("SOURCE_UNAVAILABLE", apps.install(request.copy(apkPaths = listOf(bad.absolutePath))).code)
        assertNull(lastRequest)
        assertEquals(InstallStatus.INSTALLED, apps.install(request).status)
        assertEquals(InstallRequest.ImportedFiles(id, request.apkPaths), lastRequest)
        assertEquals("/published/base.apk", store.record(id)?.baseApkPath)
        assertEquals(listOf("/published/lang.apk"), store.record(id)?.splitApkPaths)
        assertEquals("apk_path", store.containerApps().single { it.appId == id }.source)
    }

    @Test fun missingHostAndNameOnlyUseActualMarketFailure() {
        visible = false
        ready(BuiltInApps.QQ_DOWNLOADER)
        for (request in listOf(auto, auto.copy(packageName = null, appName = "示例"))) {
            val outcome = apps.install(request)
            assertEquals(InstallStatus.NEEDS_UI_ACTION, outcome.status)
            assertEquals("ENGINE_UNAVAILABLE", outcome.code)
            assertEquals(BuiltInApps.QQ_DOWNLOADER.appId, outcome.targetAppId)
            assertNull(outcome.session)
            assertFalse(store.containerApps().any { it.appId == id })
        }
        ready(BuiltInApps.CHROME)
        val chrome = ContainerChrome(apps, sessions)
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, chrome.open(5000).code)
        accepted = true
        allowWindow = true
        val outcome = apps.install(auto.copy(source = InstallSource.CHROME))
        assertEquals(InstallStatus.NEEDS_UI_ACTION, outcome.status)
        assertEquals(BuiltInApps.CHROME.appId, outcome.session?.appId)
        assertEquals(ErrorCode.NOT_READY, chrome.navigate(requireNotNull(outcome.session).lease, "https://example.test", 5000).code)
    }

    @Test fun needsUiActionFollowsWindowAndCloseInvalidatesBothInstallIds() {
        ready(BuiltInApps.QQ_DOWNLOADER)
        accepted = true
        allowWindow = true
        val request = AppInstallRequest("com.sankuai.meituan", "美团", InstallSource.YINGYONGBAO, emptyList(), 5000)
        val first = apps.install(request)
        assertEquals(InstallStatus.NEEDS_UI_ACTION, first.status)
        assertNull(first.code)
        assertEquals(SessionState.READY, first.session?.state)
        assertEquals(BuiltInApps.QQ_DOWNLOADER.appId, first.session?.appId)
        // A second attempt reuses the open store session instead of USER_ACTIVE with no session.
        val second = apps.install(request)
        assertEquals(InstallStatus.NEEDS_UI_ACTION, second.status)
        assertEquals(first.session?.lease, second.session?.lease)
        // Window replacement is followed on lookup, not served from the snapshot.
        window = window?.copy(windowId = "w2")
        assertEquals("w2", apps.installStatus(first.installId, 1000).value?.session?.windowId)
        // After session_close both records report the real CLOSED state.
        sessions.close(requireNotNull(first.session).lease, 1000)
        for (installId in listOf(first.installId, second.installId)) {
            val status = requireNotNull(apps.installStatus(installId, 1000).value)
            assertEquals(InstallStatus.NEEDS_UI_ACTION, status.status)
            assertEquals("SESSION_CLOSED", status.code)
            assertEquals(SessionState.CLOSED, status.session?.state)
            assertNull(status.session?.windowId)
            assertTrue(status.nextSteps.any { it.contains("重新 app_install") })
            assertTrue(status.nextSteps.any { it.contains("勿再用旧") })
        }
        // A superseding session makes the old lease SESSION_EXPIRED; still CLOSED, never READY.
        window = SessionInfo(SessionLease(SessionId("other"), 2), BuiltInApps.CHROME.appId, SessionState.READY, "w3", 42)
        val expired = requireNotNull(apps.installStatus(first.installId, 1000).value)
        assertEquals(SessionState.CLOSED, expired.session?.state)
        assertNull(expired.session?.windowId)
    }

    @Test fun catalogReadbackResolvesNeedsUiActionAfterTakeoverInstall() {
        ready(BuiltInApps.QQ_DOWNLOADER)
        accepted = true
        allowWindow = true
        val pending = apps.install(AppInstallRequest(null, "示例", InstallSource.YINGYONGBAO, emptyList(), 5000))
        assertEquals(InstallStatus.NEEDS_UI_ACTION, pending.status)
        // Download taken over via a separate host_reference install.
        assertEquals(InstallStatus.INSTALLED, apps.install(auto).status)
        val resolved = requireNotNull(apps.installStatus(pending.installId, 1000).value)
        assertEquals(InstallStatus.INSTALLED, resolved.status)
        assertEquals(id, resolved.appId)
        assertNull(resolved.code)
        assertEquals(SessionState.READY, resolved.session?.state)
        assertTrue(resolved.nextSteps.any { it.contains("session_close") })
        sessions.close(requireNotNull(pending.session).lease, 1000)
        val afterClose = requireNotNull(apps.installStatus(pending.installId, 1000).value)
        assertEquals(InstallStatus.INSTALLED, afterClose.status)
        assertEquals(SessionState.CLOSED, afterClose.session?.state)
        assertNull(afterClose.session?.windowId)
        assertFalse(afterClose.nextSteps.any { it.contains("session_close") })
    }

    @Test fun downloadBlockedByOtherSessionRecoversWhenStoreOpens() {
        ready(BuiltInApps.QQ_DOWNLOADER)
        window = SessionInfo(SessionLease(SessionId("c"), 1), BuiltInApps.CHROME.appId, SessionState.READY, "wc", 42)
        val blocked = apps.install(AppInstallRequest("com.sankuai.meituan", "美团", InstallSource.YINGYONGBAO, emptyList(), 5000))
        assertEquals(InstallStatus.NEEDS_UI_ACTION, blocked.status)
        assertEquals("USER_ACTIVE", blocked.code)
        assertNull(blocked.session)
        assertTrue(blocked.nextSteps.any { it.contains("session_close") })
        window = window?.copy(state = SessionState.CLOSED)
        val closed = requireNotNull(apps.installStatus(blocked.installId, 1000).value)
        assertNull(closed.session)
        assertTrue(closed.nextSteps.any { it.contains("重新 app_install") })
        // Store opened separately afterwards: status attaches the live session.
        window = SessionInfo(SessionLease(SessionId("q"), 2), BuiltInApps.QQ_DOWNLOADER.appId, SessionState.READY, "wq", 42)
        val attached = requireNotNull(apps.installStatus(blocked.installId, 1000).value)
        assertNull(attached.code)
        assertEquals("wq", attached.session?.windowId)
        assertEquals(SessionState.READY, attached.session?.state)
    }

    @Test fun inProgressHandleSurvivesCompletionAndRevokeFailureKeepsCatalog() {
        val gate = CountDownLatch(1)
        worker.execute { gate.await() }
        val pending = apps.install(auto.copy(timeoutMillis = 100))
        assertEquals(InstallStatus.IN_PROGRESS, pending.status)
        assertEquals(pending, apps.installStatus(pending.installId, 100).value)
        gate.countDown()
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals(InstallStatus.INSTALLED, apps.installStatus(pending.installId, 100).value?.status)
        failedRevoke = true
        assertEquals("IO_FAILURE", apps.uninstall(id, 5000).sourceCode)
        assertTrue(store.containerApps().any { it.appId == id })
        failedRevoke = false
        assertEquals("uninstalled", apps.uninstall(id, 5000).value?.status)
        assertFalse(store.containerApps().any { it.appId == id })
        assertNull(store.state(id))
        assertEquals(ErrorCode.NEEDS_USER, apps.uninstall(BuiltInAppIds.DSH, 5000).code)
        assertEquals("already_stopped", apps.stop(BuiltInApps.CHROME.appId, 5000).value?.status)
        assertEquals("uninstalled", apps.uninstall(BuiltInApps.CHROME.appId, 5000).value?.status)
        assertTrue(store.isUserRemoved(BuiltInApps.CHROME.appId))
        assertFalse(store.containerApps().any { it.appId == BuiltInApps.CHROME.appId })
    }

    @Test fun pausedTakeoverInstallStatusStaysRecoverableNotClosed() {
        ready(BuiltInApps.QQ_DOWNLOADER)
        accepted = true
        allowWindow = true
        val request = AppInstallRequest("com.sankuai.meituan", "美团", InstallSource.YINGYONGBAO, emptyList(), 5000)
        val first = apps.install(request)
        assertEquals(SessionState.READY, first.session?.state)
        // User takes over the store in the foreground: PAUSED is recoverable,
        // install_status must not converge it to SESSION_CLOSED.
        window = window?.copy(state = SessionState.PAUSED_USER_TAKEOVER)
        val paused = requireNotNull(apps.installStatus(first.installId, 1000).value)
        assertEquals(InstallStatus.NEEDS_UI_ACTION, paused.status)
        assertEquals("PAUSED_USER_TAKEOVER", paused.code)
        assertEquals(SessionState.PAUSED_USER_TAKEOVER, paused.session?.state)
        assertEquals(first.session?.lease, paused.session?.lease)
        assertEquals("w", paused.session?.windowId)
        assertTrue(paused.nextSteps.any { it.contains("READY") })
        // A fresh install attempt while paused reports the same paused session.
        val again = apps.install(request)
        assertEquals("PAUSED_USER_TAKEOVER", again.code)
        assertEquals(first.session?.lease, again.session?.lease)
        // User leaves; session resumes and the same installId continues.
        window = window?.copy(state = SessionState.READY, windowId = "w2")
        val resumed = requireNotNull(apps.installStatus(first.installId, 1000).value)
        assertNull(resumed.code)
        assertEquals(SessionState.READY, resumed.session?.state)
        assertEquals("w2", resumed.session?.windowId)
    }
}
