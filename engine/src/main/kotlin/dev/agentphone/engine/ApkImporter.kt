package dev.agentphone.engine

import android.content.pm.PackageManager
import dev.agentphone.contracts.AppId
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
import java.io.FileOutputStream
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipFile

class ApkImporter(
    private val packageManager: PackageManager,
    filesDir: File,
    private val deviceAbis: List<String>,
) {
    private val root = filesDir.canonicalFile.toPath()

    /**
     * Stage and publish one package set. Use a single writer per appId, and keep the previous
     * generation authoritative until the engine registers the returned descriptor.
     */
    fun importFiles(
        request: InstallRequest.ImportedFiles,
        generation: Long,
        dataSpaceId: String,
        previous: InstalledPackage? = null,
        requiredSplitNames: Set<String> = emptySet(),
    ): InstallResult {
        if (request.filePaths.isEmpty()) {
            return InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "No APKs supplied")
        }

        var staging: Path? = null
        var publishedByAttempt = false
        val plan = try {
            StagingPlan(request.appId, generation)
        } catch (failure: IllegalArgumentException) {
            return InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, failure.message.orEmpty())
        }
        val result = try {
            val parent = PrivatePaths.ensureDirectory(root, plan.appDirectory)
            val target = PrivatePaths.resolve(root, plan.published)
            val directory = Files.createTempDirectory(parent, StagingPlan.PREFIX)
            staging = root.relativize(directory)
            val apks = request.filePaths.mapIndexed { index, source ->
                stage(File(source), directory.resolve("apk-$index.apk").toFile())
            }
            val installed = validateAndDescribe(request, generation, dataSpaceId, previous, requiredSplitNames, target, apks)
            if (installed is InstallResult.Installed) {
                if (!Files.notExists(target, NOFOLLOW_LINKS)) throw IOException("Generation directory already exists")
                Files.move(directory, target, ATOMIC_MOVE)
                publishedByAttempt = true
                if (installed.installedPackage.artifacts.any { File(it.path).canWrite() }) {
                    throw IOException("Published APK is writable")
                }
            }
            installed
        } catch (failure: InvalidArchive) {
            InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, failure.message.orEmpty())
        } catch (failure: MissingSource) {
            InstallResult.Rejected(InstallErrorCode.SOURCE_UNAVAILABLE, failure.message.orEmpty())
        } catch (failure: ZipException) {
            InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, failure.message ?: "Invalid APK archive")
        } catch (failure: BufferUnderflowException) {
            InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "Truncated APK manifest")
        } catch (failure: IllegalArgumentException) {
            InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, failure.message ?: "Invalid APK metadata")
        } catch (failure: IOException) {
            InstallResult.Rejected(InstallErrorCode.IO_FAILURE, failure.message ?: "APK publication failed")
        } catch (failure: SecurityException) {
            InstallResult.Rejected(InstallErrorCode.IO_FAILURE, failure.message ?: "APK file access denied")
        }
        if (result is InstallResult.Rejected && staging != null) {
            try {
                PrivatePaths.deleteTree(root, plan.rollbackPath(staging, publishedByAttempt))
            } catch (failure: IOException) {
                return cleanupFailure(result, failure)
            } catch (failure: SecurityException) {
                return cleanupFailure(result, failure)
            }
        }
        return result
    }

    internal fun discard(installed: InstalledPackage) {
        check(installed.source == PackageSource.IMPORTED_FILES)
        PrivatePaths.deleteTree(root, StagingPlan(installed.appId, installed.generation).published)
    }

    internal fun discardAppPackages(appId: AppId) {
        PrivatePaths.deleteTree(root, StagingPlan.appDirectory(appId))
    }

    internal fun checkPublished(installed: InstalledPackage): Boolean {
        val generation = StagingPlan(installed.appId, installed.generation).published
        val directory = PrivatePaths.resolve(root, generation)
        return installed.artifacts.all { artifact ->
            val file = File(artifact.path).toPath()
            file.parent == directory && PrivatePaths.regularFile(root, generation.resolve(file.fileName)) &&
                Files.isReadable(file) && !Files.isWritable(file) && Files.size(file) == artifact.sizeBytes
        }
    }

    private fun validateAndDescribe(
        request: InstallRequest.ImportedFiles,
        generation: Long,
        dataSpaceId: String,
        previous: InstalledPackage?,
        requiredSplitNames: Set<String>,
        target: Path,
        apks: List<StagedApk>,
    ): InstallResult {
        val dependencies = apks.flatMap { it.manifest.requiredSplits }.toSet()
        val validation = PackageSetValidator.validate(apks.map { it.metadata }, deviceAbis, requiredSplitNames + dependencies)
        if (validation is PackageValidation.Rejected) {
            return InstallResult.Rejected(validation.code, validation.message)
        }
        val base = apks.single { it.manifest.splitName == null }
        val splits = apks.filter { it.manifest.splitName != null }
        if (splits.isEmpty() && base.manifest.requiresSplits) {
            return InstallResult.Rejected(InstallErrorCode.MISSING_REQUIRED_SPLIT, "Base declares that splits are required")
        }
        PackageSetValidator.validateUpgrade(previous, base.identity)?.let { return it }
        val abi = (validation as PackageValidation.Valid).abi
        return InstallResult.Installed(
            InstalledPackage(
                request.appId, base.identity, base.artifact(target, abi), splits.map { it.artifact(target, abi) },
                PackageSource.IMPORTED_FILES, generation, System.currentTimeMillis(), dataSpaceId,
            )
        )
    }

    @Suppress("DEPRECATION") // Public int-flags overload for API 28.
    private fun stage(source: File, target: File): StagedApk {
        if (source.path.isBlank() || !source.isFile || !source.canRead()) {
            throw MissingSource("APK file is missing or unreadable: $source")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = DigestInputStream(source.inputStream(), digest).use { input ->
            FileOutputStream(target).use { output ->
                // API 34+ dynamic loading expects read-only files. Write through the already open FD.
                if (!target.setReadOnly() || target.canWrite()) throw IOException("Cannot make staged APK read-only")
                val copied = input.copyTo(output)
                output.fd.sync()
                copied
            }
        }
        val (manifest, abis) = ZipFile(target).use { ArchiveManifest.read(it) to it.nativeAbis() }
        val info = packageManager.getPackageArchiveInfo(target.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw InvalidArchive("PackageManager supplied no signed metadata for ${manifest.splitName ?: "base APK"}")
        val identity = info.readIdentity()
        if (identity.packageName != manifest.packageName) {
            throw InvalidArchive("Archive and PackageManager package names differ")
        }
        return StagedApk(target.name, bytes, PackageDigests.hex(digest.digest()), identity, manifest, abis)
    }

    private fun cleanupFailure(original: InstallResult.Rejected, cleanup: Exception) =
        InstallResult.Rejected(InstallErrorCode.IO_FAILURE, "${original.message}. Rollback failed: ${cleanup.message}")

    private data class StagedApk(
        val fileName: String,
        val bytes: Long,
        val hash: String,
        val identity: PackageIdentity,
        val manifest: ArchiveManifest,
        val abis: Set<String>,
    ) {
        val metadata: ApkMetadata
            get() = ApkMetadata(
                identity.packageName, identity.versionCode, identity.signingCertSha256, manifest.splitName, abis,
            )

        fun artifact(target: Path, abi: String?): ApkArtifact = ApkArtifact(
            if (manifest.splitName == null) ApkRole.BASE else ApkRole.SPLIT,
            manifest.splitName, target.resolve(fileName).toString(), bytes, hash, abi.takeIf { abis.isNotEmpty() },
        )
    }

    private class InvalidArchive(message: String) : Exception(message)
    private class MissingSource(message: String) : Exception(message)
}
