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
    private val chromeBytes = "chrome".toByteArray()
    private val manifest = PreinstalledPackageManifest(
        AppId("browser.chrome"), "com.android.chrome", "stable", 123, "arm64-v8a", "chrome.apk",
        Sha256.hex(chromeBytes), "a".repeat(64), "https://example.invalid/chrome.apk", "review pending",
    )
    private val marketConfig = DownloadConfiguration(
        "https://imtt2.dd.qq.com/market.apk", Sha256.hex(fakeMarketApk),
        "a".repeat(64), "com.tencent.android.qqdownloader",
    )
    private fun packageInfo(name: String, signer: String = "a".repeat(64), path: String = "/host/$name.apk") =
        HostPackageInfo(name, name.substringAfterLast('.'), "1", 1, path, emptyList(), signer, setOf("arm64-v8a"))
    private fun chromeArchive() = packageInfo(manifest.packageName).copy(
        versionName = manifest.versionName, versionCode = manifest.versionCode,
    )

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

    @Test fun chromeAssetIsAtomicallyPublishedOnlyAfterBothHashesMatch() {
        val target = File(temp.newFolder("preinstalled", "chrome"), "base.apk")
        val expected = Sha256.hex("good chrome".toByteArray())
        val published = materializeVerifiedAsset(target, expected) { temporary ->
            val bytes = "good chrome".toByteArray()
            temporary.writeBytes(bytes)
            Sha256.hex(bytes)
        }
        assertEquals(target.absolutePath, published.absolutePath)
        assertEquals(expected, Sha256.hex(published))
        val previous = published.readBytes()
        assertThrows(java.io.IOException::class.java) {
            materializeVerifiedAsset(target, expected) { temporary ->
                temporary.writeText("wrong bytes")
                Sha256.hex(temporary)
            }
        }
        assertArrayEquals(previous, target.readBytes())
        assertFalse(target.parentFile.listFiles().orEmpty().any { it.name.startsWith("chrome-asset-") })
    }

    @Test fun persistedReadyIsSynchronousAndStartupDoesNotPublishBootstrapPhases() {
        val filesDir = temp.newFolder("persisted-ready")
        val persistence = FileBootstrapPersistence(temp.newFolder("ready-state"))
        val chromeFile = materializeVerifiedAsset(File(filesDir, "preinstalled/chrome/base.apk"),
            manifest.sha256) { temporary ->
            temporary.writeBytes(chromeBytes)
            Sha256.hex(chromeBytes)
        }
        val marketFile = marketApkPath(filesDir, 19)
        marketFile.parentFile.mkdirs()
        marketFile.writeBytes(fakeMarketApk)
        val records = listOf(
            BuiltInApps.DSH.copy(ready = true),
            BuiltInApps.CHROME.copy(source = BootstrapSource.PREINSTALLED_PACKAGE, packageName = manifest.packageName,
                versionName = manifest.versionName, versionCode = manifest.versionCode,
                signerSha256 = manifest.signingCertificateSha256, baseApkPath = chromeFile.absolutePath,
                apkSha256 = manifest.sha256, ready = true),
            BuiltInApps.QQ_DOWNLOADER.copy(source = BootstrapSource.OFFICIAL_DOWNLOAD,
                packageName = marketConfig.packageName, versionName = "1", versionCode = 19,
                signerSha256 = marketConfig.signingCertificateSha256, baseApkPath = marketFile.absolutePath,
                apkSha256 = Sha256.hex(marketFile), ready = true),
        )
        records.forEach { persistence.write(it.appId, PersistedItem.fromReady(it, 3)) }
        val store = CatalogStore()
        val chrome = FakeChrome(manifest, chromeBytes)
        val downloader = FakeDownloader(temp.root)
        var prepares = 0
        val coordinator = BootstrapCoordinator(store, FakeHost(), object : DshRuntimeProbe {
            override fun isCurrent() = true
            override fun runtime(): DshRuntimeStatus {
                prepares++
                error("READY restore must not prepare runtime")
            }
        }, chrome, object : DownloadConfigurationProbe {
            override fun config(appId: AppId) = null
        }, downloader, persistence, object : ArchiveInspector {
            override fun inspect(file: File) = if (file.absolutePath == chromeFile.absolutePath) chromeArchive()
                else packageInfo(marketConfig.packageName)
        }, DirectExecutor(), filesDir)

        val initial = store.snapshot()
        assertTrue(initial.bootstrap.isComplete)
        assertEquals(3, initial.entries.size)
        assertEquals(records.map { it.appId }, initial.entries.map { it.appId })
        assertEquals(IconSource.BuiltIn("dsh"), initial.entries.first().iconSource)
        initial.entries.forEach { assertEquals(it.iconSource, store.record(it.appId)?.iconSource) }
        assertEquals(IconSource.PackageIcon("com.android.chrome", chromeFile.absolutePath),
            initial.entries.single { it.appId == BuiltInApps.CHROME.appId }.iconSource)
        assertEquals(IconSource.PackageIcon(marketConfig.packageName, marketFile.absolutePath),
            initial.entries.single { it.appId == BuiltInApps.QQ_DOWNLOADER.appId }.iconSource)
        val generation = initial.generation
        val phases = mutableListOf<BootstrapPhase>()
        store.subscribe { snapshot -> snapshot.bootstrap.states.forEach { phases += it.phase } }
        coordinator.start()
        assertEquals(0, prepares)
        assertEquals(0, chrome.copies)
        assertEquals(0, downloader.calls)
        assertEquals(generation, store.snapshot().generation)
        assertTrue(store.snapshot().bootstrap.isComplete)
        assertFalse(phases.any { it in setOf(BootstrapPhase.PENDING, BootstrapPhase.PREPARING, BootstrapPhase.VERIFYING) })
    }


    @Test fun missingReadyChromeFileIsSilentlyRecreatedWithoutBootstrapPhaseFlash() {
        val filesDir = temp.newFolder("repair-chrome")
        val persistence = FileBootstrapPersistence(temp.newFolder("repair-state"))
        val path = File(filesDir, "preinstalled/chrome/base.apk")
        val chromeRecord = BuiltInApps.CHROME.copy(source = BootstrapSource.PREINSTALLED_PACKAGE,
            packageName = manifest.packageName, versionName = manifest.versionName, versionCode = manifest.versionCode,
            signerSha256 = manifest.signingCertificateSha256, baseApkPath = path.absolutePath,
            apkSha256 = manifest.sha256, ready = true)
        persistence.write(BuiltInApps.DSH.appId,
            PersistedItem(BootstrapPhase.READY, 1, BootstrapSource.LOCAL_RUNTIME, false, true))
        persistence.write(BuiltInApps.CHROME.appId, PersistedItem.fromReady(chromeRecord, 1))
        persistence.write(BuiltInApps.QQ_DOWNLOADER.appId,
            PersistedItem(BootstrapPhase.USER_REMOVED, 1, BootstrapSource.HOST_REFERENCE, true, false))
        val store = CatalogStore()
        val coordinator = BootstrapCoordinator(store, FakeHost(), object : DshRuntimeProbe {
            override fun isCurrent() = true
            override fun runtime() = error("READY dsh must not be unpacked")
        }, FakeChrome(manifest, chromeBytes), object : DownloadConfigurationProbe {
            override fun config(appId: AppId) = null
        }, FakeDownloader(temp.root), persistence, object : ArchiveInspector {
            override fun inspect(file: File) = chromeArchive()
        }, DirectExecutor(), filesDir)
        assertTrue(store.snapshot().bootstrap.isComplete)
        assertEquals(2, store.snapshot().entries.size)
        val observed = mutableListOf<BootstrapPhase>()
        store.subscribe { snapshot ->
            snapshot.bootstrap.stateFor(BuiltInApps.CHROME.appId)?.let { observed += it.phase }
        }
        coordinator.start()
        assertTrue(path.isFile)
        assertEquals(Sha256.hex("chrome".toByteArray()), Sha256.hex(path))
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.CHROME.appId)?.phase)
        assertFalse(observed.any { it in setOf(BootstrapPhase.PENDING, BootstrapPhase.PREPARING, BootstrapPhase.VERIFYING) })
    }
    @Test fun repeatedReadyUpdateDoesNotPublishOrAdvanceGeneration() {
        val store = CatalogStore()
        val record = BuiltInApps.DSH.copy(ready = true)
        val ready = BootstrapState(record.appId, BootstrapPhase.READY, source = record.source)
        store.upsert(record, ready)
        val generation = store.snapshot().generation
        var notifications = 0
        store.subscribe { notifications++ }
        store.upsert(record, ready)
        assertEquals(generation, store.snapshot().generation)
        assertEquals(1, notifications)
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
        val merged = full.copy(
            appId = AppId("app.example.app"), sortOrder = 7, apkSha256 = "b".repeat(64),
            apkStamp = ApkStamp(100, 200), binding = EngineBinding("space,\n1", 4, "/engine,a.apk", null, 300),
            baseApkBytes = 100, verifiedSha256 = "c".repeat(64),
        )
        val mergedLines = BootstrapPersistenceCodec.encode(merged).lines()
        assertEquals(16, mergedLines.size)
        assertEquals(merged, BootstrapPersistenceCodec.decode(mergedLines.joinToString("\n")))
        val offscreenLines = mergedLines.take(14).joinToString("\n")
        assertEquals(merged.copy(baseApkBytes = null, verifiedSha256 = null), BootstrapPersistenceCodec.decode(offscreenLines))
        val receiptOnlyLines = (mergedLines.take(13) + mergedLines.drop(14)).joinToString("\n")
        assertEquals(full.copy(baseApkBytes = 100, verifiedSha256 = merged.verifiedSha256),
            BootstrapPersistenceCodec.decode(receiptOnlyLines))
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
    override fun list() = values.values.toList()
    override fun write(appId: AppId, item: PersistedItem) { values[appId] = item }
}
private class FakeHost(
    var chrome: HostPackageInfo? = null, var market: HostPackageInfo? = null,
    private val supportedAbis: Set<String> = setOf("arm64-v8a"),
) : HostPackageProbe {
    override fun find(packageName: String) = if (packageName == "com.android.chrome") chrome else market
    override fun supportsAbi(abi: String) = abi in supportedAbis
}
private class FakeChrome(
    var manifest: PreinstalledPackageManifest? = null,
    var bytes: ByteArray = "chrome".toByteArray(),
    private val hasAsset: Boolean = true,
) : PreinstalledChromeProbe {
    var copies = 0
    override fun chrome() = manifest
    override fun assetExists(path: String) = manifest != null && hasAsset
    override fun copyAssetTo(path: String, file: File): String {
        copies++
        return bytes.inputStream().use { input ->
            file.outputStream().use { output -> Sha256.copyAndHash(input, output) }
        }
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
    private val filesDir get() = File(temp.root, "files")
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
        filesDir: File = temp.newFolder(),
        dshStatus: DshRuntimeStatus = DshRuntimeStatus(dshReady, "r1"),
        executor: Executor = DirectExecutor(),
        archive: (File) -> HostPackageInfo? = { f ->
            if (Sha256.hex(f) == manifest.sha256) chromeArchive() else packageInfo(marketConfig.packageName)
        },
    ): Pair<CatalogStore, BootstrapCoordinator> {
        val store = CatalogStore()
        val cfg = object : DownloadConfigurationProbe { override fun config(appId: AppId) = config }
        val inspector = object : ArchiveInspector { override fun inspect(file: File) = archive(file) }
        val c = BootstrapCoordinator(store, host, object : DshRuntimeProbe { override fun runtime() = dshStatus }, chrome, cfg, downloader, persistence, inspector, executor, filesDir)
        return store to c
    }
    @Test fun dynamicRestoreChecksBothSourcesAndReadsLegacyMetadata() {
        val pkg = "com.xingin.xhs"
        val id = AppId("app.$pkg")
        val info = packageInfo(pkg)
        val record = CatalogRecord(id, "小红书", IconSource.PackageIcon(pkg), 5, BootstrapSource.HOST_REFERENCE,
            pkg, info.versionName, info.versionCode, info.signerSha256, info.sourceDir, ready = true)
        val item = PersistedItem.fromReady(record, 3)
        val lines = BootstrapPersistenceCodec.encode(item).lines()
        assertEquals(14, lines.size)
        val old = BootstrapPersistenceCodec.decode(lines.take(13).joinToString("\n"))
        assertEquals(item.copy(appId = null, sortOrder = null), old)
        val saved = MemoryPersistence()
        saved.write(id, item)
        fun restore(local: HostPackageInfo?): CatalogStore {
            val (store, c) = fixture(host = FakeHost(market = local), persistence = saved, archive = { info })
            c.start()
            return store
        }
        val movedHost = info.copy(sourceDir = "/host/updated/base.apk")
        val restored = restore(movedHost)
        assertEquals(5, restored.snapshot().entries.single { it.appId == id }.sortOrder)
        assertEquals(IconSource.PackageIcon(pkg, movedHost.sourceDir), restored.record(id)?.iconSource)
        assertEquals("HOST_SOURCE_MISSING", restore(null).state(id)?.error?.code)
        val file = temp.newFile("dynamic.apk")
        saved.write(id, item.copy(source = BootstrapSource.OFFICIAL_DOWNLOAD,
            baseApkPath = file.absolutePath, apkSha256 = Sha256.hex(file)))
        assertEquals(IconSource.PackageIcon(pkg, file.absolutePath), restore(null).record(id)?.iconSource)
        file.delete()
        assertEquals("DOWNLOAD_SOURCE_MISSING", restore(null).state(id)?.error?.code)
    }

    @Test fun successForDshPreinstalledChromeAndHostMarket() {
        val host = FakeHost(market = packageInfo("com.tencent.android.qqdownloader"))
        val (store, c) = fixture(host = host); c.start()
        assertEquals(3, store.snapshot().entries.size)
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.CHROME.appId)?.phase)
        assertEquals(BootstrapSource.PREINSTALLED_PACKAGE, store.state(BuiltInApps.CHROME.appId)?.source)
        assertEquals(BootstrapSource.HOST_REFERENCE, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.source)
        val chrome = requireNotNull(store.record(BuiltInApps.CHROME.appId))
        assertTrue(File(requireNotNull(chrome.baseApkPath)).isAbsolute)
        assertEquals(IconSource.PackageIcon(manifest.packageName, chrome.baseApkPath), chrome.iconSource)
        assertEquals(IconSource.PackageIcon(marketConfig.packageName, host.market!!.sourceDir),
            store.record(BuiltInApps.QQ_DOWNLOADER.appId)?.iconSource)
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
            assertEquals(IconSource.PackageIcon(manifest.packageName, newer.sourceDir), store.record(id)?.iconSource)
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

    @Test fun synchronousRestorePublishesCompleteSnapshotWithoutRuntimePrepareOrAssetCopy() {
        val persistence = MemoryPersistence()
        val files = temp.newFolder("files")
        val chromeFile = File(files, "preinstalled/chrome/base.apk").apply {
            parentFile?.mkdirs()
            writeBytes(chromeBytes)
        }
        val chromeRecord = BuiltInApps.CHROME.copy(
            source = BootstrapSource.PREINSTALLED_PACKAGE, packageName = manifest.packageName,
            versionName = manifest.versionName, versionCode = manifest.versionCode,
            signerSha256 = manifest.signingCertificateSha256, baseApkPath = chromeFile.absolutePath,
            baseApkBytes = chromeFile.length(), verifiedSha256 = manifest.sha256, ready = true,
        )
        persistence.write(BuiltInApps.DSH.appId, PersistedItem.fromReady(
            BuiltInApps.DSH.copy(ready = true, versionName = "r1"), 7))
        persistence.write(BuiltInApps.CHROME.appId, PersistedItem.fromReady(chromeRecord, 2))
        val marketFile = File(files, "bootstrap/com.tencent.android.qqdownloader-9.apk").apply {
            parentFile?.mkdirs()
            writeBytes(fakeMarketApk)
        }
        val marketRecord = BuiltInApps.QQ_DOWNLOADER.copy(
            source = BootstrapSource.OFFICIAL_DOWNLOAD, packageName = marketConfig.packageName,
            versionName = "9", versionCode = 9, signerSha256 = marketConfig.signingCertificateSha256,
            baseApkPath = marketFile.absolutePath, baseApkBytes = marketFile.length(),
            verifiedSha256 = marketConfig.sha256, ready = true,
        )
        persistence.write(BuiltInApps.QQ_DOWNLOADER.appId, PersistedItem.fromReady(marketRecord, 5))
        var runtimeCalls = 0
        val store = CatalogStore()
        val chrome = FakeChrome(manifest, chromeBytes)
        val executor = DirectExecutor()
        val coordinator = BootstrapCoordinator(
            store, FakeHost(market = packageInfo(marketConfig.packageName)), object : DshRuntimeProbe {
                override fun runtime(): DshRuntimeStatus { runtimeCalls++; return DshRuntimeStatus(true, "r1") }
            }, chrome, object : DownloadConfigurationProbe { override fun config(appId: AppId) = marketConfig },
            FakeDownloader(temp.root), persistence, object : ArchiveInspector {
                override fun inspect(file: File) = if (file.name.contains("pending")) chromeArchive() else packageInfo(marketConfig.packageName)
            }, executor, files,
        )

        coordinator.start()
        val first = store.snapshot()
        assertTrue(first.bootstrap.isComplete)
        assertEquals(3, first.entries.size)
        assertEquals(0, runtimeCalls)
        assertEquals(0, chrome.copies)
        assertEquals(chromeFile.absolutePath, store.record(BuiltInApps.CHROME.appId)?.baseApkPath)
    }

    @Test fun onlyMissingPersistedFileRerunsAndOldChromeAssetsPathMigrates() {
        val persistence = MemoryPersistence()
        val chrome = FakeChrome(manifest, chromeBytes)
        val files = temp.newFolder("files")
        val chromeLegacy = PersistedItem.fromReady(BuiltInApps.CHROME.copy(
            source = BootstrapSource.PREINSTALLED_PACKAGE, packageName = manifest.packageName,
            versionName = manifest.versionName, versionCode = manifest.versionCode,
            signerSha256 = manifest.signingCertificateSha256,
            baseApkPath = "assets://preinstalled/chrome/base.apk",
            verifiedSha256 = manifest.sha256, licenseNote = manifest.licenseNote, ready = true,
        ), 3)
        persistence.write(BuiltInApps.CHROME.appId, chromeLegacy)
        persistence.write(BuiltInApps.DSH.appId, PersistedItem.fromReady(BuiltInApps.DSH.copy(ready = true), 4))
        val missingMarket = File(files, "bootstrap/missing.apk")
        persistence.write(BuiltInApps.QQ_DOWNLOADER.appId, PersistedItem.fromReady(
            BuiltInApps.QQ_DOWNLOADER.copy(
                source = BootstrapSource.OFFICIAL_DOWNLOAD, packageName = marketConfig.packageName,
                versionCode = 9, versionName = "9", signerSha256 = marketConfig.signingCertificateSha256,
                baseApkPath = missingMarket.absolutePath, ready = true,
            ), 6))
        val downloader = FakeDownloader(temp.root)
        var runtimeCalls = 0
        val store = CatalogStore()
        val coordinator = BootstrapCoordinator(
            store, FakeHost(), object : DshRuntimeProbe {
                override fun runtime(): DshRuntimeStatus { runtimeCalls++; return DshRuntimeStatus(true, "r1") }
            }, chrome, object : DownloadConfigurationProbe { override fun config(appId: AppId) = marketConfig },
            downloader, persistence, object : ArchiveInspector { override fun inspect(file: File) =
                if (file.parentFile?.name == "chrome") chromeArchive() else packageInfo(marketConfig.packageName)
            }, DirectExecutor(), files,
        )
        coordinator.start()
        assertEquals(0, runtimeCalls)
        assertEquals(1, chrome.copies)
        assertEquals(1, downloader.calls)
        val migrated = requireNotNull(store.record(BuiltInApps.CHROME.appId))
        assertEquals(File(files, "preinstalled/chrome/base.apk").absolutePath, migrated.baseApkPath)
        assertFalse(migrated.baseApkPath!!.startsWith("assets://"))
        assertEquals(migrated.baseApkPath, persistence.read(BuiltInApps.CHROME.appId)?.baseApkPath)
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)

        val (restored, restart) = fixture(persistence = persistence, filesDir = files, config = marketConfig,
            executor = Executor { throw AssertionError("Migration must not schedule any bootstrap work twice") })
        val first = restored.snapshot()
        assertEquals(store.snapshot().entries, first.entries)
        assertTrue(first.bootstrap.isComplete)
        assertEquals(IconSource.PackageIcon(manifest.packageName, migrated.baseApkPath),
            restored.record(BuiltInApps.CHROME.appId)?.iconSource)
        restart.start()
        assertEquals(first.generation, restored.snapshot().generation)
    }

    @Test fun removedMarkerIsRestoredBeforeWorkIsQueued() {
        val persistence = MemoryPersistence()
        persistence.write(BuiltInApps.CHROME.appId, PersistedItem(
            BootstrapPhase.USER_REMOVED, 8, BootstrapSource.PREINSTALLED_PACKAGE, true, false))
        var queued = 0
        val executor = Executor { queued++ }
        val store = CatalogStore()
        val coordinator = BootstrapCoordinator(
            store, FakeHost(), object : DshRuntimeProbe { override fun runtime() = DshRuntimeStatus(true) },
            FakeChrome(), object : DownloadConfigurationProbe { override fun config(appId: AppId) = null },
            FakeDownloader(temp.root), persistence, object : ArchiveInspector {
                override fun inspect(file: File) = null
            }, executor, filesDir,
        )
        coordinator.start()
        assertEquals(BootstrapPhase.USER_REMOVED, store.state(BuiltInApps.CHROME.appId)?.phase)
        assertEquals(8, store.state(BuiltInApps.CHROME.appId)?.attempt)
        assertEquals(2, queued)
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
            if (restoring) {
                assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.DSH.appId)?.phase)
            } else {
                assertEquals(BootstrapError("ABI_MISMATCH", "设备不支持 ABI", false), store.state(BuiltInApps.DSH.appId)?.error)
            }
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

    @Test fun marketDownloadWithUnsupportedAbiFailsInsteadOfFalseReady() {
        // x86_64 device, downloaded market APK is arm64-only: bootstrap
        // must publish FAILED/ABI_MISMATCH, never READY (launch would
        // only die as WRONG_ABI). Generic ABI gate, no package branch.
        val (store, coordinator) = fixture(
            host = FakeHost(supportedAbis = setOf("x86_64")), config = marketConfig)
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        val state = requireNotNull(store.state(BuiltInApps.QQ_DOWNLOADER.appId))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        assertEquals("ABI_MISMATCH", state.error?.code)
        assertTrue(store.snapshot().entries.none { it.appId == BuiltInApps.QQ_DOWNLOADER.appId })
    }

    @Test fun marketDownloadWithOnly32BitSupportedAbiFailsInsteadOfFalseReady() {
        // final28 wqf: x86_64 emulator also lists 32-bit x86 as
        // supported, and the downloaded APK carries arm64-v8a + x86
        // libraries. The union gate passed it READY; the 64-bit guest
        // launch gate then rejected it WRONG_ABI. A supported 64-bit
        // ABI is required.
        val (store, coordinator) = fixture(
            host = FakeHost(supportedAbis = setOf("x86_64", "x86")), config = marketConfig,
            archive = { packageInfo(marketConfig.packageName)
                .copy(abis = setOf("arm64-v8a", "armeabi-v7a", "x86")) })
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        val state = requireNotNull(store.state(BuiltInApps.QQ_DOWNLOADER.appId))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        assertEquals("ABI_MISMATCH", state.error?.code)
    }

    @Test fun abiGateRequiresShared64BitAbiAcrossNativeApks() {
        val supports = { abi: String -> abi in setOf("x86_64", "x86", "arm64-v8a") }
        // Base and split disagree on 64-bit ABI: no shared launch ABI.
        assertTrue(!abiLaunchable(setOf("arm64-v8a", "x86_64"),
            listOf(setOf("arm64-v8a"), setOf("x86_64")), null, supports))
        // Shared x86_64 across native APKs, empty split ignored.
        assertTrue(abiLaunchable(setOf("x86_64", "x86"),
            listOf(setOf("x86_64", "x86"), emptySet(), setOf("x86_64")), "x86_64", supports))
        // 32-bit primaryCpuAbi cannot run in the 64-bit guest process.
        assertTrue(!abiLaunchable(setOf("x86_64"), emptyList(), "x86", supports))
        // No native facts: pure-Java / unknown stays launchable.
        assertTrue(abiLaunchable(emptySet(), emptyList(), null, supports))
    }

    @Test fun marketDownloadWithoutNativeLibrariesIsReadyOnAnyAbi() {
        // Empty abis = no native libraries seen (pure-Java package);
        // the ABI gate must not reject it.
        val (store, coordinator) = fixture(
            host = FakeHost(supportedAbis = setOf("x86_64")), config = marketConfig,
            archive = { packageInfo(marketConfig.packageName).copy(abis = emptySet()) })
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        assertEquals(BootstrapPhase.READY, store.state(BuiltInApps.QQ_DOWNLOADER.appId)?.phase)
    }

    @Test fun hostMarketWithUnsupportedAbiFailsInsteadOfFalseReady() {
        val host = FakeHost(market = packageInfo(marketConfig.packageName),
            supportedAbis = setOf("x86_64"))
        val (store, coordinator) = fixture(host = host)
        coordinator.retry(BuiltInApps.QQ_DOWNLOADER.appId)
        val state = requireNotNull(store.state(BuiltInApps.QQ_DOWNLOADER.appId))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        assertEquals("ABI_MISMATCH", state.error?.code)
        assertTrue(store.snapshot().entries.none { it.appId == BuiltInApps.QQ_DOWNLOADER.appId })
    }

    @Test fun persistedMarketReadyWithUnsupportedAbiDoesNotRestoreAsReady() {
        // READY persisted before the ABI gate (arm64-only download on
        // x86_64) must heal to FAILED/ABI_MISMATCH on start, without
        // re-downloading.
        val files = temp.newFolder("abi-restore")
        val marketFile = marketApkPath(files, 19)
        marketFile.parentFile.mkdirs()
        marketFile.writeBytes(fakeMarketApk)
        val persistence = MemoryPersistence()
        persistence.write(BuiltInApps.QQ_DOWNLOADER.appId, PersistedItem.fromReady(
            BuiltInApps.QQ_DOWNLOADER.copy(
                source = BootstrapSource.OFFICIAL_DOWNLOAD, packageName = marketConfig.packageName,
                versionCode = 19, versionName = "1", signerSha256 = marketConfig.signingCertificateSha256,
                baseApkPath = marketFile.absolutePath, baseApkBytes = marketFile.length(), ready = true,
            ), 2))
        val downloader = FakeDownloader(temp.root)
        val (store, coordinator) = fixture(
            host = FakeHost(supportedAbis = setOf("x86_64")), config = marketConfig,
            downloader = downloader, persistence = persistence, filesDir = files)
        coordinator.start()
        val state = requireNotNull(store.state(BuiltInApps.QQ_DOWNLOADER.appId))
        assertEquals(BootstrapPhase.FAILED, state.phase)
        assertEquals("ABI_MISMATCH", state.error?.code)
        assertEquals(0, downloader.calls)
        assertTrue(store.snapshot().entries.none { it.appId == BuiltInApps.QQ_DOWNLOADER.appId })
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
        val c = BootstrapCoordinator(store, host, object : DshRuntimeProbe { override fun runtime(): DshRuntimeStatus { probes++; return DshRuntimeStatus(true, "r1") } }, FakeChrome(manifest, chromeBytes), object : DownloadConfigurationProbe { override fun config(appId: AppId) = null }, FakeDownloader(temp.root), persistence, object : ArchiveInspector { override fun inspect(file: File) = chromeArchive() }, DirectExecutor(), filesDir)
        c.start()
        assertEquals(1, store.snapshot().entries.count { it.appId == BuiltInApps.DSH.appId })
        assertEquals(0, probes)
        assertEquals(4, store.state(BuiltInApps.DSH.appId)?.attempt)
        assertTrue(store.snapshot().entries.any { it.appId == BuiltInApps.DSH.appId })
    }
    @Test fun failedRenameCopiesAndVerifiesBeforeReplacingTheTarget() {
        val source = object : File(temp.root, "download.apk") {
            override fun renameTo(dest: File): Boolean = false
        }
        source.writeBytes(fakeMarketApk)
        val directory = temp.newFolder("target")
        val target = File(directory, "stable.apk").apply { writeBytes(chromeBytes) }

        try {
            moveFile(source, target, "0".repeat(64))
            fail("Expected a hash mismatch")
        } catch (_: java.io.IOException) {
            assertArrayEquals(chromeBytes, target.readBytes())
            assertArrayEquals(fakeMarketApk, source.readBytes())
            assertEquals(listOf(target), directory.listFiles()?.toList())
        }

        moveFile(source, target, marketConfig.sha256)
        assertArrayEquals(fakeMarketApk, target.readBytes())
        assertFalse(source.exists())
        assertEquals(listOf(target), directory.listFiles()?.toList())
    }

    @Test fun officialDownloadSurvivesRestartAndMissingFileRequiresRetry() {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val directory = temp.newFolder("catalog")
        val persistence = FileBootstrapPersistence(directory)
        val downloader = FakeDownloader(temp.root)
        val filesDir = temp.newFolder("market-stable")
        val chrome = FakeChrome(manifest, chromeBytes)
        fun newSession(executor: Executor = DirectExecutor()) = fixture(chrome = chrome, config = marketConfig,
            downloader = downloader, persistence = persistence, filesDir = filesDir, executor = executor)

        val (first, initial) = newSession()
        initial.start()
        val record = requireNotNull(first.record(id))
        assertTrue(record.ready)
        assertEquals(BootstrapSource.OFFICIAL_DOWNLOAD, record.source)
        assertEquals(1, downloader.calls)
        assertEquals(IconSource.PackageIcon(marketConfig.packageName, record.baseApkPath), record.iconSource)
        assertEquals(record, persistence.read(id)?.restore(BuiltInApps.QQ_DOWNLOADER))
        assertFalse(directory.listFiles().orEmpty().any { it.name.endsWith(".tmp") })

        val (second, restarted) = newSession(Executor { throw AssertionError("READY must not queue workers") })
        val firstFrame = second.snapshot()
        assertEquals(first.snapshot().entries, firstFrame.entries)
        assertTrue(firstFrame.bootstrap.isComplete)
        restarted.start()
        assertEquals(firstFrame.generation, second.snapshot().generation)
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.READY, second.state(id)?.phase)
        assertEquals(record, second.record(id))
        assertTrue(second.snapshot().bootstrap.isComplete)

        assertTrue(File(requireNotNull(record.baseApkPath)).delete())
        val unaffected = firstFrame.entries.filterNot { it.appId == id }
        val (third, missing) = newSession()
        val subscription = third.subscribe { snapshot ->
            assertEquals(unaffected, snapshot.entries.filterNot { it.appId == id })
            assertTrue(snapshot.bootstrap.states.filterNot { it.appId == id }.all { it.phase == BootstrapPhase.READY })
        }
        missing.start()
        subscription.close()
        assertEquals(1, chrome.copies)
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.FAILED, third.state(id)?.phase)
        assertEquals("DOWNLOAD_SOURCE_MISSING", third.state(id)?.error?.code)
        assertTrue(third.state(id)?.error?.retryable == true)
        assertTrue(third.snapshot().entries.none { it.appId == id })

        val (stillMissing, restartBeforeRetry) = newSession(Executor { throw AssertionError("Must wait for explicit retry") })
        restartBeforeRetry.start()
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.FAILED, stillMissing.state(id)?.phase)

        missing.retry(id)
        assertEquals(2, downloader.calls)
        assertEquals(BootstrapPhase.READY, third.state(id)?.phase)
        assertEquals(1, third.state(id)?.attempt)
        assertEquals(marketApkPath(filesDir, record.versionCode!!).absolutePath, third.record(id)?.baseApkPath)
    }

    @Test fun missingChromeQueuesOnlyItsRepairWhileDshAndDownloadedMarketStayReady() {
        val saved = FileBootstrapPersistence(temp.newFolder("saved"))
        val downloader = FakeDownloader(temp.root)
        val chrome = FakeChrome(manifest, chromeBytes)
        fun session(executor: Executor) = fixture(chrome = chrome, config = marketConfig,
            persistence = saved, filesDir = filesDir, downloader = downloader, executor = executor)
        val (initial, start) = session(DirectExecutor())
        start.start()
        val id = BuiltInApps.CHROME.appId
        val file = File(requireNotNull(initial.record(id)?.baseApkPath))
        assertTrue(file.delete())
        val otherEntries = initial.snapshot().entries.filterNot { it.appId == id }
        assertEquals(2, otherEntries.size)
        val work = mutableListOf<Runnable>()
        val (store, restart) = session(Executor { work.add(it) })
        store.subscribe { snapshot ->
            assertEquals(otherEntries, snapshot.entries.filterNot { it.appId == id })
            assertTrue(snapshot.bootstrap.isComplete)
        }
        restart.start()
        assertFalse(file.exists())
        work.single().run()
        assertTrue(file.isFile)
        assertEquals(2, chrome.copies)
        assertEquals(1, downloader.calls)
        assertEquals(initial.snapshot().entries, store.snapshot().entries)
    }

    @Test fun legacyDownloadWithoutAPathDownloadsOnceAndIsReusedOnRestart() {
        val id = BuiltInApps.QQ_DOWNLOADER.appId
        val old = requireNotNull(BootstrapPersistenceCodec.decode("READY\n2\nOFFICIAL_DOWNLOAD\nfalse\ntrue"))
        val persistence = MemoryPersistence()
        persistence.write(id, old)
        val downloader = FakeDownloader(temp.root)
        val (store, coordinator) = fixture(config = marketConfig, downloader = downloader, persistence = persistence)
        coordinator.start()
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.READY, store.state(id)?.phase)
        assertEquals(2, store.state(id)?.attempt)

        val (restored, restart) = fixture(config = marketConfig, downloader = downloader, persistence = persistence)
        restart.start()
        assertEquals(1, downloader.calls)
        assertEquals(BootstrapPhase.READY, restored.state(id)?.phase)
        assertEquals(store.record(id), restored.record(id))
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
