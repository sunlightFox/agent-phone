package dev.agentphone.catalog

import dev.agentphone.contracts.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class InstallCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()
    private val pkg = "com.xingin.xhs"
    private val id = AppId("app.$pkg")
    private val store = CatalogStore()
    private val info = HostPackageInfo(pkg, "小红书", "9.0", 9, "/host/base.apk",
        emptyList(), "a".repeat(64), setOf("arm64-v8a"))
    private var local: HostPackageInfo? = info
    private var archive = info
    private var download: File? = null
    private var driverError: InstallFailure? = null
    private var engineError: InstallFailure? = null
    private val registrations = mutableListOf<CatalogRecord>()
    private var marketCalls = 0
    private val persistence by lazy { FileBootstrapPersistence(temp.newFolder("state")) }
    private val staging by lazy { temp.newFolder("stage") }
    private val inspector = object : ArchiveInspector {
        override fun inspect(file: File) = archive
    }

    private fun coordinator(executor: Executor = Executor { it.run() }) = InstallCoordinator(
        object : HostPackageProbe {
            override fun supportsAbi(abi: String) = abi == "arm64-v8a"
            override fun find(packageName: String) = local
        }, inspector, EngineInstaller {
            assertFalse(store.snapshot().entries.any { entry -> entry.appId == it.appId })
            registrations += it
            engineError?.let { failure -> throw failure }
            EngineBinding("private", 1, requireNotNull(it.baseApkPath), "arm64-v8a", 100L)
        }, MarketDriver { name, packageName, _ ->
            assertEquals("小红书", name)
            assertEquals(pkg, packageName)
            marketCalls++
            driverError
        }, DownloadTakeover { DownloadWatch { download } }, store, persistence, staging, executor,
    )

    private fun marketReady() {
        local = null
        val market = BuiltInApps.QQ_DOWNLOADER.copy(ready = true)
        store.upsert(market, BootstrapState(market.appId, BootstrapPhase.READY))
        download = temp.newFile("new.apk").apply { writeText("fixture") }
    }

    @Test fun hostReferencePublishesAndRechecksOnRetry() {
        val phases = mutableListOf<BootstrapPhase>()
        store.subscribe { snapshot -> snapshot.bootstrap.stateFor(id)?.let { phases.add(it.phase) } }
        val c = coordinator()
        val installed = c.install("one", "小红书")
        assertEquals("installed", installed.status)
        assertTrue(installed.desktopEntryVisible)
        assertEquals(BootstrapSource.HOST_REFERENCE, registrations.single().source)
        assertEquals(IconSource.PackageIcon(pkg, apkPath = "/host/base.apk"), store.snapshot().entries.single().iconSource)
        assertTrue(phases.containsAll(listOf(BootstrapPhase.VERIFYING, BootstrapPhase.PREPARING, BootstrapPhase.READY)))
        assertEquals(id, persistence.list().single().appId)
        assertEquals(store.record(id)?.binding, persistence.read(id)?.binding)
        assertEquals("already_installed", c.install("again", packageName = pkg).status)
        assertEquals(1, registrations.size)
        local = null
        assertEquals("HOST_SOURCE_MISSING", c.install("removed", "小红书").code)
        assertFalse(c.status(appId = id).desktopEntryVisible)
        assertEquals(0, marketCalls)
    }

    @Test fun marketVerifiesPrivateBytesAndPublishesArchiveIcon() {
        marketReady()
        val installed = coordinator().install("one", "小红书")
        assertEquals(InstallPhase.READY, installed.phase)
        assertEquals(1, marketCalls)
        val record = registrations.single()
        assertEquals(BootstrapSource.OFFICIAL_DOWNLOAD, record.source)
        assertEquals(Sha256.hex(requireNotNull(download)), record.apkSha256)
        assertEquals(staging, File(requireNotNull(record.baseApkPath)).parentFile)
        assertEquals(IconSource.PackageIcon(pkg, record.baseApkPath), store.snapshot().entries.last().iconSource)
        assertEquals(record.apkSha256, persistence.read(id)?.apkSha256)
    }

    @Test fun badPackageAbiAndSignerNeverReachEngine() {
        marketReady()
        val c = coordinator()
        for ((candidate, code) in listOf(
            info.copy(packageName = "another.package") to "PACKAGE_MISMATCH",
            info.copy(abis = setOf("x86")) to "ABI_MISMATCH",
            info.copy(signerSha256 = null) to "SIGNATURE_MISSING",
        )) {
            archive = candidate
            assertEquals(code, c.install(code, "小红书").code)
            assertFalse(c.status(pkg).desktopEntryVisible)
        }
        val prior = requireNotNull(store.record(id)).copy(source = BootstrapSource.OFFICIAL_DOWNLOAD, signerSha256 = "b".repeat(64))
        store.upsert(prior, BootstrapState(id, BootstrapPhase.PENDING))
        archive = info
        assertEquals("SIGNATURE_MISMATCH", c.install("changed", "小红书").code)
        assertTrue(registrations.isEmpty())
        assertFalse(c.status(pkg).desktopEntryVisible)
    }

    @Test fun marketUnavailableTimeoutAndImportRejection() {
        local = null
        val c = coordinator()
        val blocked = c.install("first", "小红书")
        assertEquals(InstallPhase.NEEDS_USER, blocked.phase)
        assertEquals("MARKET_NOT_READY", blocked.code)
        marketReady()
        driverError = InstallFailure("ENGINE_UNAVAILABLE", "unavailable")
        assertEquals("ENGINE_UNAVAILABLE", c.install("second", "小红书").code)
        driverError = null
        val file = download
        download = null
        assertEquals("DOWNLOAD_TIMEOUT", c.install("third", "小红书").code)
        download = file
        engineError = InstallFailure("IO_FAILURE", "rejected")
        assertEquals("IO_FAILURE", c.install("fourth", "小红书").code)
        assertTrue(staging.listFiles().orEmpty().isEmpty())
        assertNull(persistence.read(id))
        assertFalse(c.status(pkg).desktopEntryVisible)
    }

    @Test fun mergeInFlightAndReplayTerminalResult() {
        val tasks = mutableListOf<Runnable>()
        val c = coordinator(Executor { tasks.add(it) })
        assertEquals("in_progress", c.install("one", "小红书").status)
        assertEquals("in_progress", c.install("two", packageName = pkg).status)
        tasks.single().run()
        val result = c.status(appId = id)
        assertEquals("installed", result.status)
        assertEquals(result, c.install("one", "小红书"))
        assertEquals(result, c.install("two", "小红书"))
        assertEquals(1, registrations.size)
    }

    @Test fun unknownNamesNeedUserAndKnownIdsPreserveCase() {
        val c = coordinator()
        assertEquals("UNKNOWN_APP", c.install("unknown", "没有此应用").code)
        assertEquals("app.com.eg.android.AlipayGphone", c.install("ali", "支付宝").appId?.value)
        assertTrue(registrations.isEmpty())
    }

    @Test fun takeoverSkipsOldFilesAndWaitsForStableSize() {
        temp.newFile("old.apk").writeText("old")
        val fresh = File(temp.root, "fresh.apk")
        var polls = 0
        val watch = PollingDownloadTakeover({ listOf(temp.root) }, inspector) {
            polls++
            if (polls == 1) fresh.appendText("more")
        }.watch(pkg)
        fresh.writeText("first")
        assertEquals(fresh, watch.await(1000))
        assertEquals(2, polls)
    }
}
