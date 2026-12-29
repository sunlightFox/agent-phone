package dev.agentphone.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.catalog.Sha256
import dev.agentphone.contracts.LaunchPath
import dev.agentphone.contracts.LaunchResult
import java.io.File

internal enum class ManualFallbackDecision { OPEN_HOST, SIGNATURE_MISMATCH, INSTALL_ARCHIVE, UNAVAILABLE }

internal fun manualFallbackDecision(
    hostFound: Boolean,
    signerMatches: Boolean,
    archiveValid: Boolean,
): ManualFallbackDecision = when {
    hostFound && !signerMatches -> ManualFallbackDecision.SIGNATURE_MISMATCH
    hostFound -> ManualFallbackDecision.OPEN_HOST
    archiveValid -> ManualFallbackDecision.INSTALL_ARCHIVE
    else -> ManualFallbackDecision.UNAVAILABLE
}

internal fun interface ManualOpenFallback {
    /** Null means no host-side path is available. */
    fun launch(record: CatalogRecord): LaunchResult?
}

internal class AndroidManualOpenFallback(private val context: Context) : ManualOpenFallback {
    @Suppress("DEPRECATION")
    override fun launch(record: CatalogRecord): LaunchResult? {
        val packageName = record.packageName
        if (packageName.isNullOrBlank()) {
            return LaunchResult.Failed(record.appId, "SOURCE_UNAVAILABLE",
                "应用 ${record.displayName}（${record.appId}）没有包名，无法查询宿主或验证 APK。请修复目录来源后重试。")
        }

        val hostInfo = try {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (e: SecurityException) {
            return LaunchResult.Failed(record.appId, "HOST_LOOKUP_FAILED",
                "查询宿主包 $packageName 失败：${e.message ?: e.javaClass.name}。请确认系统允许读取包信息。")
        }
        if (hostInfo != null) {
            val actual = signerSha256(hostInfo)
            val expected = record.signerSha256
            if (!expected.isNullOrBlank() && !expected.equals(actual, ignoreCase = true)) {
                return LaunchResult.Failed(record.appId, "SIGNATURE_MISMATCH",
                    "拒绝打开宿主包 $packageName。目录记录签名 SHA-256=$expected，宿主实际 SHA-256=${actual ?: "无法读取"}。请检查包来源或重新装入可信 APK。")
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return LaunchResult.Failed(record.appId, "HOST_LAUNCH_INTENT_MISSING",
                    "宿主包 $packageName 已安装但没有可启动的主界面。请检查该应用是否禁用或安装不完整。")
            return try {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                LaunchResult.Accepted(record.appId, LaunchPath.HOST_APP)
            } catch (e: Exception) {
                LaunchResult.Failed(record.appId, "HOST_OPEN_FAILED",
                    "已核对宿主包 $packageName 的签名，但启动界面失败：${e.message ?: e.javaClass.name}。请检查应用是否可用。")
            }
        }

        val path = record.baseApkPath?.let(::File)
        val archive = path?.takeIf { allowedApkFile(context.filesDir, it) && it.isFile && it.canRead() }
            ?.let { inspectArchive(context.packageManager, it) }
        val actualSigner = archive?.let { signerSha256(it) }
        val actualHash = path?.takeIf { it.isFile }?.let { runCatching { Sha256.hex(it) }.getOrNull() }
        val archiveValid = path != null && archive?.packageName == packageName &&
            (record.signerSha256.isNullOrBlank() || record.signerSha256.equals(actualSigner, ignoreCase = true)) &&
            (record.apkSha256.isNullOrBlank() || record.apkSha256.equals(actualHash, ignoreCase = true)) &&
            (record.versionCode == null || record.versionCode == archive?.longVersionCode)
        when (manualFallbackDecision(false, true, archiveValid)) {
            ManualFallbackDecision.INSTALL_ARCHIVE -> {
                val apk = requireNotNull(path)
                return try {
                    val uri = FileProvider.getUriForFile(
                        context, "${context.packageName}.fileprovider", apk,
                    )
                    val install = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(install)
                    LaunchResult.Accepted(record.appId, LaunchPath.SYSTEM_INSTALLER)
                } catch (e: Exception) {
                    LaunchResult.Failed(record.appId, "INSTALLER_OPEN_FAILED",
                        "包 $packageName 的已校验 APK $apk 存在，但无法拉起系统安装器：${e.message ?: e.javaClass.name}。请检查系统安装来源设置后重试。")
                }
            }
            else -> {
                val expected = record.signerSha256 ?: "无"
                val actual = actualSigner ?: "APK 缺失或无法解析"
                return LaunchResult.Failed(record.appId, "SOURCE_UNAVAILABLE",
                    "宿主未安装包 $packageName，且私有目录 APK ${path?.absolutePath ?: "无"} 无法用于安装（包名期望=$packageName，实际=${archive?.packageName ?: "无法解析"}；签名期望=$expected，实际=$actual；SHA-256 期望=${record.apkSha256 ?: "无"}，实际=${actualHash ?: "无法读取"}；版本期望=${record.versionCode ?: "无"}，实际=${archive?.longVersionCode ?: "无"}）。请点重试重新下载 APK。")
            }
        }
    }

    private fun allowedApkFile(filesDir: File, file: File): Boolean = runCatching {
        val root = filesDir.canonicalFile
        val candidate = file.canonicalFile
        candidate.isFile && (candidate.toPath().startsWith(File(root, "preinstalled").canonicalFile.toPath()) ||
            candidate.toPath().startsWith(File(root, "bootstrap").canonicalFile.toPath()))
    }.getOrDefault(false)

    @Suppress("DEPRECATION")
    private fun inspectArchive(pm: PackageManager, file: File): PackageInfo? = try {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageArchiveInfo(file.path, flags)
    } catch (_: Exception) { null }

    @Suppress("DEPRECATION")
    private fun signerSha256(info: PackageInfo): String? {
        val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
            else info.signatures
        return signers?.singleOrNull()?.toByteArray()?.let(Sha256::hex)
    }
}
