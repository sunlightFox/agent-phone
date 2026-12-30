package dev.agentphone.catalog

import dev.agentphone.contracts.*
import java.io.File
import java.util.concurrent.Executor

enum class InstallPhase(val desktop: BootstrapPhase) {
    RESOLVING(BootstrapPhase.PENDING),
    MARKET_OPENING(BootstrapPhase.ACQUIRING),
    MARKET_SEARCHING(BootstrapPhase.ACQUIRING),
    DOWNLOADING(BootstrapPhase.ACQUIRING),
    VERIFYING(BootstrapPhase.VERIFYING),
    IMPORTING(BootstrapPhase.PREPARING),
    PUBLISHING(BootstrapPhase.PREPARING),
    READY(BootstrapPhase.READY),
    FAILED(BootstrapPhase.FAILED),
    NEEDS_USER(BootstrapPhase.NEEDS_USER),
}

data class InstallStatus(
    val status: String, val appId: AppId?, val displayName: String?, val packageName: String?,
    val phase: InstallPhase, val versionName: String? = null, val versionCode: Long? = null,
    val code: String? = null, val message: String? = null, val retryable: Boolean = false,
    val desktopEntryVisible: Boolean = false,
)

data class InstallFailure(val code: String, override val message: String, val needsUser: Boolean = false,
    val retryable: Boolean = true) : Exception(message)

fun interface EngineInstaller {
    /** Returns the accepted instance metadata for restoration. Throws InstallFailure on rejection. */
    fun install(record: CatalogRecord): EngineBinding?
}

fun interface MarketDriver {
    fun openAndDownload(displayName: String, packageName: String, timeoutMillis: Long): InstallFailure?

    fun openAndDownload(displayName: String, packageName: String, timeoutMillis: Long,
        onSearching: () -> Unit): InstallFailure? {
        onSearching()
        return openAndDownload(displayName, packageName, timeoutMillis)
    }
}

