package dev.agentphone.catalog

import dev.agentphone.contracts.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.Executor

data class HostPackageInfo(val packageName: String, val label: String, val versionName: String?, val versionCode: Long, val sourceDir: String, val splitSourceDirs: List<String>, val signerSha256: String?, val abis: Set<String>,
    /** Native ABIs per APK (base first, then splits); empty = unknown. */
    val apkAbis: List<Set<String>> = emptyList(),
    /** Split names aligned with [splitSourceDirs]; empty when unknown. */
    val splitNames: List<String> = emptyList(),
    /** ApplicationInfo.primaryCpuAbi / nativeLibraryDir, when known. */
    val primaryCpuAbi: String? = null, val nativeLibraryDir: String? = null,
    /** uses-library shared library APK paths, when known. */
    val sharedLibraryPaths: List<String> = emptyList())
interface HostPackageProbe {
    fun find(packageName: String): HostPackageInfo?
    fun supportsAbi(abi: String): Boolean

    /** Android overrides this to avoid opening the host APKs on the startup thread. */
    fun unchanged(record: CatalogRecord): Boolean {
        val current = find(record.packageName ?: return false) ?: return false
        // Generic ABI gate for every host-referenced guest, not only
        // Chrome: a package whose native ABIs are all unsupported (or
        // whose primaryCpuAbi is unsupported) can never launch as a
        // guest, so a persisted READY must not be restored. Empty abis
        // means no native libraries were seen (pure-Java package).
        return record.matchesHost(current) &&
            abiLaunchable(current.abis, current.apkAbis, current.primaryCpuAbi, ::supportsAbi)
    }
}

private val ABI_64_BIT = setOf("arm64-v8a", "x86_64")

/**
 * Mirrors the launch gate (PackageSetValidator): a guest runs in a
 * 64-bit host process, so some device-supported 64-bit ABI must be
 * present in EVERY native-bearing APK of the set (base + splits).
 * The union rule this replaces let a package carrying e.g. arm64-v8a
 * plus 32-bit x86 publish READY on x86_64 and then die at launch as
 * WRONG_ABI. Empty facts mean no native libraries were seen
 * (pure-Java package) or the facts are unknown; both stay launchable.
 * Generic: keyed only on ABI facts, no package branching.
 */
internal fun abiLaunchable(
    abis: Set<String>,
    apkAbis: List<Set<String>>,
    primaryCpuAbi: String?,
    supportsAbi: (String) -> Boolean,
): Boolean {
    fun supported64(abi: String) = abi in ABI_64_BIT && supportsAbi(abi)
    if (primaryCpuAbi != null && !supported64(primaryCpuAbi)) return false
    val nativeApks = apkAbis.filter { it.isNotEmpty() }
    if (nativeApks.isNotEmpty()) {
        return ABI_64_BIT.any { abi -> supported64(abi) && nativeApks.all { abi in it } }
    }
    return abis.isEmpty() || abis.any(::supported64)
}

internal fun CatalogRecord.matchesHost(current: HostPackageInfo) =
    packageName == current.packageName && versionCode == current.versionCode &&
        signerSha256 != null && signerSha256 == current.signerSha256 &&
        baseApkPath == current.sourceDir && splitApkPaths == current.splitSourceDirs

interface DshRuntimeProbe {
    fun isCurrent(): Boolean = true
    fun runtime(): DshRuntimeStatus
}
data class DshRuntimeStatus(
    val ready: Boolean, val version: String? = null, val code: String? = null,
    val message: String? = null, val retryable: Boolean = true,
)
interface PreinstalledChromeProbe {
    fun chrome(): PreinstalledPackageManifest?
    fun assetExists(path: String): Boolean
    /** Stream the asset to [file] and return the SHA-256 of those same bytes. */
    fun copyAssetTo(path: String, file: File): String
}
data class DownloadConfiguration(val url: String, val sha256: String, val signingCertificateSha256: String, val packageName: String)
interface DownloadConfigurationProbe { fun config(appId: AppId): DownloadConfiguration? }
data class DownloadedPackage(val file: File, val sha256: String)
interface PackageDownloader { @Throws(Exception::class) fun download(url: String, onProgress: (Long, Long?) -> Unit): DownloadedPackage }
interface BootstrapPersistence {
    fun read(appId: AppId): PersistedItem?
    fun write(appId: AppId, item: PersistedItem)
    fun list(): List<PersistedItem> = emptyList()
}
interface ArchiveInspector {
    fun inspect(file: File): HostPackageInfo?
    /** Native ABIs in [file] (empty = none seen); cheap zip scan on Android. */
    fun abis(file: File): Set<String> = inspect(file)?.abis.orEmpty()
}

