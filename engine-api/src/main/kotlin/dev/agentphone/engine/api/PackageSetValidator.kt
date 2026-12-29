package dev.agentphone.engine.api

data class ApkMetadata(
    val packageName: String,
    val versionCode: Long,
    val signingCertSha256: Set<String>,
    val splitName: String?,
    val abis: Set<String> = emptySet(),
)

sealed interface PackageValidation {
    /** Null indicates that the package set has no native libraries. */
    data class Valid(val abi: String?) : PackageValidation
    data class Rejected(val code: InstallErrorCode, val message: String) : PackageValidation
}

object PackageSetValidator {
    fun validate(
        files: List<ApkMetadata>,
        deviceAbis: List<String>,
        requiredSplitNames: Set<String> = emptySet(),
    ): PackageValidation {
        val base = files.filter { it.splitName == null }.singleOrNull()
            ?: return reject(InstallErrorCode.INVALID_PACKAGE, "Expected exactly one base APK")
        if (base.packageName.isBlank() || base.versionCode < 0 || files.any {
                it.packageName != base.packageName || it.versionCode != base.versionCode ||
                    it.splitName?.isBlank() == true
            }
        ) {
            return reject(InstallErrorCode.INVALID_PACKAGE, "Package name, version or split name is invalid")
        }
        if (files.any { it.signingCertSha256.isEmpty() || !it.signingCertSha256.all(SHA256::matches) }) {
            return reject(InstallErrorCode.INVALID_PACKAGE, "APK has missing or invalid signing certificates")
        }
        if (files.any { it.signingCertSha256 != base.signingCertSha256 }) {
            return reject(InstallErrorCode.MIXED_SIGNING, "APKs do not have the same signing certificate set")
        }
        val splitNames = files.mapNotNull { it.splitName }
        if (splitNames.size != splitNames.toSet().size) {
            return reject(InstallErrorCode.DUPLICATE_SPLIT, "Duplicate split name")
        }
        val missing = requiredSplitNames - splitNames.toSet()
        if (missing.isNotEmpty()) {
            return reject(InstallErrorCode.MISSING_REQUIRED_SPLIT, "Missing splits: ${missing.sorted().joinToString()}")
        }

        val nativeFiles = files.filter { it.abis.isNotEmpty() }
        if (nativeFiles.isEmpty()) return PackageValidation.Valid(null)
        if (nativeFiles.all { apk -> apk.abis.all(ABI_32_BIT::contains) }) {
            return reject(InstallErrorCode.ONLY_32BIT, "Package only provides 32-bit native libraries")
        }
        val abi = deviceAbis.firstOrNull { abi ->
            abi in SUPPORTED_NATIVE_ABIS && nativeFiles.all { abi in it.abis }
        } ?: return reject(InstallErrorCode.WRONG_ABI, "No supported 64-bit ABI is shared by all native APKs")
        return PackageValidation.Valid(abi)
    }

    /** The existing instance remains authoritative until a candidate passes every check. */
    fun validateUpgrade(previous: InstalledPackage?, candidate: PackageIdentity): InstallResult.Rejected? {
        if (previous == null) return null
        val current = previous.identity
        return when {
            current.packageName != candidate.packageName ->
                InstallResult.Rejected(InstallErrorCode.INVALID_PACKAGE, "appId is bound to a different package")
            current.signingCertSha256 != candidate.signingCertSha256 ->
                InstallResult.Rejected(InstallErrorCode.SIGNING_MISMATCH, "Signing certificate set changed")
            candidate.versionCode < current.versionCode ->
                InstallResult.Rejected(InstallErrorCode.VERSION_DOWNGRADE, "Version code decreased")
            else -> null
        }
    }

    private fun reject(code: InstallErrorCode, message: String) = PackageValidation.Rejected(code, message)
    private val ABI_32_BIT = setOf("armeabi-v7a", "x86")
    private val SUPPORTED_NATIVE_ABIS = setOf("arm64-v8a", "x86_64")
}
