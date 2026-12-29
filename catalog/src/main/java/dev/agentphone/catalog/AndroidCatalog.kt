package dev.agentphone.catalog

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import dev.agentphone.contracts.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile
import java.util.concurrent.Executors

/** Android adapters for the pure bootstrap ports. */
class AndroidHostPackageProbe(private val context: Context) : HostPackageProbe, ArchiveInspector {
    private val pm get() = context.packageManager
    override fun find(packageName: String): HostPackageInfo? = try { info(pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES), packageName) } catch (_: PackageManager.NameNotFoundException) { null }
    override fun supportsAbi(abi: String) = Build.SUPPORTED_ABIS.contains(abi)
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
    private fun info(p: PackageInfo, pkg: String): HostPackageInfo {
        @Suppress("DEPRECATION") val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        val signatures = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") p.signatures
        val signer = signatures?.firstOrNull()?.toByteArray()?.let(Sha256::hex)
        val app = p.applicationInfo
        val splits = app?.splitSourceDirs?.toList().orEmpty()
        val apkPaths = listOfNotNull(app?.sourceDir) + splits
        val splitNames = p.splitNames?.toList().orEmpty() + splits.map { File(it).name }
        val apkAbis = apkPaths.flatMapTo(mutableSetOf()) { apkAbisIn(it) }
        apkAbis += abisFromSplitNames(splitNames)
        val label = try { app?.loadLabel(pm)?.toString() ?: pkg } catch (_: Exception) { pkg }
        return HostPackageInfo(pkg, label, p.versionName, code, app?.sourceDir ?: "", splits, signer, apkAbis)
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

class AndroidDshRuntimeProbe(private val context: Context) : DshRuntimeProbe {
    override fun runtime(): DshRuntimeStatus = try {
        val names = context.assets.list("dsh")?.toSet().orEmpty()
        DshRuntimeStatus("manifest.json" in names && "runtime" in names, null)
    } catch (_: Exception) { DshRuntimeStatus(false) }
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
            file.outputStream().use { output -> Sha256.copyAndHash(input, output) }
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
    val url = map[prefix + "url"] ?: return null
    if (!url.startsWith("https://", true)) return null
    return DownloadConfiguration(
        url, map[prefix + "sha256"] ?: return null,
        map[prefix + "signingCertificateSha256"] ?: return null,
        map[prefix + "packageName"] ?: return null,
    )
}

class AndroidPackageDownloader(private val directory: File) : PackageDownloader {
    override fun download(url: String, onProgress: (Long, Long?) -> Unit): DownloadedPackage {
        require(url.startsWith("https://", true)) { "仅允许 HTTPS 下载" }
        directory.mkdirs()
        var current = URL(url)
        var redirects = 0
        while (true) {
            val c = current.openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15000
                c.readTimeout = 30000
                c.instanceFollowRedirects = false
                if (c.responseCode in 300..399) {
                    val location = c.getHeaderField("Location") ?: throw IOException("重定向缺少 Location")
                    if (++redirects > 5) throw IOException("重定向次数过多")
                    current = URL(current, location)
                    if (current.protocol != "https") throw IOException("拒绝非 HTTPS 重定向")
                    continue
                }
                if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
                val total = c.contentLengthLong.takeIf { it > 0 }
                val out = File.createTempFile("bootstrap-", ".apk", directory)
                try {
                    val hash = c.inputStream.use { input ->
                        out.outputStream().use { output ->
                            Sha256.copyAndHash(input, output) { done -> onProgress(done, total) }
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
    private fun stateFile(appId: AppId) = File(directory, appId.value.replace('.', '_') + ".state")

    override fun read(appId: AppId): PersistedItem? = try {
        BootstrapPersistenceCodec.decode(stateFile(appId).readText())
    } catch (_: IOException) { null }

    override fun write(appId: AppId, item: PersistedItem) {
        directory.mkdirs()
        val target = stateFile(appId)
        val temp = File.createTempFile(target.name, ".tmp", directory)
        try {
            temp.outputStream().use { stream ->
                stream.write(BootstrapPersistenceCodec.encode(item).toByteArray())
                stream.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("无法替换装入状态文件 ${target.name}")
        } finally {
            temp.delete()
        }
    }
}

data class CatalogBootstrap(val store: CatalogStore, val coordinator: BootstrapCoordinator) {
    companion object {
        fun create(context: Context): CatalogBootstrap {
            val store = CatalogStore()
            val host = AndroidHostPackageProbe(context)
            val coordinator = BootstrapCoordinator(
                store, host, AndroidDshRuntimeProbe(context), AndroidPreinstalledChromeProbe(context),
                AndroidDownloadConfigurationProbe(context), AndroidPackageDownloader(File(context.filesDir, "bootstrap")),
                FileBootstrapPersistence(File(context.filesDir, "catalog")), host, Executors.newSingleThreadExecutor(),
            )
            return CatalogBootstrap(store, coordinator)
        }
    }
}