/** Publish only a complete APK, even when the source is on another filesystem. */
internal fun moveFile(source: File, target: File, expectedSha256: String?) {
    if (source.renameTo(target)) return

    val size = source.length()
    val pending = File.createTempFile("apk-", ".tmp", target.absoluteFile.parentFile)
    try {
        val hash = source.inputStream().use { input ->
            pending.outputStream().use { output -> Sha256.copyAndHash(input, output) }
        }
        if (pending.length() != size || (expectedSha256 != null && !hash.equals(expectedSha256, true))) {
            throw IOException("复制 APK 校验失败：${target.name}")
        }
        if (!pending.renameTo(target)) throw IOException("无法保存 ${target.name}，请检查存储空间后重试")
        source.delete()
    } finally {
        pending.delete()
    }
}

/** Restore completed items before the first snapshot. Only unresolved items need worker IO. */
class BootstrapCoordinator(
    private val store: CatalogStore, private val host: HostPackageProbe, private val dsh: DshRuntimeProbe,
    private val chrome: PreinstalledChromeProbe, private val downloads: DownloadConfigurationProbe,
    private val downloader: PackageDownloader, private val persistence: BootstrapPersistence,
    private val archiveInspector: ArchiveInspector, private val executor: Executor,
    private val filesDir: File,
) {
    private val chromeFile = File(filesDir, "preinstalled/chrome/base.apk")
    private val downloadDir = File(filesDir, "bootstrap")
    private fun marketFile(version: Long) = marketApkPath(filesDir, version)

    init {
        BuiltInApps.all.forEach { base ->
            val saved = try { persistence.read(base.appId) } catch (_: Exception) { null }
            if (saved == null) return@forEach
            if (saved.userRemoved || saved.phase == BootstrapPhase.USER_REMOVED) {
                store.markUserRemoved(base.appId, saved.attempt)
            } else if (saved.ready && saved.phase == BootstrapPhase.READY) {
                val record = saved.restore(base)
                if (record.packageName != base.packageName || record.displayName.isBlank()) return@forEach
                store.upsert(record, BootstrapState(
                    base.appId, BootstrapPhase.READY, attempt = saved.attempt, source = saved.source,
                ))
            }
        }
    }

    private var started = false
    @Synchronized fun start() {
        if (started) return
        started = true
        val pending = BuiltInApps.all.filterNot { base ->
            try {
                restore(base, persistence.read(base.appId))
            } catch (_: Exception) {
                // A failed probe must not block the other entries or crash Activity creation.
                false
            }
        }
        pending.forEach { app -> executor.execute { process(app.appId, false) } }
        val dynamic = runCatching { persistence.list() }.getOrDefault(emptyList())
            .filter { it.appId?.value?.startsWith("app.") == true }
        if (dynamic.isNotEmpty()) executor.execute { restoreDynamic(dynamic) }
    }
    fun retry(appId: AppId) { require(BuiltInApps.all.any { it.appId == appId }); executor.execute { process(appId, true) } }
    @Synchronized fun markUserRemoved(appId: AppId) {
        val current = persistence.read(appId)
        BuiltInApps.all.firstOrNull { it.appId == appId }?.let { base ->
            persistence.write(appId, PersistedItem(BootstrapPhase.USER_REMOVED, current?.attempt ?: 0, current?.source ?: base.source, true, false))
        }
        store.markUserRemoved(appId, current?.attempt ?: 0)
    }

    /** Only explicit, validated host reinstallation may replace a built-in removal marker. */
    @Synchronized fun publishHostInstall(record: CatalogRecord) {
        require(record.ready && record.source == BootstrapSource.HOST_REFERENCE)
        require(BuiltInApps.all.any { it.appId == record.appId && it.packageName == record.packageName })
        val attempt = store.state(record.appId)?.attempt ?: 0
        persistence.write(record.appId, PersistedItem.fromReady(record, attempt))
        store.upsert(record, BootstrapState(record.appId, BootstrapPhase.READY, attempt = attempt, source = record.source))
    }

    private fun restore(base: CatalogRecord, saved: PersistedItem?): Boolean {
        if (saved == null) return false
        if (saved.userRemoved || saved.phase == BootstrapPhase.USER_REMOVED) {
            store.markUserRemoved(base.appId, saved.attempt)
            return true
        }
        if (!saved.ready || saved.phase != BootstrapPhase.READY) return false
        val record = saved.restore(base)
        if (record.packageName != base.packageName || record.displayName.isBlank()) return false
        val restored = when (saved.source) {
            BootstrapSource.LOCAL_RUNTIME -> record.takeIf { it.appId == BuiltInApps.DSH.appId && dsh.isCurrent() }
            BootstrapSource.HOST_REFERENCE -> record.takeIf { hostStillValid(it) }
            BootstrapSource.PREINSTALLED_PACKAGE -> record.takeIf { chromeStillValid(it) }
            BootstrapSource.OFFICIAL_DOWNLOAD -> {
                if (record.appId != BuiltInApps.QQ_DOWNLOADER.appId) return false
                val file = File(record.baseApkPath ?: return false)
                if (!record.filesPresent(file)) {
                    // Legacy records lack a size receipt. Let the worker repair them once.
                    if (record.baseApkBytes == null) return false
                    // Keep the receipt so another restart still waits for explicit retry.
                    store.upsert(record.copy(ready = false), BootstrapState(
                        record.appId, BootstrapPhase.FAILED, attempt = saved.attempt, source = record.source,
                        error = BootstrapError("DOWNLOAD_SOURCE_MISSING", "应用宝安装包缺失或不完整，请重试下载", true),
                    ))
                    return true
                }
                // A persisted READY from before the ABI gate (e.g. an
                // arm64-only market APK downloaded on x86_64) must not
                // restore as READY: it would only fail at launch with
                // WRONG_ABI. Record FAILED/ABI_MISMATCH and wait for an
                // explicit retry instead of re-downloading every start.
                val downloadedAbis = archiveInspector.abis(file)
                if (abiMismatch(downloadedAbis)) {
                    store.upsert(record.copy(ready = false), BootstrapState(
                        record.appId, BootstrapPhase.FAILED, attempt = saved.attempt, source = record.source,
                        error = BootstrapError("ABI_MISMATCH",
                            "应用宝安装包原生 ABI（${downloadedAbis.sorted().joinToString()}）与设备不符，无法在容器内启动，请在匹配 ABI 的设备上重试", true),
                    ))
                    return true
                }
                migrateDownload(record, file, saved.attempt)
            }
        } ?: return false
        store.upsert(restored, BootstrapState(base.appId, BootstrapPhase.READY,
            attempt = saved.attempt, source = saved.source))
        return true
    }

    /**
     * True when a package carries native libraries but none for a
     * device-supported ABI, so it cannot launch as a guest (the launch
     * gate would reject it as WRONG_ABI). Bootstrap must therefore not
     * publish READY for it. Empty [abis] means no native libraries were
     * seen (pure-Java package) and is not a mismatch. Generic: applies
     * to every guest package, keyed only on ABI facts.
     */
    private fun abiMismatch(abis: Set<String>): Boolean =
        !abiLaunchable(abis, emptyList(), null, host::supportsAbi)

    private fun abiMismatch(info: HostPackageInfo): Boolean =
        !abiLaunchable(info.abis, info.apkAbis, info.primaryCpuAbi, host::supportsAbi)

    private fun hostStillValid(record: CatalogRecord): Boolean {
        val trusted = when (record.appId) {
            BuiltInApps.CHROME.appId -> chrome.chrome()?.abi?.let(host::supportsAbi) == true &&
                record.signerSha256 == chrome.chrome()?.signingCertificateSha256
            BuiltInApps.QQ_DOWNLOADER.appId -> downloads.config(record.appId)?.let {
                isValidMarketConfig(it) && it.signingCertificateSha256.equals(record.signerSha256, true)
            } ?: true
            else -> false
        }
        return trusted && host.unchanged(record)
    }

    private fun chromeStillValid(record: CatalogRecord, verifyBytes: Boolean = false): Boolean {
        if (record.appId != BuiltInApps.CHROME.appId || record.baseApkPath != chromeFile.absolutePath ||
            !record.filesPresent(chromeFile)) return false
        val pin = chrome.chrome() ?: return false
        val savedHash = record.verifiedSha256 ?: record.apkSha256
        if (pin.appId != record.appId || pin.packageName != record.packageName ||
            pin.sha256 != savedHash || pin.signingCertificateSha256 != record.signerSha256 ||
            pin.versionCode != record.versionCode || pin.versionName != record.versionName ||
            !host.supportsAbi(pin.abi) || pin.licenseNote.isBlank()) return false
        val stamp = record.apkStamp
        if (stamp != null && stamp == ApkStamp.read(chromeFile)) return true
        if (stamp == null && record.baseApkBytes != null && record.verifiedSha256 != null) return true
        return verifyBytes && Sha256.hex(chromeFile) == pin.sha256
    }

    private fun CatalogRecord.filesPresent(file: File): Boolean =
        file.isFile && file.canRead() && file.length() > 0 &&
            (baseApkBytes == null || file.length() == baseApkBytes) &&
            splitApkPaths.all { File(it).isFile }

    private fun migrateDownload(record: CatalogRecord, file: File, attempt: Int): CatalogRecord? {
        // Migrate the verified legacy file, even if an unrelated same-size target exists.
        val inDownloadDir = runCatching { file.parentFile?.canonicalFile == downloadDir.canonicalFile }.getOrDefault(false)
        if (record.versionCode != null && inDownloadDir && file.name.startsWith("bootstrap-")) {
            val stable = marketFile(record.versionCode)
            stable.parentFile?.mkdirs()
            val expectedHash = record.verifiedSha256 ?: record.apkSha256
            try {
                moveFile(file, stable, expectedHash)
            } catch (_: IOException) {
                // Migration is optional while the original file is still usable.
                return record.takeIf { it.filesPresent(file) }
            }
            val migrated = record.copy(baseApkPath = stable.absolutePath, baseApkBytes = stable.length())
            try {
                persistence.write(record.appId, PersistedItem.fromReady(migrated, attempt))
            } catch (_: IOException) {
                moveFile(stable, file, expectedHash)
                return record
            }
            return migrated
        }
        return record
    }

    private fun dynamicRecord(saved: PersistedItem, id: AppId, packageName: String): CatalogRecord {
        val path = saved.baseApkPath?.takeIf { it.startsWith("/") }
        val icon = IconSource.PackageIcon(packageName, path)
        return saved.restore(CatalogRecord(id, packageName, icon, store.nextSortOrder(), saved.source,
            packageName = packageName))
    }

    private fun restoreDynamic(items: List<PersistedItem>) {
        for (saved in items.sortedBy { it.sortOrder ?: Int.MAX_VALUE }) {
            val pkg = saved.packageName ?: continue
            val id = saved.appId ?: continue
            if (id.value != "app.$pkg" || saved.userRemoved || !saved.ready || saved.phase != BootstrapPhase.READY) continue
            val archive = saved.source == BootstrapSource.OFFICIAL_DOWNLOAD
            val record = dynamicRecord(saved, id, pkg)
            fun unavailable(code: String, detail: String) {
                // Retain the last verified identity on disk for continuity checks on retry.
                store.upsert(record.copy(ready = false), BootstrapState(id, BootstrapPhase.FAILED,
                    error = BootstrapError(code, "$pkg（${saved.baseApkPath ?: "无"}）$detail。请检查来源并点重试重新装入。", true), attempt = saved.attempt,
                    source = saved.source, displayName = record.displayName))
            }
            try {
                val info = when (saved.source) {
                    BootstrapSource.HOST_REFERENCE -> host.find(pkg)
                    BootstrapSource.OFFICIAL_DOWNLOAD -> {
                        val file = saved.baseApkPath?.let(::File)
                        if (file == null || !file.isFile || saved.splitApkPaths.any { !File(it).isFile }) {
                            unavailable("DOWNLOAD_SOURCE_MISSING", "下载来源已缺失，请重试")
                            continue
                        }
                        val published = saved.binding?.basePath?.let(::File)
                        if (published != null && (!published.isFile || published.canWrite())) {
                            unavailable("DOWNLOAD_SOURCE_MISSING", "引擎 APK 已缺失或可写，请重新装入")
                            continue
                        }
                        if (saved.apkSha256 != null && (Sha256.hex(file) != saved.apkSha256 ||
                                published != null && Sha256.hex(published) != saved.apkSha256)) {
                            unavailable("HASH_MISMATCH", "下载文件摘要发生变化")
                            continue
                        }
                        archiveInspector.inspect(file)
                    }
                    else -> continue
                }
                when {
                    info == null && !archive -> unavailable("HOST_SOURCE_MISSING", "宿主来源包已卸载或不可见")
                    info == null || info.packageName != pkg -> unavailable("PACKAGE_MISMATCH", "应用包不可解析或包名不符")
                    info.signerSha256.isNullOrBlank() || info.signerSha256 != saved.signerSha256 ->
                        unavailable("SIGNATURE_MISMATCH", "应用签名不连续")
                    abiMismatch(info) -> unavailable("ABI_MISMATCH", "设备不支持应用 ABI")
                    info.versionCode != saved.versionCode -> unavailable("VERSION_CHANGED", "来源版本已变化，请重新装入")
                    else -> store.upsert(if (archive) record else fromHost(record, info,
                        info.label.ifBlank { record.displayName }, saved.source), BootstrapState(id,
                        BootstrapPhase.READY, attempt = saved.attempt, source = saved.source))
                }
            } catch (e: Exception) {
                unavailable("RESTORE_FAILED", e.message ?: "恢复应用失败")
            }
        }
    }

    private fun process(id: AppId, explicitRetry: Boolean) {
        val base = BuiltInApps.all.first { it.appId == id }
        val saved = persistence.read(id)
        if (saved?.userRemoved == true || saved?.phase == BootstrapPhase.USER_REMOVED || store.isUserRemoved(id)) {
            store.markUserRemoved(id, saved?.attempt ?: 0)
            return
        }
        val attempt = (saved?.attempt ?: store.state(id)?.attempt ?: 0) + if (explicitRetry) 1 else 0
        try {
            val repairingReady = !explicitRetry && saved?.ready == true && saved.phase == BootstrapPhase.READY
            if (repairingReady && id == BuiltInApps.CHROME.appId &&
                saved?.source == BootstrapSource.PREINSTALLED_PACKAGE &&
                chromeStillValid(saved.restore(base), verifyBytes = true)) return
            if (!explicitRetry && saved?.ready == true && saved.phase == BootstrapPhase.READY &&
                saved.source == BootstrapSource.HOST_REFERENCE && base.packageName != null) {
                return revalidateHost(base, saved.restore(base), attempt)
            }
            set(base.copy(ready = false), BootstrapPhase.PENDING, attempt)
            when (id) {
                BuiltInApps.DSH.appId -> processDsh(base, attempt)
                BuiltInApps.CHROME.appId -> processChrome(base, attempt, silentRestore = repairingReady)
                BuiltInApps.QQ_DOWNLOADER.appId -> processMarket(base, attempt)
            }
        } catch (e: Exception) {
            failed(store.record(id) ?: base, attempt, "BOOTSTRAP_ERROR",
                "${base.displayName} 无法完成装入（${base.packageName ?: id.value}）：${e.message ?: e.javaClass.name}。请检查可用空间和来源后点重试。")
        }
    }

    private fun revalidateHost(base: CatalogRecord, record: CatalogRecord, attempt: Int) {
        val current = host.find(base.packageName.orEmpty())
            ?: return failed(record, attempt, "HOST_SOURCE_MISSING", "宿主来源包已卸载或不可见，保留记录并等待来源恢复")
        if (base.appId == BuiltInApps.CHROME.appId) {
            val expected = chrome.chrome()?.signingCertificateSha256
                ?: return failed(record, attempt, "MANIFEST_MISSING", "宿主 Chrome 无预装清单可比对签名")
            if (current.signerSha256 != expected) {
                return failed(record, attempt, "SIGNATURE_MISMATCH", "宿主 Chrome 签名与清单不符")
            }
            if (current.abis.none(host::supportsAbi)) {
                return failed(record, attempt, "ABI_MISMATCH",
                    "宿主 Chrome 未提供设备支持的 ABI（包内 ${current.abis.joinToString().ifBlank { "未探测到" }}）")
            }
        }
        if (base.appId == BuiltInApps.QQ_DOWNLOADER.appId) {
            val config = downloads.config(base.appId)
            if (config != null) {
                if (!isValidMarketConfig(config)) {
                    return failed(record, attempt, "DOWNLOAD_CONFIG_INVALID", "应用宝官方下载配置的 HTTPS 官方 CDN URL、包名、SHA-256 或签名字段无效")
                }
                if (current.signerSha256?.equals(config.signingCertificateSha256, ignoreCase = true) != true) {
                    return failed(record, attempt, "SIGNATURE_MISMATCH", "宿主应用宝签名与官方下载配置不符")
                }
            }
            if (abiMismatch(current)) {
                return failed(record, attempt, "ABI_MISMATCH",
                    "宿主应用宝原生 ABI（${current.abis.sorted().joinToString().ifBlank { current.primaryCpuAbi ?: "未探测到" }}）与设备不符，无法在容器内启动")
            }
        }
        return ready(fromHost(base, current, current.label.ifBlank { base.displayName }, BootstrapSource.HOST_REFERENCE), attempt)
    }

    private fun processDsh(base: CatalogRecord, attempt: Int) {
        set(base.copy(ready = false), BootstrapPhase.PREPARING, attempt)
        val status = dsh.runtime()
        if (!status.ready) {
            blocked(base, attempt, BootstrapPhase.FAILED, status.code ?: "RUNTIME_MISSING",
                status.message ?: "dsh 本地运行时资源未随包提供", status.retryable)
            return
        }
        ready(base.copy(source = BootstrapSource.LOCAL_RUNTIME, versionName = status.version, ready = true), attempt)
    }
    private fun processChrome(base: CatalogRecord, attempt: Int, silentRestore: Boolean = false) {
        val manifest = chrome.chrome()
        // 预装包 ABI 与设备不符（如 x64 模拟器包不含 arm64 Chrome）时，
        // 宿主同 ABI Chrome 仍可引用；两者皆无则如实报 ABI_MISMATCH 而非资产缺失。
        if (manifest != null && !host.supportsAbi(manifest.abi) &&
            host.find("com.android.chrome")?.abis?.none(host::supportsAbi) != false) {
            return failed(base, attempt, "ABI_MISMATCH",
                "Chrome 预装 ABI ${manifest.abi} 与设备不符，宿主也无同 ABI Chrome（模拟器 x64 包限制）")
        }
        if (manifest != null && chrome.assetExists(manifest.assetPath)) {
            if (!silentRestore) set(base.copy(source = BootstrapSource.PREINSTALLED_PACKAGE), BootstrapPhase.VERIFYING, attempt)
            if (manifest.appId != BuiltInApps.CHROME.appId) {
                return failed(base, attempt, "MANIFEST_MISMATCH", "Chrome 预装清单 appId 应为 ${BuiltInApps.CHROME.appId.value}，实际为 ${manifest.appId.value}")
            }
            if (manifest.packageName != "com.android.chrome") { failed(base, attempt, "PACKAGE_MISMATCH",
                "Chrome 清单 ${manifest.assetPath} 期望包名 com.android.chrome，实际 ${manifest.packageName}。请更新预装清单后点重试。"); return }
            if (!host.supportsAbi(manifest.abi)) { failed(base, attempt, "ABI_MISMATCH", "Chrome 预装 ABI ${manifest.abi} 与设备支持不符（模拟器 x64 包不含 arm64 Chrome 预装）"); return }
            if (manifest.licenseNote.isBlank()) { failed(base, attempt, "LICENSE_MISSING", "Chrome 预装清单缺少许可风险说明"); return }
            val directory = requireNotNull(chromeFile.parentFile)
            directory.mkdirs()
            val apk = File(directory, "base.pending.apk")
            try {
                if (chrome.copyAssetTo(manifest.assetPath, apk) != manifest.sha256) {
                    return failed(base, attempt, "HASH_MISMATCH", "Chrome 预装 APK SHA-256 与清单不符，请核对预装包后重试")
                }
                val archive = archiveInspector.inspect(apk)
                if (archive?.packageName != "com.android.chrome") { failed(base, attempt, "PACKAGE_MISMATCH", "预装 APK 无法解析为 com.android.chrome"); return }
                if (archive.signerSha256 != manifest.signingCertificateSha256) { failed(base, attempt, "SIGNATURE_MISMATCH", "Chrome APK 签名与清单不符"); return }
                if (archive.versionName != manifest.versionName || archive.versionCode != manifest.versionCode) {
                    return failed(base, attempt, "VERSION_MISMATCH",
                        "Chrome 预装 APK 版本与清单不符（清单 ${manifest.versionName} / ${manifest.versionCode}，APK ${archive.versionName ?: "未知"} / ${archive.versionCode}）")
                }
                if (manifest.abi !in archive.abis) {
                    val message = if (archive.abis.isEmpty()) "Chrome 预装 APK 未探到 ${manifest.abi} 原生库"
                        else "Chrome 预装 APK 不含 ${manifest.abi} 原生库（检测到 ${archive.abis.joinToString()}）"
                    return failed(base, attempt, "ABI_MISMATCH", message)
                }
                atomicMove(apk, chromeFile)
                ready(base.copy(
                    displayName = archive.label.ifBlank { base.displayName },
                    source = BootstrapSource.PREINSTALLED_PACKAGE,
                    packageName = archive.packageName, versionName = archive.versionName,
                    versionCode = archive.versionCode, signerSha256 = archive.signerSha256,
                    baseApkPath = chromeFile.absolutePath, baseApkBytes = chromeFile.length(),
                    verifiedSha256 = manifest.sha256, apkSha256 = manifest.sha256, apkStamp = ApkStamp.read(chromeFile),
                    licenseNote = manifest.licenseNote, ready = true,
                ), attempt)
                return
            } finally {
                apk.delete()
            }
        }
        val hostPkg = host.find("com.android.chrome")
        if (hostPkg == null) { failed(base, attempt, if (manifest == null) "MANIFEST_MISSING" else "PREINSTALLED_ASSET_MISSING",
            if (manifest == null) "Chrome 预装清单 assets://preinstalled/chrome/manifest.json 缺失，宿主包 com.android.chrome 也未安装。请恢复预装资源后点重试。"
            else "Chrome APK 资产 ${manifest.assetPath} 缺失，宿主包 com.android.chrome 也未安装。请恢复 APK 资源后点重试。"); return }
        if (manifest == null) { failed(base, attempt, "MANIFEST_MISSING", "宿主 Chrome 无预装清单可比对签名，无法核验 Google 签名"); return }
        if (hostPkg.signerSha256 != manifest.signingCertificateSha256) { failed(base, attempt, "SIGNATURE_MISMATCH",
            "宿主 Chrome 包 com.android.chrome 签名应为 ${manifest.signingCertificateSha256}，实际 ${hostPkg.signerSha256 ?: "无法读取"}。请检查宿主安装来源后点重试。"); return }
        if (hostPkg.abis.none(host::supportsAbi)) { failed(base, attempt, "ABI_MISMATCH",
            "宿主 Chrome 包 com.android.chrome ABI=${hostPkg.abis.joinToString().ifBlank { "未探测到" }} 与设备不符。请安装匹配版本后点重试。"); return }
        ready(fromHost(base, hostPkg, "Chrome", BootstrapSource.HOST_REFERENCE), attempt)
    }
    private fun processMarket(base: CatalogRecord, attempt: Int) {
        val config = downloads.config(base.appId)
        if (config != null && !isValidMarketConfig(config)) {
            failed(base, attempt, "DOWNLOAD_CONFIG_INVALID",
                "应用宝官方下载配置 assets://bootstrap/downloads.json 的 URL=${config.url}、包名=${config.packageName}、SHA-256 或签名字段无效，期望腾讯 imtt*.dd.qq.com HTTPS 和包名 com.tencent.android.qqdownloader。请修复随包配置后重试。")
            return
        }
        val pkg = host.find("com.tencent.android.qqdownloader")
        if (pkg != null && (config == null || pkg.signerSha256?.equals(config.signingCertificateSha256, ignoreCase = true) == true)) {
            // 没有配置时保留旧的宿主引用行为。有效配置存在时必须先匹配腾讯签名。
            // ABI gate: a host package with only unsupported native ABIs
            // (e.g. arm64-only on x86_64) must not publish READY; it
            // would fail at launch with WRONG_ABI. Fall through to the
            // official download when configured (it may carry a
            // supported ABI); without a config, fail honestly.
            if (!abiMismatch(pkg)) {
                ready(fromHost(base, pkg, pkg.label.ifBlank { base.displayName }, BootstrapSource.HOST_REFERENCE), attempt)
                return
            }
            if (config == null) {
                return failed(base, attempt, "ABI_MISMATCH",
                    "宿主应用宝原生 ABI（${pkg.abis.sorted().joinToString().ifBlank { pkg.primaryCpuAbi ?: "未探测到" }}）与设备不符，且无官方下载配置可换取匹配 ABI 的安装包")
            }
        }
        if (config == null) { blocked(base, attempt, BootstrapPhase.NEEDS_USER, "NO_DOWNLOAD_CONFIG",
            "宿主包 com.tencent.android.qqdownloader 未安装，且 assets://bootstrap/downloads.json 没有应用宝官方下载 URL、SHA-256 和签名配置。请补齐可信官方下载配置后点重试。"); return }
        val download = base.copy(source = BootstrapSource.OFFICIAL_DOWNLOAD)
        set(download, BootstrapPhase.ACQUIRING, attempt)
        val result = try {
            downloader.download(config.url) { done, total ->
                val size = total?.takeIf { it > 0 }
                val fraction = size?.let { (done.toFloat() / it).coerceIn(0f, 1f) }
                // ACQUIRING is already persisted. Byte counts only belong to the live snapshot.
                synchronized(this) {
                    if (!store.isUserRemoved(base.appId) && store.state(base.appId)?.phase != BootstrapPhase.READY) store.upsert(download, BootstrapState(
                        base.appId, BootstrapPhase.ACQUIRING, fraction, done, size,
                        attempt = attempt, source = download.source,
                    ))
                }
            }
        } catch (e: Exception) {
            return blocked(download, attempt, BootstrapPhase.WAITING_NETWORK, "DOWNLOAD_FAILED",
                "应用宝 ${config.packageName} 无法从 ${config.url} 下载 APK，实际错误：${e.message ?: e.javaClass.name}。请恢复网络后点重试重新下载。")
        }
        try {
            set(download, BootstrapPhase.VERIFYING, attempt)
            if (!isApkLike(result.file)) {
                return failed(download, attempt, "DOWNLOAD_NOT_APK", "${config.url} 应返回 ${config.packageName} APK，实际文件 ${result.file} 过小或缺少 ZIP 文件头，可能是网络校验页，请点重试重新下载。")
            }
            if (!result.sha256.equals(config.sha256, ignoreCase = true)) {
                return failed(download, attempt, "HASH_MISMATCH",
                    "应用宝包 ${config.packageName} 下载文件 ${result.file} 的 SHA-256 应为 ${config.sha256}，实际 ${result.sha256}。请删除损坏下载并点重试重新下载。")
            }
            val archive = archiveInspector.inspect(result.file)
            if (archive == null || archive.packageName != config.packageName) {
                return failed(download, attempt, "PACKAGE_MISMATCH",
                    "应用宝下载 APK ${result.file} 期望包名 ${config.packageName}，实际 ${archive?.packageName ?: "无法解析"}。请检查官方下载配置后点重试。")
            }
            if (!archive.signerSha256.equals(config.signingCertificateSha256, ignoreCase = true)) {
                return failed(download, attempt, "SIGNATURE_MISMATCH",
                    "应用宝 APK ${result.file} 签名应为 ${config.signingCertificateSha256}，实际 ${archive.signerSha256 ?: "无法读取"}。请检查官方下载来源并点重试。")
            }
            if (abiMismatch(archive)) {
                // Downloaded package verified but cannot run on this
                // device (e.g. arm64-only 应用宝 on x86_64): FAILED, not
                // a false READY that only dies at launch as WRONG_ABI.
                return failed(download, attempt, "ABI_MISMATCH",
                    "应用宝 APK ${result.file} 原生 ABI（${archive.abis.sorted().joinToString()}）与设备不符，无法在容器内启动。请在匹配 ABI 的设备上重试。")
            }
            set(download, BootstrapPhase.PREPARING, attempt)
            val stable = marketFile(archive.versionCode)
            stable.parentFile?.mkdirs()
            moveFile(result.file, stable, result.sha256)
            ready(download.copy(
                displayName = archive.label.ifBlank { base.displayName },
                packageName = archive.packageName,
                versionName = archive.versionName,
                versionCode = archive.versionCode,
                signerSha256 = archive.signerSha256,
                baseApkPath = stable.absolutePath,
                baseApkBytes = stable.length(),
                verifiedSha256 = result.sha256,
                apkSha256 = result.sha256,
                ready = true,
            ), attempt)
        } finally {
            result.file.delete()
        }
    }

    private fun isValidMarketConfig(config: DownloadConfiguration?): Boolean {
        if (config == null) return false
        return marketDownloadUri(config.url) != null &&
            config.packageName == "com.tencent.android.qqdownloader" &&
            config.sha256.matches(Regex("[0-9a-fA-F]{64}")) &&
            config.signingCertificateSha256.matches(Regex("[0-9a-fA-F]{64}"))
    }

    private fun isApkLike(file: File): Boolean {
        if (!file.isFile || file.length() < 1024L) return false
        return runCatching { file.inputStream().use { it.read() == 0x50 && it.read() == 0x4b } }.getOrDefault(false)
    }

    private fun fromHost(base: CatalogRecord, p: HostPackageInfo, name: String, source: BootstrapSource) = base.copy(displayName = name, source = source, packageName = p.packageName, versionName = p.versionName, versionCode = p.versionCode, signerSha256 = p.signerSha256, baseApkPath = p.sourceDir, splitApkPaths = p.splitSourceDirs, ready = true)
    private fun set(base: CatalogRecord, phase: BootstrapPhase, attempt: Int) {
        if (store.state(base.appId)?.phase == BootstrapPhase.READY && phase != BootstrapPhase.READY) return
        update(base, BootstrapState(base.appId, phase, attempt = attempt, source = base.source))
    }
    private fun ready(record: CatalogRecord, attempt: Int) {
        val state = BootstrapState(record.appId, BootstrapPhase.READY, attempt = attempt, source = record.source)
        update(record, state)
    }
    private fun failed(base: CatalogRecord, attempt: Int, code: String, msg: String) = blocked(base, attempt, BootstrapPhase.FAILED, code, msg)
    private fun blocked(base: CatalogRecord, attempt: Int, phase: BootstrapPhase, code: String, msg: String, retryable: Boolean = true) {
        val state = BootstrapState(base.appId, phase, error = BootstrapError(code, msg, retryable), attempt = attempt, source = base.source)
        update(base.copy(ready = false), state)
    }
    @Synchronized private fun update(record: CatalogRecord, state: BootstrapState) {
        if (store.isUserRemoved(record.appId)) return
        val item = if (state.phase == BootstrapPhase.READY) {
            PersistedItem.fromReady(record, state.attempt)
        } else {
            PersistedItem(state.phase, state.attempt, state.source, userRemoved = false, ready = false)
        }
        if (persistence.read(record.appId) != item) persistence.write(record.appId, item)
        store.upsert(record, state)
    }
}


