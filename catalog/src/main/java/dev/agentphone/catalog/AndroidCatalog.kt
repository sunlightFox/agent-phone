package dev.agentphone.catalog

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import dev.agentphone.contracts.*
import dev.agentphone.dsh.runtime.PreparationResult
import dev.agentphone.dsh.runtime.RuntimePreparer
import java.io.FileNotFoundException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.util.zip.ZipFile
import java.util.concurrent.Executors

/** Android adapters for the pure bootstrap ports. */
class AndroidHostPackageProbe(private val context: Context) : HostPackageProbe, ArchiveInspector {
    private val pm get() = context.packageManager
    override fun find(packageName: String): HostPackageInfo? = try { info(pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES), packageName) } catch (_: PackageManager.NameNotFoundException) { null }
    override fun unchanged(record: CatalogRecord): Boolean {
        val name = record.packageName ?: return false
        return try {
            val current = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
            val metadata = info(current, name, metadataOnly = true)
            // Same generic ABI gate as the interface default, using the
            // cheap metadata facts (split-name ABIs + primaryCpuAbi) so
            // the startup thread still never opens the host APKs. A
            // persisted READY for an unsupported-ABI guest (arm64-only
            // on x86_64) must not restore and fail later as WRONG_ABI.
            record.matchesHost(metadata) &&
                abiLaunchable(metadata.abis, metadata.apkAbis, metadata.primaryCpuAbi, ::supportsAbi)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
    // Mirror the launch gate (SingleAdapterEngine.processAbis): the
    // guest runs in this 64-bit host process, so only the process ABI
    // counts. Build.SUPPORTED_ABIS also lists translation ABIs (e.g.
    // arm64-v8a on an x86_64 emulator), which let an arm64-only guest
    // publish READY and then die at launch as WRONG_ABI (final28/29).
    override fun supportsAbi(abi: String): Boolean {
        if (!android.os.Process.is64Bit()) return false
        val processAbi = when (System.getProperty("os.arch")) {
            "aarch64", "arm64" -> "arm64-v8a"
            "x86_64", "amd64" -> "x86_64"
            else -> return false
        }
        return abi == processAbi && Build.SUPPORTED_64_BIT_ABIS.contains(abi)
    }
    override fun abis(file: File): Set<String> = apkAbisIn(file.absolutePath)
    override fun inspect(file: File): HostPackageInfo? = try {
        val p = archivePackageInfo(file.absolutePath)
        p?.applicationInfo?.let { it.sourceDir = file.absolutePath; it.publicSourceDir = file.absolutePath }
        p?.let { info(it, it.packageName) }
    } catch (_: Exception) { null }
    @Suppress("DEPRECATION")
    private fun archivePackageInfo(path: String): PackageInfo? {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        return if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageArchiveInfo(path, flags)
    }
    private fun info(p: PackageInfo, pkg: String, metadataOnly: Boolean = false): HostPackageInfo {
        @Suppress("DEPRECATION") val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        val signatures = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") p.signatures
        val signer = signatures?.firstOrNull()?.toByteArray()?.let(Sha256::hex)
        val app = p.applicationInfo
        val splits = app?.splitSourceDirs?.toList().orEmpty()
        if (metadataOnly) return HostPackageInfo(pkg, pkg, p.versionName, code,
            app?.sourceDir.orEmpty(), splits, signer,
            // Cheap ABI facts only: split names declare their ABI
            // without opening any APK; base-APK lib ABIs stay unknown.
            abisFromSplitNames(p.splitNames?.toList().orEmpty() + splits.map { File(it).name }),
            primaryCpuAbi = primaryCpuAbiOf(app), nativeLibraryDir = app?.nativeLibraryDir)
        val apkPaths = listOfNotNull(app?.sourceDir) + splits
        val splitNames = p.splitNames?.toList().orEmpty() + splits.map { File(it).name }
        // Per-APK ABI sets for the launch-gate mirror: a supported
        // 64-bit ABI must be shared by every native-bearing APK, not
        // merely present somewhere in the union.
        val perApkAbis = apkPaths.map { apkAbisIn(it) }
        val apkAbis = perApkAbis.flatMapTo(mutableSetOf()) { it }
        apkAbis += abisFromSplitNames(splitNames)
        val label = try { app?.loadLabel(pm)?.toString() ?: pkg } catch (_: Exception) { pkg }
        // Generic split/ABI facts for the pre-launch gate: aligned split
        // names, primary ABI, native lib dir and uses-library APKs. No
        // package-name branching; unknown values stay null/empty.
        val alignedSplitNames = p.splitNames?.toList().orEmpty()
            .takeIf { it.size == splits.size } ?: emptyList()
        @Suppress("DEPRECATION")
        val sharedLibraryPaths = app?.sharedLibraryFiles?.toList().orEmpty()
        return HostPackageInfo(pkg, label, p.versionName, code, app?.sourceDir ?: "", splits, signer, apkAbis,
            apkAbis = perApkAbis,
            splitNames = alignedSplitNames,
            primaryCpuAbi = primaryCpuAbiOf(app),
            nativeLibraryDir = app?.nativeLibraryDir,
            sharedLibraryPaths = sharedLibraryPaths)
    }
    // primaryCpuAbi is a hidden ApplicationInfo field; read it
    // reflectively and report null (unknown) when unavailable.
    private fun primaryCpuAbiOf(app: android.content.pm.ApplicationInfo?): String? =
        app?.let {
            runCatching {
                it.javaClass.getField("primaryCpuAbi").get(it) as? String
            }.getOrNull()
        }
    private fun apkAbisIn(path: String): Set<String> = try {
        ZipFile(path).use { zip -> zip.entries().asSequence().mapNotNull { entry ->
            val parts = entry.name.split('/')
            if (parts.size >= 3 && parts[0] == "lib" && parts[2].endsWith(".so")) parts[1] else null
        }.toSet() }
    } catch (_: Exception) { emptySet() }
}

private val splitAbi = Regex("""(?:^|[._-])(arm64_v8a|armeabi_v7a|x86_64|x86)(?=$|[._-])""")

internal fun abisFromSplitNames(names: List<String>): Set<String> = names.mapNotNull { name ->
    when (val abi = splitAbi.find(name)?.groupValues?.get(1)) {
        "arm64_v8a" -> "arm64-v8a"
        "armeabi_v7a" -> "armeabi-v7a"
        else -> abi
    }
}.toSet()

class AndroidDshRuntimeProbe(context: Context) : DshRuntimeProbe {
    private val appContext = context.applicationContext
    private val preparer = RuntimePreparer(
        openAsset = { path ->
            try {
                appContext.assets.open(path)
            } catch (_: FileNotFoundException) {
                null
            }
        },
        root = File(appContext.filesDir, "dsh"),
        supportedAbis = Build.SUPPORTED_ABIS.toList(),
        nativeLibraryDir = appContext.applicationInfo.nativeLibraryDir?.let { File(it) },
    )

    fun prepare(): PreparationResult = preparer.prepare()

    override fun isCurrent() = preparer.isCurrent()

    override fun runtime(): DshRuntimeStatus = when (val result = prepare()) {
        is PreparationResult.Ready -> DshRuntimeStatus(true, result.version)
        is PreparationResult.Failed -> DshRuntimeStatus(false, code = result.code,
            message = result.message, retryable = result.retryable)
    }
}

class AndroidPreinstalledChromeProbe(private val context: Context) : PreinstalledChromeProbe {
    override fun chrome(): PreinstalledPackageManifest? {
        return try {
            val map = FlatJson.parse(context.assets.open("preinstalled/chrome/manifest.json").bufferedReader().use { it.readText() }) ?: return null
            PreinstalledPackageManifest(AppId(map["appId"] ?: return null), map["packageName"] ?: return null, map["versionName"] ?: return null, (map["versionCode"] ?: return null).toLong(), map["abi"] ?: return null, map["assetPath"] ?: return null, map["sha256"] ?: return null, map["signingCertificateSha256"] ?: return null, map["sourceUrl"] ?: return null, map["licenseNote"] ?: return null)
        } catch (_: Exception) { null }
    }
    override fun assetExists(path: String): Boolean = try { context.assets.open(path).use { true } } catch (_: Exception) { false }
    override fun copyAssetTo(path: String, file: File): String =
        context.assets.open(path).use { input ->
            java.io.FileOutputStream(file).use { output ->
                val digest = Sha256.copyAndHash(input, output)
                output.fd.sync()
                digest
            }
        }
}

class AndroidDownloadConfigurationProbe(private val context: Context) : DownloadConfigurationProbe {
    override fun config(appId: AppId): DownloadConfiguration? {
        return try {
            val map = FlatJson.parse(context.assets.open("bootstrap/downloads.json").bufferedReader().use { it.readText() }) ?: return null
            downloadConfiguration(map, appId)
        } catch (_: Exception) { null }
    }
}

internal fun downloadConfiguration(map: Map<String, String>, appId: AppId): DownloadConfiguration? {
    val prefix = "${appId.value}."
    // Let the coordinator distinguish a malformed entry from a missing download source.
    if (map.keys.none { it.startsWith(prefix) }) return null
    return DownloadConfiguration(
        map[prefix + "url"].orEmpty(), map[prefix + "sha256"].orEmpty(),
        map[prefix + "signingCertificateSha256"].orEmpty(),
        map[prefix + "packageName"].orEmpty(),
    )
}

private val marketCdnHost = Regex("""imtt[0-9]*\.dd\.qq\.com""", RegexOption.IGNORE_CASE)

internal fun marketDownloadUri(url: String): URI? {
    val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
    return uri.takeIf {
        it.scheme.equals("https", ignoreCase = true) && it.rawUserInfo == null &&
            marketCdnHost.matches(it.host.orEmpty())
    }
}

internal fun marketRedirect(current: URI, location: String, redirects: Int): URI {
    if (redirects > 5) throw IOException("重定向次数过多")
    val next = marketDownloadUri(current.resolve(location).toString())
    if (next == null || !next.host.equals(current.host, ignoreCase = true)) {
        throw IOException("拒绝非 HTTPS 或跨主机的应用宝重定向")
    }
    return next
}

class AndroidPackageDownloader(private val directory: File) : PackageDownloader {
    override fun download(url: String, onProgress: (Long, Long?) -> Unit): DownloadedPackage {
        var current = requireNotNull(marketDownloadUri(url)) { "仅允许腾讯官方 CDN 的 HTTPS 地址" }
        directory.mkdirs()
        var redirects = 0
        while (true) {
            val c = current.toURL().openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}) AppleWebKit/537.36 (KHTML, like Gecko) Mobile Safari/537.36")
                c.setRequestProperty("Referer", "https://sj.qq.com/appdetail/com.tencent.android.qqdownloader")
                if (c.responseCode in 300..399) {
                    val location = c.getHeaderField("Location") ?: throw IOException("重定向缺少 Location")
                    current = marketRedirect(current, location, ++redirects)
                    continue
                }
                if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
                val total = c.contentLengthLong.takeIf { it > 0 }
                val out = File(directory, "com.tencent.android.qqdownloader.pending.apk")
                try {
                    val hash = c.inputStream.use { input ->
                        java.io.FileOutputStream(out).use { output ->
                            val digest = Sha256.copyAndHash(input, output) { done -> onProgress(done, total) }
                            output.fd.sync()
                            digest
                        }
                    }
                    return DownloadedPackage(out, hash)
                } catch (e: Exception) {
                    out.delete()
                    throw e
                }
            } finally {
                c.disconnect()
            }
        }
    }
}

