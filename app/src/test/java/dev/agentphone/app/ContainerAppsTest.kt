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
        override fun status(lease: SessionLease, timeoutMillis: Long) = PortResult<SessionInfo>(window)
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
}