internal fun marketApkPath(filesDir: File, versionCode: Long): File {
    require(versionCode > 0)
    return File(filesDir, "bootstrap/market/com.tencent.android.qqdownloader-$versionCode.apk")
}

internal class BootstrapHashMismatch(message: String) : IOException(message)

internal fun materializeVerifiedAsset(
    target: File,
    expectedSha256: String,
    copy: (File) -> String,
): File {
    target.parentFile?.mkdirs()
    val parent = requireNotNull(target.parentFile)
    val temporary = File.createTempFile("chrome-asset-", ".tmp", parent)
    try {
        val copiedHash = copy(temporary)
        if (!copiedHash.equals(expectedSha256, true)) {
            throw BootstrapHashMismatch("复制摘要应为 $expectedSha256，实际 $copiedHash（$temporary）")
        }
        val actualHash = Sha256.hex(temporary)
        if (!actualHash.equals(expectedSha256, true)) {
            throw BootstrapHashMismatch("临时文件 $temporary 摘要应为 $expectedSha256，实际 $actualHash")
        }
        atomicMove(temporary, target)
        val landedHash = Sha256.hex(target)
        if (!landedHash.equals(expectedSha256, true)) {
            target.delete()
            throw BootstrapHashMismatch("落盘文件 $target 摘要应为 $expectedSha256，实际 $landedHash")
        }
        return target
    } finally {
        temporary.delete()
    }
}

private fun atomicMove(source: File, target: File) {
    target.parentFile?.mkdirs()
    Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
}
