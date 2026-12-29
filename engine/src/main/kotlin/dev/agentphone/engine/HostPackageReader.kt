package dev.agentphone.engine

import android.content.pm.PackageManager
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.ApkMetadata
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSetValidator
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.api.PackageValidation
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class HostPackageReader(
    private val packageManager: PackageManager,
    private val privateDirectory: File,
    private val deviceAbis: List<String>,
) {
    fun read(
        request: InstallRequest.HostReference,
        generation: Long,
        dataSpaceId: String,
        requiredSplitNames: Set<String> = emptySet(),
    ): InstallResult = withHostPackage(request.packageName) { host ->
        val files = host.files
        val manifests = files.map { file -> ZipFile(file).use { ArchiveManifest.read(it) } }
        if (manifests.first().splitName != null || manifests.drop(1).map { it.splitName } != host.splitNames) {
            return@withHostPackage InstallResult.Rejected(
                InstallErrorCode.INVALID_PACKAGE, "Host split metadata does not match APK manifests",
            )
        }
        val metadata = files.mapIndexed { index, file ->
            val manifest = manifests[index]
            if (manifest.packageName != host.identity.packageName) {
                return@withHostPackage InstallResult.Rejected(
                    InstallErrorCode.INVALID_PACKAGE, "Host APK manifest package name differs from PackageManager",
                )
            }
            ApkMetadata(
                host.identity.packageName, host.identity.versionCode, host.identity.signingCertSha256,
                manifest.splitName, ZipFile(file).use { it.nativeAbis() },
            )
        }
        val required = requiredSplitNames + manifests.flatMap { it.requiredSplits }.toSet()
        when (val validation = PackageSetValidator.validate(metadata, deviceAbis, required)) {
            is PackageValidation.Rejected -> InstallResult.Rejected(validation.code, validation.message)
            is PackageValidation.Valid -> {
                val artifacts = files.zip(metadata).map { (file, apk) ->
                    ApkArtifact(
                        if (apk.splitName == null) ApkRole.BASE else ApkRole.SPLIT,
                        apk.splitName, file.path, file.length(), abi = validation.abi.takeIf { apk.abis.isNotEmpty() },
                    )
                }
                InstallResult.Installed(
                    InstalledPackage(
                        request.appId, host.identity, artifacts.first(), artifacts.drop(1),
                        PackageSource.HOST_REFERENCE, generation, System.currentTimeMillis(), dataSpaceId,
                    )
                )
            }
        }
    }

    /** At launch, recheck just this package and its reference paths without reopening ZIP metadata. */
    internal fun checkCurrent(installed: InstalledPackage): InstallResult.Rejected? =
        withHostPackage(installed.identity.packageName) { host ->
            val expected = installed.identity
            when {
                host.identity.packageName != expected.packageName ||
                    host.identity.signingCertSha256 != expected.signingCertSha256 ->
                    InstallResult.Rejected(InstallErrorCode.SIGNING_MISMATCH, "Host signing identity changed")
                host.identity.versionCode != expected.versionCode ||
                    host.files.first().path != installed.base.path ||
                    host.splitNames.zip(host.files.drop(1).map { it.path }).toMap() !=
                    installed.splits.associate { requireNotNull(it.splitName) to it.path } ->
                    InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "Host paths or version changed")
                else -> InstallResult.Installed(installed)
            }
        } as? InstallResult.Rejected

    @Suppress("DEPRECATION") // The int-flags overload and signingInfo are available on API 28.
    private fun withHostPackage(packageName: String, read: (HostPackage) -> InstallResult): InstallResult {
        if (packageName.isBlank()) return InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "Empty package name")
        return try {
            val info = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val application = info.applicationInfo
                ?: return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "Missing host application info")
            val names = info.splitNames.orEmpty().toList()
            val splitPaths = application.splitSourceDirs.orEmpty()
            if (names.size != splitPaths.size || names.any { it.isBlank() } || names.toSet().size != names.size) {
                return InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "Incomplete host split metadata")
            }
            val basePath = application.sourceDir
                ?: return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, "Missing host base path")
            val files = (listOf(basePath) + splitPaths).map(::File)
            val verified = ZeroCopyVerifier.verifyFiles(files, files, privateDirectory)
            if (!verified.valid) {
                return InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, verified.violations.joinToString())
            }
            read(HostPackage(info.readIdentity(), files, names))
        } catch (_: PackageManager.NameNotFoundException) {
            InstallResult.Rejected(InstallErrorCode.HOST_PACKAGE_NOT_FOUND, "Host package is absent or not visible")
        } catch (failure: SecurityException) {
            InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, failure.message ?: "Host package is inaccessible")
        } catch (failure: IOException) {
            InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, failure.message ?: "Cannot read host APK")
        } catch (failure: IllegalArgumentException) {
            InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, failure.message ?: "Invalid host metadata")
        }
    }

    private data class HostPackage(val identity: PackageIdentity, val files: List<File>, val splitNames: List<String>)
}
