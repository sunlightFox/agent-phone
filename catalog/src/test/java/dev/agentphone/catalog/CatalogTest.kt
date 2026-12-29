package dev.agentphone.catalog

import dev.agentphone.contracts.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executor

class CatalogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun snapshotOnlyPublishesReadyAndGenerationIncreases() {
        val s = CatalogStore(); assertTrue(s.snapshot().entries.isEmpty()); assertEquals(3, s.snapshot().bootstrap.states.size)
        val a = BuiltInApps.DSH
        s.upsert(a.copy(ready = true), BootstrapState(a.appId, BootstrapPhase.READY, source = a.source))
        assertEquals(1, s.snapshot().entries.size); val g = s.snapshot().generation
        s.markUserRemoved(a.appId)
        assertTrue(s.snapshot().entries.isEmpty())
        assertFalse(s.snapshot().bootstrap.isComplete)
        assertTrue(s.snapshot().generation > g)
        val chrome = BuiltInApps.CHROME
        s.upsert(chrome.copy(ready = true), BootstrapState(chrome.appId, BootstrapPhase.READY, source = chrome.source))
        assertFalse(s.snapshot().bootstrap.isComplete)
        s.markUserRemoved(BuiltInApps.QQ_DOWNLOADER.appId)
        assertTrue(s.snapshot().bootstrap.isComplete)
    }
    @Test fun codecRoundTripsAndSha256KnownVector() {
        val item = PersistedItem(BootstrapPhase.READY, 9, BootstrapSource.HOST_REFERENCE, false, true)
        assertEquals(item, BootstrapPersistenceCodec.decode("READY\n9\nHOST_REFERENCE\nfalse\ntrue\n"))
        assertEquals(item, BootstrapPersistenceCodec.decode(BootstrapPersistenceCodec.encode(item)))
        val full = item.copy(
            displayName = "应用,宝\n+|-", packageName = "example.app", versionName = "",
            versionCode = Long.MAX_VALUE, signerSha256 = "a".repeat(64), baseApkPath = "/a,b\r\n.apk",
            splitApkPaths = listOf("/one\n.apk", "/two,three|.apk", ""), licenseNote = "许可\r\n说明,\\",
        )
        assertEquals(full, BootstrapPersistenceCodec.decode(BootstrapPersistenceCodec.encode(full)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc".toByteArray()))
    }
    @Test fun streamAndFileHashesMatchAcrossBufferBoundaries() {
        val bytes = ByteArray(100_003) { it.toByte() }
        val expected = Sha256.hex(bytes)
        assertEquals(expected, bytes.inputStream().use { Sha256.hex(it) })
        val file = temp.newFile()
        val progress = mutableListOf<Long>()
        val hash = bytes.inputStream().use { input ->
            file.outputStream().use { output ->
                Sha256.copyAndHash(input, output) { progress.add(it) }
            }
        }
        assertEquals(expected, hash)
        assertEquals(expected, Sha256.hex(file))
        assertTrue(progress.size > 1)
        assertEquals(bytes.size.toLong(), progress.last())
    }

    @Test fun splitNamesDistinguish32And64BitAbis() {
        assertEquals(setOf("x86_64"), abisFromSplitNames(listOf("config.x86_64", "config.en")))
        val names = listOf("split_config.arm64_v8a.apk", "config.armeabi_v7a", "split_config.x86.apk")
        assertEquals(setOf("arm64-v8a", "armeabi-v7a", "x86"), abisFromSplitNames(names))
    }

    @Test fun downloadKeysIncludeTheEntireAppId() {
        val map = mapOf(
            "market.qqdownloader.url" to "https://example.invalid/market.apk",
            "market.qqdownloader.sha256" to "b".repeat(64),
            "market.qqdownloader.signingCertificateSha256" to "a".repeat(64),
            "market.qqdownloader.packageName" to "com.tencent.android.qqdownloader",
        )
        val config = downloadConfiguration(map, BuiltInApps.QQ_DOWNLOADER.appId)
        assertEquals("https://example.invalid/market.apk", config?.url)
        assertEquals("b".repeat(64), config?.sha256)
        assertNull(downloadConfiguration(map, BuiltInApps.CHROME.appId))
    }
    @Test fun builtinRecordsMatchFrozenDefaults() {
        assertEquals(BuiltInAppIds.DSH, BuiltInApps.DSH.appId)
        assertEquals(listOf("builtin.dsh", "browser.chrome", "market.qqdownloader"), BuiltInApps.all.map { it.appId.value })
        assertEquals(listOf(0, 1, 2), BuiltInApps.all.map { it.sortOrder })
    }
}

private class DirectExecutor : Executor { override fun execute(command: Runnable) = command.run() }
private class MemoryPersistence : BootstrapPersistence {
    val values = mutableMapOf<AppId, PersistedItem>()
    override fun read(appId: AppId) = values[appId]
    override fun write(appId: AppId, item: PersistedItem) { values[appId] = item }
}
private class FakeHost(var chrome: HostPackageInfo? = null, var market: HostPackageInfo? = null) : HostPackageProbe {
    override fun find(packageName: String) = if (packageName == "com.android.chrome") chrome else market
    override fun supportsAbi(abi: String) = abi == "arm64-v8a"
}
private class FakeChrome(
    var manifest: PreinstalledPackageManifest? = null,
    var bytes: ByteArray = "chrome".toByteArray(),
    private val hasAsset: Boolean = true,
) : PreinstalledChromeProbe {
    override fun chrome() = manifest
    override fun assetExists(path: String) = manifest != null && hasAsset
    override fun copyAssetTo(path: String, file: File) = bytes.inputStream().use { input ->
        file.outputStream().use { output -> Sha256.copyAndHash(input, output) }
    }
}
private val fakeMarketApk = byteArrayOf(0x50, 0x4b) + ByteArray(1022) { 0x6d }

private class FakeDownloader(
    private val directory: File,
    private val throws: Boolean = false,
    private val content: ByteArray = fakeMarketApk,
) : PackageDownloader {
    var calls = 0
        private set

    override fun download(url: String, onProgress: (Long, Long?) -> Unit): DownloadedPackage {
        calls++
        if (throws) throw java.io.IOException("offline")
        val file = File.createTempFile("test-package", ".apk", directory)
        val hash = content.inputStream().use { input ->
            file.outputStream().use { output -> Sha256.copyAndHash(input, output) { onProgress(it, content.size.toLong()) } }
        }
        return DownloadedPackage(file, hash)
    }
}

class BootstrapCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()
    private val marketConfig = DownloadConfiguration(
        "https://imtt2.dd.qq.com/market.apk", Sha256.hex(fakeMarketApk),
        "a".repeat(64), "com.tencent.android.qqdownloader",
    )
    private val chromeBytes = "chrome".toByteArray()
    private val manifest = PreinstalledPackageManifest(AppId("browser.chrome"), "com.android.chrome", "stable", 123, "arm64-v8a", "chrome.apk", Sha256.hex(chromeBytes), "a".repeat(64), "https://example.invalid/chrome.apk", "review pending")
    private fun packageInfo(name: String, signer: String = "a".repeat(64), path: String = "/host/$name.apk") = HostPackageInfo(name, name.substringAfterLast('.'), "1", 1, path, emptyList(), signer, setOf("arm64-v8a"))
    private fun chromeArchive() = packageInfo(manifest.packageName).copy(
        versionName = manifest.versionName, versionCode = manifest.versionCode,
    )
    private fun fixture(
        dshReady: Boolean = true,
        chrome: FakeChrome = FakeChrome(manifest, chromeBytes),
        host: FakeHost = FakeHost(),
        config: DownloadConfiguration? = null,
        downloader: FakeDownloader = FakeDownloader(temp.root),
        persistence: BootstrapPersistence = MemoryPersistence(),
        dshStatus: DshRuntimeStatus = DshRuntimeStatus(dshReady, "r1"),
        archive: (File) -> HostPackageInfo? = { f ->
            if (Sha256.hex(f) == manifest.sha256) chromeArchive() else packageInfo(marketConfig.packageName)
        },
    ): Pair<CatalogStore, BootstrapCoordinator> {
        val store = CatalogStore()
        val cfg = object : DownloadConfigurationProbe { override fun config(appId: AppId) = config }
        val inspector = object : ArchiveInspector { override fun inspect(file: File) = archive(file) }
        val c = BootstrapCoordinator(store, host, object : DshRuntimeProbe { override fun runtime() = dshStatus }, chrome, cfg, downloader, persistence, inspector, DirectExecutor())
        return store to c
    }
    @Test fun successForDshPreinstalledChromeAndHostMarket() {
        val host = FakeHost(market = packageInfo("com.tencent.android.qqdownloader"))
        val (store, c) = fixture(host = host); c.start()
        assertEquals(3, store.snapshot().entries.size)
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.CHROME.appId)?.phase)
        assertEquals(BootstrapSource.PREINSTALLED_PACKAGE, store.state(BuiltInApps.CHROME.appId)?.source)
        assertEquals(BootstrapSource.HOST_REFERENCE, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.source)
    }
    @Test fun chromeRejectsHashSignerAbiAndMissingManifest() {
        val cases = listOf(
            FakeChrome(manifest, "bad".toByteArray()) to "HASH_MISMATCH",
            FakeChrome(manifest.copy(signingCertificateSha256 = "b".repeat(64)), chromeBytes) to "SIGNATURE_MISMATCH",
            FakeChrome(manifest.copy(abi = "x86_64"), chromeBytes) to "ABI_MISMATCH",
            FakeChrome(null, chromeBytes) to "MANIFEST_MISSING",
        )
        cases.forEach { (probe, code) ->
            val (store, coordinator) = fixture(chrome = probe)
            coordinator.retry(BuiltInApps.CHROME.appId)
            assertChromeFailed(store, code)
        }
    }
    @Test fun chromeRejectsWrongManifestAppId() {
        val (store, coordinator) = fixture(
            chrome = FakeChrome(manifest.copy(appId = BuiltInApps.DSH.appId), chromeBytes),
            host = FakeHost(chrome = packageInfo(manifest.packageName)),
        )
        coordinator.start()
        assertChromeFailed(store, "MANIFEST_MISMATCH")
    }
    @Test fun chromeRejectsWrongArchiveVersionName() {
        val (store, coordinator) = fixture(archive = { chromeArchive().copy(versionName = "different") })
        coordinator.start()
        assertChromeFailed(store, "VERSION_MISMATCH")
    }
    @Test fun chromeRejectsWrongArchiveVersionCode() {
        val (store, coordinator) = fixture(archive = { chromeArchive().copy(versionCode = manifest.versionCode + 1) })
        coordinator.start()
        assertChromeFailed(store, "VERSION_MISMATCH")
    }
    @Test fun chromeRejectsArchiveWithoutArm64Abi() {
        val (store, coordinator) = fixture(archive = { chromeArchive().copy(abis = setOf("x86_64")) })
        coordinator.start()
        assertChromeFailed(store, "ABI_MISMATCH")
    }
    @Test fun chromeRejectsArchiveWhenNoNativeLibsAreDetected() {
        val (store, coordinator) = fixture(archive = { chromeArchive().copy(abis = emptySet()) })
        coordinator.start()
        assertTrue(assertChromeFailed(store, "ABI_MISMATCH").message.contains("未探到 arm64-v8a 原生库"))
    }
    @Test fun chromeHostFallbackAcceptsNewerVersionAndRechecksSignerAndAbiOnRestart() {
        val id = BuiltInApps.CHROME.appId
        val newer = chromeArchive().copy(versionName = "newer", versionCode = manifest.versionCode + 1)
        val persistence = MemoryPersistence()
        val host = FakeHost(chrome = newer)
        fun newSession() = fixture(chrome = FakeChrome(manifest, hasAsset = false), host = host, persistence = persistence)

        repeat(2) {
            val (store, coordinator) = newSession()
            coordinator.start()
            assertEquals(BootstrapPhase.READY, store.state(id)?.phase)
            assertEquals(BootstrapSource.HOST_REFERENCE, store.state(id)?.source)
            assertEquals(newer.versionName, store.record(id)?.versionName)
            assertEquals(newer.versionCode, requireNotNull(store.record(id)?.versionCode))
        }

        val saved = requireNotNull(persistence.read(id))
        val invalidHosts = listOf(
            newer.copy(signerSha256 = "b".repeat(64)) to "SIGNATURE_MISMATCH",
            newer.copy(abis = setOf("x86_64")) to "ABI_MISMATCH",
        )
        invalidHosts.forEach { (pkg, code) ->
            persistence.write(id, saved)
            host.chrome = pkg
            val (store, restart) = newSession()
            restart.start()
            assertChromeFailed(store, code)
        }
    }

    private fun assertChromeFailed(store: CatalogStore, code: String): BootstrapError {
        val id = BuiltInApps.CHROME.appId
        val state = requireNotNull(store.state(id))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        val error = requireNotNull(state.error)
        assertEquals(code, error.code)
        assertTrue(error.retryable)
        assertTrue(store.snapshot().entries.none { it.appId == id })
        return error
    }
    @Test fun missingDshIsFailureAndMarketNeedsUserOrDownloadsOrWaitsNetwork() {
        val (dshStore, dshC) = fixture(dshReady = false); dshC.retry(BuiltInApps.DSH.appId); assertEquals("RUNTIME_MISSING", dshStore.state(BuiltInApps.DSH.appId)?.error?.code)
        val (needStore, needC) = fixture(); needC.retry(BuiltInApps.QQ_DOWNLOADER.appId); assertEquals(BootstrapPhase.NEEDS_USER, needStore.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
        val (okStore, okC) = fixture(config = marketConfig); okC.retry(BuiltInApps.QQ_DOWNLOADER.appId); assertEquals(BootstrapPhase.READY, okStore.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
        val (netStore, netC) = fixture(config = marketConfig, downloader = FakeDownloader(temp.root, throws = true)); netC.retry(BuiltInApps.QQ_DOWNLOADER.appId); assertEquals(BootstrapPhase.WAITING_NETWORK, netStore.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
    }
    @Test fun dshFailureDetailsReachBootstrapOnFirstStartAndRestore() {
        for (restoring in listOf(false, true)) {
            val persistence = MemoryPersistence()
            if (restoring) persistence.write(BuiltInAppIds.DSH,
                PersistedItem(BootstrapPhase.READY, 2, BootstrapSource.LOCAL_RUNTIME, false, true))
            val (store, coordinator) = fixture(persistence = persistence,
                dshStatus = DshRuntimeStatus(false, code = "ABI_MISMATCH", message = "设备不支持 ABI", retryable = false))
            coordinator.start()
            assertEquals(BootstrapError("ABI_MISMATCH", "设备不支持 ABI", false), store.state(BuiltInAppIds.DSH)?.error)
        }
    }

    @Test fun nonOfficialMarketHostInConfigIsRejected() {
        val host = FakeHost(market = packageInfo(marketConfig.packageName))
        val (store, coordinator) = fixture(host = host, config = marketConfig.copy(url = "https://official.example/market.apk"))
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        assertEquals(BootstrapPhase.FAILED, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
        assertEquals("DOWNLOAD_CONFIG_INVALID", store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.error?.code)
        assertTrue(store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.error?.retryable == true)
    }

    @Test fun mismatchedHostMarketSignerFallsBackToSuccessfulOfficialDownload() {
        val host = FakeHost(market = packageInfo(marketConfig.packageName, signer = "b".repeat(64)))
        val downloader = FakeDownloader(temp.root)
        val (store, coordinator) = fixture(host = host, config = marketConfig, downloader = downloader)
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
        assertEquals(BootstrapSource.OFFICIAL_DOWNLOAD, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.source)
    }

    @Test fun retryOnlyTouchesSelectedItemAndIncrementsAttempt() {
        val (s, c) = fixture(dshReady = false); c.retry(BuiltInApps.DSH.appId); val before = s.state(BuiltInApps.CHROME.appId)
        c.retry(BuiltInApps.DSH.appId); assertEquals(2, s.state(BuiltInApps.DSH.appId)?.attempt); assertEquals(before, s.state(BuiltInApps.CHROME.appId))
    }
    @Test fun persistedReadyRuntimeIsReusedWithoutRunningBootstrapAgain() {
        val persistence = MemoryPersistence()
        persistence.write(BuiltInApps.DSH.appId, PersistedItem(BootstrapPhase.READY, 4, BootstrapSource.LOCAL_RUNTIME, false, true))
        var probes = 0
        val store = CatalogStore()
        val host = FakeHost()
        val c = BootstrapCoordinator(store, host, object : DshRuntimeProbe { override fun runtime(): DshRuntimeStatus { probes++; return DshRuntimeStatus(true, "r1") } }, FakeChrome(manifest, chromeBytes), object : DownloadConfigurationProbe { override fun config(appId: AppId) = null }, FakeDownloader(temp.root), persistence, object : ArchiveInspector { override fun inspect(file: File) = chromeArchive() }, DirectExecutor())
        c.start()
        assertEquals(1, store.snapshot().entries.count { it.appId == BuiltInApps.DSH.appId })
        assertEquals(1, probes)
        assertEquals(4, store.state(BuiltInApps.DSH.appId)?.attempt)
    }
    @Test fun officialDownloadSurvivesRestartAndMissingFileRequiresRetry() {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val directory = temp.newFolder("catalog")
        val persistence = FileBootstrapPersistence(directory)
        val downloader = FakeDownloader(temp.root)
        fun newSession() = fixture(config = marketConfig, downloader = downloader, persistence = persistence)

        val (first, initial) = newSession()
        initial.start()
        val record = requireNotNull(first.record(id))
        assertTrue(record.ready)
        assertEquals(BootstrapSource.OFFICIAL_DOWNLOAD, record.source)
        assertEquals(1, downloader.calls)
        assertEquals(record, persistence.read(id)?.restore(BuiltInApps.QQ_DOWNLOADER))
        assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })

        val (second, restarted) = newSession()
        restarted.start()
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.READY, second.state(id)?.phase)
        assertEquals(record, second.record(id))
        assertTrue(second.snapshot().bootstrap.isComplete)

        assertTrue(File(requireNotNull(record.baseApkPath)).delete())
        val (third, missing) = newSession()
        missing.start()
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.FAILED, third.state(id)?.phase)
        assertEquals("DOWNLOAD_SOURCE_MISSING", third.state(id)?.error?.code)
        assertTrue(third.state(id)?.error?.retryable == true)
        assertTrue(third.snapshot().entries.none { it.appId == id })

        missing.retry(id)
        assertEquals(2, downloader.calls)
        assertEquals(BootstrapPhase.READY, third.state(id)?.phase)
        assertEquals(1, third.state(id)?.attempt)
    }

    @Test fun legacyDownloadWithoutAPathFailsWithoutStartingANewDownload() {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val old = requireNotNull(BootstrapPersistenceCodec.decode("READY\n2\nOFFICIAL_DOWNLOAD\nfalse\ntrue"))
        val persistence = MemoryPersistence()
        persistence.write(id, old)
        val downloader = FakeDownloader(temp.root)
        val (store, coordinator) = fixture(config = marketConfig, downloader = downloader, persistence = persistence)
        coordinator.start()
        assertEquals(0, downloader.calls)
        assertEquals(BootstrapPhase.FAILED, store.state(id)?.phase)
        assertEquals(2, store.state(id)?.attempt)
        assertTrue(store.state(id)?.error?.retryable == true)
    }

    @Test fun rejectedDownloadIsDeleted() {
        val directory = temp.newFolder("downloads")
        val (store, coordinator) = fixture(
            config = marketConfig.copy(sha256 = "0".repeat(64)),
            downloader = FakeDownloader(directory),
        )
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        assertEquals("HASH_MISMATCH", store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.error?.code)
        assertTrue(requireNotNull(directory.listFiles()).isEmpty())
    }

    @Test fun nonApkDownloadFailsWithRetryableErrorAndDeletesFile() {
        val directory = temp.newFolder("non-apk-download")
        val html = "<html>EdgeOne verification</html>".toByteArray()
        val (store, coordinator) = fixture(
            config = marketConfig,
            downloader = FakeDownloader(directory, content = html),
        )
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        val state = requireNotNull(store.state(BuiltInApps.QQ_DOWNLOADER.appId))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        assertEquals("DOWNLOAD_NOT_APK", state.error?.code)
        assertTrue(state.error?.retryable == true)
        assertTrue(state.error?.message?.contains("网络校验页") == true)
        assertTrue(requireNotNull(directory.listFiles()).isEmpty())
    }

    @Test fun persistedReadyHostWithMismatchedMarketSignerFailsOnRestore() {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val persistence = MemoryPersistence()
        persistence.write(id, PersistedItem(BootstrapPhase.READY, 2, BootstrapSource.HOST_REFERENCE, false, true))
        val host = FakeHost(market = packageInfo(marketConfig.packageName, signer = "b".repeat(64)))
        val (store, coordinator) = fixture(host = host, config = marketConfig, persistence = persistence)
        coordinator.start()
        assertEquals(BootstrapPhase.FAILED, store.state(id)?.phase)
        assertEquals("SIGNATURE_MISMATCH", store.state(id)?.error?.code)
        assertTrue(store.state(id)?.error?.retryable == true)
    }

    @Test fun persistedReadyHostDisappearanceFailsAndRemovedNeverRuns() {
        val persistence = MemoryPersistence()
        val marketId = BuiltInApps.QQ_DOWNLOADER.appId
        persistence.write(marketId, PersistedItem(BootstrapPhase.READY, 1, BootstrapSource.HOST_REFERENCE, false, true))
        val host = FakeHost()
        val (s, c) = fixture(host = host, persistence = persistence)
        c.start()
        assertEquals(BootstrapPhase.FAILED, s.state(marketId)?.phase)
        assertFalse(s.snapshot().bootstrap.isComplete)

        val dshId = BuiltInApps.DSH.appId
        persistence.write(dshId, PersistedItem(BootstrapPhase.USER_REMOVED, 3, BootstrapSource.LOCAL_RUNTIME, true, false))
        val (s2, c2) = fixture(host = host, persistence = persistence)
        c2.start()
        assertNull(s2.state(dshId)?.error)
        assertEquals(BootstrapPhase.USER_REMOVED, s2.state(dshId)?.phase)
        assertEquals(BootstrapPhase.NEEDS_USER, s2.state(marketId)?.phase)
        assertFalse(s2.snapshot().bootstrap.isComplete)

        host.market = packageInfo(marketConfig.packageName)
        c2.retry(marketId)
        assertEquals(BootstrapPhase.READY, s2.state(marketId)?.phase)
        assertEquals(BootstrapPhase.READY, s2.state(BuiltInApps.CHROME.appId)?.phase)
        assertEquals(BootstrapPhase.USER_REMOVED, s2.state(dshId)?.phase)
        assertTrue(s2.snapshot().bootstrap.isComplete)
    }
}