class FileBootstrapPersistence(private val directory: File) : BootstrapPersistence {
    private fun stateFile(appId: AppId): File {
        // Keep legacy built-in filenames. Dynamic IDs must distinguish '_' from '.'.
        val key = if (appId.value.startsWith("app.")) appId.value else appId.value.replace('.', '_')
        return File(directory, "$key.state")
    }

    override fun list(): List<PersistedItem> = directory.listFiles().orEmpty()
        .filter { it.isFile && it.extension == "state" }
        .mapNotNull { file ->
            try { BootstrapPersistenceCodec.decode(file.readText()) } catch (_: IOException) { null }
        }.sortedBy { it.sortOrder ?: Int.MAX_VALUE }

    override fun read(appId: AppId): PersistedItem? = try {
        BootstrapPersistenceCodec.decode(stateFile(appId).readText())
    } catch (_: IOException) { null }

    override fun write(appId: AppId, item: PersistedItem) {
        val normalized = item.copy(appId = appId)
        if (read(appId) == normalized) return
        directory.mkdirs()
        val target = stateFile(appId)
        val temp = File.createTempFile(target.name, ".tmp", directory)
        try {
            temp.outputStream().use { stream ->
                stream.write(BootstrapPersistenceCodec.encode(normalized).toByteArray())
                stream.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("无法替换装入状态文件 ${target.name}")
        } finally {
            temp.delete()
        }
    }
}

data class CatalogBootstrap(
    val store: CatalogStore,
    val coordinator: BootstrapCoordinator,
    val dshRuntime: AndroidDshRuntimeProbe,
    val host: AndroidHostPackageProbe,
    val persistence: BootstrapPersistence,
    val installExecutor: java.util.concurrent.Executor,
) {
    companion object {
        fun create(context: Context): CatalogBootstrap {
            val store = CatalogStore()
            val host = AndroidHostPackageProbe(context)
            val dshRuntime = AndroidDshRuntimeProbe(context)
            val persistence = FileBootstrapPersistence(File(context.filesDir, "catalog"))
            val installExecutor = Executors.newSingleThreadExecutor()
            val coordinator = BootstrapCoordinator(
                store, host, dshRuntime, AndroidPreinstalledChromeProbe(context),
                AndroidDownloadConfigurationProbe(context), AndroidPackageDownloader(File(context.filesDir, "bootstrap")),
                persistence, host, installExecutor, context.filesDir,
            )
            coordinator.start()
            return CatalogBootstrap(store, coordinator, dshRuntime, host, persistence, installExecutor)
        }
    }
}