object KnownApps {
    val packages = mapOf(
        "小红书" to "com.xingin.xhs",
        "微信" to "com.tencent.mm",
        "淘宝" to "com.taobao.taobao",
        "京东" to "com.jingdong.app.mall",
        "抖音" to "com.ss.android.ugc.aweme",
        "支付宝" to "com.eg.android.AlipayGphone",
        "美团" to "com.sankuai.meituan",
        "哔哩哔哩" to "tv.danmaku.bili",
        "微博" to "com.sina.weibo",
        "知乎" to "com.zhihu.android",
        "高德地图" to "com.autonavi.minimap",
    )
    val packagePattern = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+""")
}

class InstallCoordinator(
    private val host: HostPackageProbe,
    private val archives: ArchiveInspector,
    private val engine: EngineInstaller,
    private val market: MarketDriver,
    private val takeover: DownloadTakeover,
    private val store: CatalogStore,
    private val persistence: BootstrapPersistence,
    private val staging: File,
    private val executor: Executor,
) {
    private class Job(@Volatile var value: InstallStatus)
    private val operations = linkedMapOf<String, Job>()
    private val latest = mutableMapOf<String, Job>()

    private fun visible(id: AppId?) = store.snapshot().entries.any { it.appId == id }
    private fun Job.read() = value.let { it.copy(desktopEntryVisible = visible(it.appId)) }

    fun install(operationId: String, displayName: String? = null, packageName: String? = null,
        timeoutMillis: Long = 120_000): InstallStatus {
        require(operationId.isNotBlank() && timeoutMillis in 1L..600_000L)
        val name = displayName?.trim()?.takeIf { it.isNotEmpty() }
        val known = name?.let { KnownApps.packages[it] }
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: known
        val start = System.nanoTime()
        val job = synchronized(this) {
            operations[operationId]?.let { return it.read() }
            if (pkg == null || pkg.length > 240 || !KnownApps.packagePattern.matches(pkg) || known != null && known != pkg) {
                val code = if (pkg == null) "UNKNOWN_APP" else "PACKAGE_MISMATCH"
                val invalid = InstallStatus("needs_user", null, name, pkg, InstallPhase.NEEDS_USER,
                    code = code, message = "请提供与应用名一致的明确包名后重试", retryable = true)
                operations[operationId] = Job(invalid)
                return invalid
            }
            val running = latest[pkg]
            if (running?.value?.status == "in_progress") {
                operations[operationId] = running
                return running.read()
            }
            val label = name ?: KnownApps.packages.entries.firstOrNull { it.value == pkg }?.key ?: pkg
            Job(InstallStatus("in_progress", AppId("app.$pkg"), label, pkg, InstallPhase.RESOLVING)).also {
                latest[pkg] = it
                operations[operationId] = it
            }
        }
        try {
            executor.execute { Attempt(job, start, timeoutMillis).run() }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            job.value = job.value.copy(status = "failed", phase = InstallPhase.FAILED,
                code = "EXECUTOR_UNAVAILABLE", message = "装入队列不可用", retryable = true)
        }
        return job.read()
    }

    fun status(packageName: String? = null, appId: AppId? = null): InstallStatus {
        val pkg = packageName ?: appId?.value?.takeIf { it.startsWith("app.") }?.removePrefix("app.")
        require(!pkg.isNullOrBlank() && KnownApps.packagePattern.matches(pkg))
        val id = AppId("app.$pkg")
        require(appId == null || id == appId)
        synchronized(this) { latest[pkg] }?.let { return it.read() }
        val record = store.record(id)
        val error = store.state(id)?.error
        val present = visible(id)
        return InstallStatus(if (present) "already_installed" else "failed", id, record?.displayName, pkg,
            if (present) InstallPhase.READY else InstallPhase.FAILED, record?.versionName, record?.versionCode,
            if (present) null else error?.code ?: "NOT_INSTALLED", if (present) null else error?.message ?: "无装入记录",
            error?.retryable ?: !present, present)
    }

    private inner class Attempt(val job: Job, val start: Long, val timeout: Long) {
        val id = requireNotNull(job.value.appId)
        val pkg = requireNotNull(job.value.packageName)
        val name = requireNotNull(job.value.displayName)
        val prior = store.record(id)
        val attempt = (store.state(id)?.attempt ?: -1) + 1
        var record = prior?.copy(ready = false) ?: CatalogRecord(id, name, IconSource.Placeholder,
            store.nextSortOrder(), BootstrapSource.HOST_REFERENCE, packageName = pkg)
        var staged: File? = null
        var published = false

        private fun expired() = (System.nanoTime() - start) / 1_000_000 >= timeout

        private fun remaining(code: String = "INSTALL_TIMEOUT"): Long {
            val budget = timeout - (System.nanoTime() - start) / 1_000_000
            if (budget <= 0) throw InstallFailure(code, "装入超时，阶段 ${job.value.phase}")
            return budget
        }

        private fun report(phase: InstallPhase, failure: InstallFailure? = null, already: Boolean = false) {
            val state = BootstrapState(id, phase.desktop, attempt = attempt, source = record.source,
                displayName = record.displayName, error = failure?.let { BootstrapError(it.code, it.message, it.retryable) })
            val status = when (phase) {
                InstallPhase.READY -> if (already) "already_installed" else "installed"
                InstallPhase.NEEDS_USER -> "needs_user"
                InstallPhase.FAILED -> "failed"
                else -> "in_progress"
            }
            // During an idempotent recheck the published version remains visible until a change is confirmed.
            val rechecking = prior?.ready == true && (phase == InstallPhase.RESOLVING || phase == InstallPhase.VERIFYING)
            if (!rechecking) store.upsert(record.copy(ready = phase == InstallPhase.READY), state)
            job.value = InstallStatus(status, id, record.displayName, pkg, phase, record.versionName,
                record.versionCode, failure?.code, failure?.message, failure?.retryable ?: false)
        }

        fun run() {
            try {
                report(InstallPhase.RESOLVING)
                remaining()
                val local = host.find(pkg)
                if (local != null) {
                    record = record.copy(source = BootstrapSource.HOST_REFERENCE)
                    report(InstallPhase.VERIFYING)
                    verify(local)
                    val unchanged = prior?.ready == true && prior.source == BootstrapSource.HOST_REFERENCE &&
                        prior.versionCode == local.versionCode && prior.baseApkPath == local.sourceDir &&
                        prior.splitApkPaths == local.splitSourceDirs
                    record = record.copy(displayName = local.label.ifBlank { name }, iconSource = IconSource.PackageIcon(pkg),
                        baseApkPath = local.sourceDir, splitApkPaths = local.splitSourceDirs, apkSha256 = null,
                        signerSha256 = local.signerSha256, versionCode = local.versionCode, versionName = local.versionName)
                    remaining()
                    if (unchanged) return report(InstallPhase.READY, already = true)
                } else {
                    if (prior?.source == BootstrapSource.HOST_REFERENCE && prior.signerSha256 != null) {
                        throw InstallFailure("HOST_SOURCE_MISSING", "宿主来源包已卸载或不可见")
                    }
                    if (prior?.ready == true && prior.source == BootstrapSource.OFFICIAL_DOWNLOAD) {
                        val file = prior.baseApkPath?.let(::File)
                        if (file == null || !file.isFile) throw InstallFailure("DOWNLOAD_SOURCE_MISSING", "已装入文件缺失")
                        report(InstallPhase.VERIFYING)
                        val info = inspect(file)
                        verify(info)
                        if (info.versionCode != prior.versionCode || Sha256.hex(file) != prior.apkSha256) {
                            throw InstallFailure("HASH_MISMATCH", "下载来源发生变化")
                        }
                        remaining()
                        return report(InstallPhase.READY, already = true)
                    }
                    download()
                }
                remaining()
                report(InstallPhase.IMPORTING)
                record = record.copy(binding = engine.install(record))
                remaining()
                report(InstallPhase.PUBLISHING)
                val ready = record.copy(ready = true)
                remaining()
                persistence.write(id, PersistedItem.fromReady(ready, attempt))
                if (expired()) {
                    val rollback = prior?.takeIf { it.ready }?.let { PersistedItem.fromReady(it, attempt) }
                        ?: PersistedItem(BootstrapPhase.FAILED, attempt, record.source, false, false, appId = id)
                    persistence.write(id, rollback)
                    throw InstallFailure("INSTALL_TIMEOUT", "发布目录超时")
                }
                published = true
                report(InstallPhase.READY)
                if (prior?.source == BootstrapSource.OFFICIAL_DOWNLOAD && prior.baseApkPath != ready.baseApkPath) {
                    prior.baseApkPath?.let(::File)?.takeIf { it.parentFile == staging && it.name.startsWith("install-") }
                        ?.let { runCatching { it.delete() } }
                }
            } catch (e: Exception) {
                val reason = e as? InstallFailure ?: InstallFailure("INSTALL_FAILED", e.message ?: "装入失败")
                record = prior ?: record.copy(baseApkPath = null, apkSha256 = null, signerSha256 = null,
                    iconSource = IconSource.Placeholder)
                report(if (reason.needsUser) InstallPhase.NEEDS_USER else InstallPhase.FAILED, reason)
            } finally {
                if (!published) staged?.delete()
            }
        }

        private fun download() {
            if (!visible(BuiltInApps.QQ_DOWNLOADER.appId)) {
                throw InstallFailure("MARKET_NOT_READY", "请先完成应用宝装入", needsUser = true)
            }
            record = record.copy(source = BootstrapSource.OFFICIAL_DOWNLOAD)
            report(InstallPhase.MARKET_OPENING)
            var watch: DownloadWatch? = null
            market.openAndDownload(name, pkg, remaining()) {
                report(InstallPhase.MARKET_SEARCHING)
                watch = takeover.watch(pkg)
            }?.let { throw it }
            report(InstallPhase.DOWNLOADING)
            val source = requireNotNull(watch).await(remaining("DOWNLOAD_TIMEOUT"))
                ?: throw InstallFailure("DOWNLOAD_TIMEOUT", "未在可读目录找到下载完成的目标 APK")
            remaining("DOWNLOAD_TIMEOUT")
            report(InstallPhase.VERIFYING)
            val candidate = inspect(source)
            verify(candidate)
            staging.mkdirs()
            val file = File.createTempFile("install-", ".apk", staging)
            staged = file
            val hash = source.inputStream().use { input ->
                file.outputStream().use { output ->
                    check(file.setReadOnly()) { "暂存 APK 无法设为只读" }
                    val digest = Sha256.copyAndHash(input, output) { remaining() }
                    output.fd.sync()
                    digest
                }
            }
            // The download directory is mutable. Verify the private bytes again before engine import.
            val info = inspect(file)
            verify(info)
            if (info.signerSha256 != candidate.signerSha256 || info.versionCode != candidate.versionCode) {
                throw InstallFailure("SOURCE_CHANGED", "复制期间应用身份发生变化")
            }
            record = record.copy(displayName = info.label.ifBlank { name }, iconSource = IconSource.PackageIcon(pkg, file.path),
                baseApkPath = file.path, splitApkPaths = emptyList(), signerSha256 = info.signerSha256,
                versionCode = info.versionCode, versionName = info.versionName, apkSha256 = hash)
        }

        private fun inspect(file: File) = archives.inspect(file)
            ?: throw InstallFailure("INVALID_PACKAGE", "无法解析下载的 APK")

        private fun verify(info: HostPackageInfo) {
            if (info.packageName != pkg) throw InstallFailure("PACKAGE_MISMATCH", "应用包名不符")
            if (info.signerSha256.isNullOrBlank()) throw InstallFailure("SIGNATURE_MISSING", "缺少应用签名")
            if (prior?.signerSha256 != null && !info.signerSha256.equals(prior.signerSha256, ignoreCase = true)) {
                throw InstallFailure("SIGNATURE_MISMATCH", "应用更新签名不连续")
            }
            if (info.versionCode < (prior?.versionCode ?: 0)) throw InstallFailure("VERSION_DOWNGRADE", "拒绝降级")
            // Generic split/ABI/native-lib pre-launch gate (no package-name
            // branching). The probe just read these paths via PackageManager
            // or archive inspection, so existence is probe-trusted here; a
            // launch-side caller re-runs the same validator with real
            // filesystem checks before starting the guest process.
            val recordedGeneration = prior?.binding?.generation
            val splitSetChanged = prior != null &&
                (prior.splitApkPaths != info.splitSourceDirs || prior.versionCode != info.versionCode)
            val verdict = SplitAbiLaunchValidator.validate(SplitAbiLaunchFacts(
                baseApkPath = info.sourceDir,
                splitApkPaths = info.splitSourceDirs,
                splitNames = info.splitNames,
                nativeAbis = info.abis,
                deviceAbis = listOf("arm64-v8a", "x86_64", "armeabi-v7a", "x86")
                    .filter(host::supportsAbi),
                primaryCpuAbi = info.primaryCpuAbi,
                nativeLibraryDir = info.nativeLibraryDir,
                sharedLibraryPaths = info.sharedLibraryPaths,
                recordedGeneration = recordedGeneration,
                currentGeneration = recordedGeneration?.plus(if (splitSetChanged) 1 else 0),
                recordedSplitApkPaths = prior?.splitApkPaths,
                recordedVersionCode = prior?.versionCode,
                currentVersionCode = info.versionCode,
                pathExists = { true },
                dirExists = { true },
            ))
            if (verdict is SplitAbiVerdict.Rejected) {
                throw InstallFailure(verdict.failure.code, verdict.failure.message)
            }
        }
    }
}
