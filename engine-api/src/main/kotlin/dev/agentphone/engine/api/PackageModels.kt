package dev.agentphone.engine.api

import dev.agentphone.contracts.AppId
import java.util.Collections

class PackageIdentity(
    val packageName: String,
    val versionCode: Long,
    val versionName: String?,
    signingCertSha256: Set<String>,
) {
    val signingCertSha256: Set<String> = Collections.unmodifiableSet(signingCertSha256.toSet())

    init {
        require(packageName.isNotBlank()) { "Package name must not be blank" }
        require(versionCode >= 0) { "Version code must be non-negative" }
        require(this.signingCertSha256.isNotEmpty() && this.signingCertSha256.all(SHA256::matches)) {
            "Expected at least one lowercase SHA-256 certificate digest"
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PackageIdentity && packageName == other.packageName && versionCode == other.versionCode &&
            versionName == other.versionName && signingCertSha256 == other.signingCertSha256

    override fun hashCode(): Int = listOf(packageName, versionCode, versionName, signingCertSha256).hashCode()
}

enum class ApkRole { BASE, SPLIT }

data class ApkArtifact(
    val role: ApkRole,
    val splitName: String?,
    val path: String,
    val sizeBytes: Long,
    val sha256: String? = null,
    val abi: String? = null,
) {
    init {
        require(path.isNotBlank()) { "APK path must not be blank" }
        require(sizeBytes >= 0) { "APK size must be non-negative" }
        require(sha256 == null || SHA256.matches(sha256)) { "Invalid APK SHA-256 digest" }
        require(abi == null || abi.isNotBlank()) { "ABI must not be blank" }
        when (role) {
            ApkRole.BASE -> require(splitName == null) { "Base APK must not have a split name" }
            ApkRole.SPLIT -> require(!splitName.isNullOrBlank()) { "Split APK must have a name" }
        }
    }
}

enum class PackageSource { HOST_REFERENCE, IMPORTED_FILES }

class InstalledPackage(
    val appId: AppId,
    val identity: PackageIdentity,
    val base: ApkArtifact,
    splits: List<ApkArtifact>,
    val source: PackageSource,
    val generation: Long,
    val installedAtEpochMs: Long,
    val dataSpaceId: String,
) {
    val splits: List<ApkArtifact> = Collections.unmodifiableList(splits.toList())
    val artifacts: List<ApkArtifact> = Collections.unmodifiableList(listOf(base) + this.splits)

    init {
        require(base.role == ApkRole.BASE && this.splits.all { it.role == ApkRole.SPLIT }) {
            "Expected exactly one base APK"
        }
        require(this.splits.map { it.splitName }.toSet().size == this.splits.size) { "Duplicate split name" }
        require(generation > 0) { "Generation must be positive" }
        require(installedAtEpochMs >= 0) { "Install time must be non-negative" }
        DataSpaceLayout.instanceRelativePath(appId, dataSpaceId)
    }
}

sealed interface InstallRequest {
    val appId: AppId

    data class HostReference(val packageName: String, override val appId: AppId) : InstallRequest {
        init {
            require(packageName.isNotBlank()) { "Package name must not be blank" }
        }
    }

    data class ImportedFiles(override val appId: AppId, val filePaths: List<String>) : InstallRequest {
        init {
            require(filePaths.isNotEmpty() && filePaths.all(String::isNotBlank)) {
                "At least one non-empty APK path is required"
            }
        }
    }
}

sealed interface InstallResult {
    data class Installed(val installedPackage: InstalledPackage) : InstallResult
    data class Rejected(val code: InstallErrorCode, val message: String) : InstallResult
    data class NeedsUser(val code: InstallErrorCode, val message: String) : InstallResult
}

enum class InstallErrorCode {
    HOST_PACKAGE_NOT_FOUND,
    SIGNING_MISMATCH,
    MISSING_REQUIRED_SPLIT,
    DUPLICATE_SPLIT,
    WRONG_ABI,
    ONLY_32BIT,
    MIXED_SIGNING,
    VERSION_DOWNGRADE,
    SOURCE_UNAVAILABLE,
    ENGINE_UNAVAILABLE,
    IO_FAILURE,
    INVALID_PACKAGE,
    STALE_GENERATION,
    NOT_REGISTERED,
    REVOKE_IN_PROGRESS,
    UNSUPPORTED_MODE,
    GUEST_CRASHED,
}

internal val SHA256 = Regex("[0-9a-f]{64}")
