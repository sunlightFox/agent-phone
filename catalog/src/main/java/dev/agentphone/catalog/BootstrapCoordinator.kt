package dev.agentphone.catalog

import dev.agentphone.contracts.*
import java.io.File
import java.util.concurrent.Executor

data class HostPackageInfo(val packageName: String, val label: String, val versionName: String?, val versionCode: Long, val sourceDir: String, val splitSourceDirs: List<String>, val signerSha256: String?, val abis: Set<String>)
interface HostPackageProbe { fun find(packageName: String): HostPackageInfo?; fun supportsAbi(abi: String): Boolean }
interface DshRuntimeProbe { fun runtime(): DshRuntimeStatus }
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
interface BootstrapPersistence { fun read(appId: AppId): PersistedItem?; fun write(appId: AppId, item: PersistedItem) }
interface ArchiveInspector { fun inspect(file: File): HostPackageInfo? }

/** First-run orchestrator. All probes and IO run on the injected executor, never the UI thread. */
class BootstrapCoordinator(
    private val store: CatalogStore, private val host: HostPackageProbe, private val dsh: DshRuntimeProbe,
    private val chrome: PreinstalledChromeProbe, private val downloads: DownloadConfigurationProbe,
    private val downloader: PackageDownloader, private val persistence: BootstrapPersistence,
    private val archiveInspector: ArchiveInspector, private val executor: Executor,
) {
    @Volatile private var started = false
    @Synchronized fun start() {
        if (started) return
        started = true
        BuiltInApps.all.forEach { app -> executor.execute { process(app.appId, false) } }
    }
    fun retry(appId: AppId) { require(BuiltInApps.all.any { it.appId == appId }); executor.execute { process(appId, true) } }
    fun markUserRemoved(appId: AppId) {
        val current = persistence.read(appId)
        store.markUserRemoved(appId, current?.attempt ?: 0)
        val base = BuiltInApps.all.firstOrNull { it.appId == appId } ?: return
        persistence.write(appId, PersistedItem(BootstrapPhase.USER_REMOVED, current?.attempt ?: 0, current?.source ?: base.source, true, false))
    }

    private fun process(id: AppId, explicitRetry: Boolean) {
        val base = BuiltInApps.all.first { it.appId == id }
        val saved = persistence.read(id)
        if (saved?.userRemoved == true || store.isUserRemoved(id)) { store.markUserRemoved(id, saved?.attempt ?: 0); return }
        val old = store.state(id)
        val attempt = (saved?.attempt ?: old?.attempt ?: 0) + if (explicitRetry) 1 else 0
        try {
            if (!explicitRetry && saved?.ready == true && saved.phase == BootstrapPhase.READY) {
                restoreReady(base, saved)
                return
            }
            set(base.copy(ready = false), BootstrapPhase.PENDING, attempt)
            when (id) {
                BuiltInApps.DSH.appId -> processDsh(base, attempt)
                BuiltInApps.CHROME.appId -> processChrome(base, attempt)
                BuiltInApps.QQ_DOWNLOADER.appId -> processMarket(base, attempt)
            }
        } catch (e: Exception) {
            failed(base, attempt, "BOOTSTRAP_ERROR", e.message ?: "装入过程失败")
        }
    }
    private fun restoreReady(base: CatalogRecord, saved: PersistedItem) {
        val record = saved.restore(base)
        val attempt = saved.attempt
        when (saved.source) {
            BootstrapSource.OFFICIAL_DOWNLOAD -> {
                if (record.baseApkPath?.let { File(it).isFile } != true ||
                    record.splitApkPaths.any { !File(it).isFile }) {
                    failed(record, attempt, "DOWNLOAD_SOURCE_MISSING", "已下载的应用宝 APK 缺失，请重试下载")
                    return
                }
            }
            BootstrapSource.LOCAL_RUNTIME -> return processDsh(record, attempt)
            BootstrapSource.PREINSTALLED_PACKAGE -> return processChrome(base, attempt)
            BootstrapSource.HOST_REFERENCE -> {
                val current = host.find(base.packageName.orEmpty())
                    ?: return failed(record, attempt, "HOST_SOURCE_MISSING", "宿主来源包已卸载或不可见，保留记录并等待来源恢复")
                if (base.appId == BuiltInApps.CHROME.appId) {
                    val expected = chrome.chrome()?.signingCertificateSha256
                        ?: return failed(record, attempt, "MANIFEST_MISSING", "宿主 Chrome 无预装清单可比对签名")
                    if (current.signerSha256 != expected) {
                        return failed(record, attempt, "SIGNATURE_MISMATCH", "宿主 Chrome 签名与清单不符")
                    }
                    if ("arm64-v8a" !in current.abis || !host.supportsAbi("arm64-v8a")) {
                        return failed(record, attempt, "ABI_MISMATCH", "宿主 Chrome 未提供设备支持的 arm64-v8a")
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
                }
                return ready(fromHost(base, current, current.label.ifBlank { base.displayName }, saved.source), attempt)
            }
        }
        store.upsert(record, BootstrapState(base.appId, BootstrapPhase.READY, attempt = attempt, source = saved.source))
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
    private fun processChrome(base: CatalogRecord, attempt: Int) {
        val manifest = chrome.chrome()
        if (manifest != null && chrome.assetExists(manifest.assetPath)) {
            set(base.copy(source = BootstrapSource.PREINSTALLED_PACKAGE), BootstrapPhase.VERIFYING, attempt)
            if (manifest.appId != BuiltInApps.CHROME.appId) {
                return failed(base, attempt, "MANIFEST_MISMATCH", "Chrome 预装清单 appId 应为 ${BuiltInApps.CHROME.appId.value}，实际为 ${manifest.appId.value}")
            }
            if (manifest.packageName != "com.android.chrome") { failed(base, attempt, "PACKAGE_MISMATCH", "Chrome 清单包名不是 com.android.chrome"); return }
            if (manifest.abi != "arm64-v8a" || !host.supportsAbi("arm64-v8a")) { failed(base, attempt, "ABI_MISMATCH", "Chrome 预装 ABI 与设备支持不符"); return }
            if (manifest.licenseNote.isBlank()) { failed(base, attempt, "LICENSE_MISSING", "Chrome 预装清单缺少许可风险说明"); return }
            val apk = File.createTempFile("catalog-chrome-", ".apk")
            val archive = try {
                if (chrome.copyAssetTo(manifest.assetPath, apk) != manifest.sha256) {
                    return failed(base, attempt, "HASH_MISMATCH", "Chrome 预装 APK SHA-256 与清单不符")
                }
                archiveInspector.inspect(apk)
            } finally {
                apk.delete()
            }
            if (archive?.packageName != "com.android.chrome") { failed(base, attempt, "PACKAGE_MISMATCH", "预装 APK 无法解析为 com.android.chrome"); return }
            if (archive.signerSha256 != manifest.signingCertificateSha256) { failed(base, attempt, "SIGNATURE_MISMATCH", "Chrome APK 签名与清单不符"); return }
            if (archive.versionName != manifest.versionName || archive.versionCode != manifest.versionCode) {
                return failed(base, attempt, "VERSION_MISMATCH",
                    "Chrome 预装 APK 版本与清单不符（清单 ${manifest.versionName} / ${manifest.versionCode}，APK ${archive.versionName ?: "未知"} / ${archive.versionCode}）")
            }
            if ("arm64-v8a" !in archive.abis) {
                val message = if (archive.abis.isEmpty()) "Chrome 预装 APK 未探到 arm64-v8a 原生库"
                    else "Chrome 预装 APK 不含 arm64-v8a 原生库（检测到 ${archive.abis.joinToString()}）"
                return failed(base, attempt, "ABI_MISMATCH", message)
            }
            ready(base.copy(displayName = archive.label.ifBlank { base.displayName }, source = BootstrapSource.PREINSTALLED_PACKAGE, packageName = archive.packageName, versionName = archive.versionName, versionCode = archive.versionCode, signerSha256 = archive.signerSha256, baseApkPath = "assets://${manifest.assetPath}", licenseNote = manifest.licenseNote, ready = true), attempt); return
        }
        val hostPkg = host.find("com.android.chrome")
        if (hostPkg == null) { failed(base, attempt, if (manifest == null) "MANIFEST_MISSING" else "PREINSTALLED_ASSET_MISSING", if (manifest == null) "Chrome 预装清单缺失，且宿主未安装 Chrome" else "Chrome 预装 APK 资产缺失，且宿主未安装 Chrome"); return }
        if (manifest == null) { failed(base, attempt, "MANIFEST_MISSING", "宿主 Chrome 无预装清单可比对签名，无法核验 Google 签名"); return }
        if (hostPkg.signerSha256 != manifest.signingCertificateSha256) { failed(base, attempt, "SIGNATURE_MISMATCH", "宿主 Chrome 签名与预装清单不符"); return }
        if ("arm64-v8a" !in hostPkg.abis || !host.supportsAbi("arm64-v8a")) { failed(base, attempt, "ABI_MISMATCH", "宿主 Chrome 未提供设备支持的 arm64-v8a"); return }
        ready(fromHost(base, hostPkg, "Chrome", BootstrapSource.HOST_REFERENCE), attempt)
    }
    private fun processMarket(base: CatalogRecord, attempt: Int) {
        val config = downloads.config(base.appId)
        if (config != null && !isValidMarketConfig(config)) {
            failed(base, attempt, "DOWNLOAD_CONFIG_INVALID", "应用宝官方下载配置的 HTTPS 官方 CDN URL、包名、SHA-256 或签名字段无效")
            return
        }
        val pkg = host.find("com.tencent.android.qqdownloader")
        if (pkg != null && (config == null || pkg.signerSha256?.equals(config.signingCertificateSha256, ignoreCase = true) == true)) {
            // 没有配置时保留旧的宿主引用行为。有效配置存在时必须先匹配腾讯签名。
            ready(fromHost(base, pkg, pkg.label.ifBlank { base.displayName }, BootstrapSource.HOST_REFERENCE), attempt)
            return
        }
        if (config == null) { blocked(base, attempt, BootstrapPhase.NEEDS_USER, "NO_DOWNLOAD_CONFIG", "宿主未安装应用宝且未配置官方下载源"); return }
        val download = base.copy(source = BootstrapSource.OFFICIAL_DOWNLOAD)
        set(download, BootstrapPhase.ACQUIRING, attempt)
        val result = try {
            downloader.download(config.url) { done, total ->
                val size = total?.takeIf { it > 0 }
                val fraction = size?.let { (done.toFloat() / it).coerceIn(0f, 1f) }
                // ACQUIRING is already persisted. Byte counts only belong to the live snapshot.
                store.upsert(download, BootstrapState(
                    base.appId, BootstrapPhase.ACQUIRING, fraction, done, size,
                    attempt = attempt, source = download.source,
                ))
            }
        } catch (e: Exception) {
            return blocked(download, attempt, BootstrapPhase.WAITING_NETWORK, "DOWNLOAD_FAILED",
                "官方下载连接失败或网络不可用：${e.message ?: "未知网络错误"}")
        }
        var keepFile = false
        try {
            set(download, BootstrapPhase.VERIFYING, attempt)
            if (!isApkLike(result.file)) {
                return failed(download, attempt, "DOWNLOAD_NOT_APK", "官方下载源返回的不是安装包，可能是网络校验页，请重试")
            }
            if (!result.sha256.equals(config.sha256, ignoreCase = true)) {
                return failed(download, attempt, "HASH_MISMATCH", "应用宝下载文件 SHA-256 与配置不符")
            }
            val archive = archiveInspector.inspect(result.file)
            if (archive == null || archive.packageName != config.packageName) {
                return failed(download, attempt, "PACKAGE_MISMATCH", "官方下载包名与配置不符")
            }
            if (!archive.signerSha256.equals(config.signingCertificateSha256, ignoreCase = true)) {
                return failed(download, attempt, "SIGNATURE_MISMATCH", "应用宝下载包签名与配置不符")
            }
            set(download, BootstrapPhase.PREPARING, attempt)
            ready(download.copy(
                displayName = archive.label.ifBlank { base.displayName },
                packageName = archive.packageName,
                versionName = archive.versionName,
                versionCode = archive.versionCode,
                signerSha256 = archive.signerSha256,
                baseApkPath = result.file.absolutePath,
                ready = true,
            ), attempt)
            keepFile = true
        } finally {
            if (!keepFile) result.file.delete()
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
    private fun set(base: CatalogRecord, phase: BootstrapPhase, attempt: Int) = update(base, BootstrapState(base.appId, phase, attempt = attempt, source = base.source))
    private fun ready(record: CatalogRecord, attempt: Int) {
        val state = BootstrapState(record.appId, BootstrapPhase.READY, attempt = attempt, source = record.source)
        update(record, state)
    }
    private fun failed(base: CatalogRecord, attempt: Int, code: String, msg: String) = blocked(base, attempt, BootstrapPhase.FAILED, code, msg)
    private fun blocked(base: CatalogRecord, attempt: Int, phase: BootstrapPhase, code: String, msg: String, retryable: Boolean = true) {
        val state = BootstrapState(base.appId, phase, error = BootstrapError(code, msg, retryable), attempt = attempt, source = base.source)
        update(base.copy(ready = false), state)
    }
    private fun update(record: CatalogRecord, state: BootstrapState) {
        val item = if (state.phase == BootstrapPhase.READY) {
            PersistedItem.fromReady(record, state.attempt)
        } else {
            PersistedItem(state.phase, state.attempt, state.source, userRemoved = false, ready = false)
        }
        persistence.write(record.appId, item)
        store.upsert(record, state)
    }
}
