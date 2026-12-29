package dev.agentphone.engine.api

import org.junit.Assert.assertEquals
import org.junit.Test

class PackageSetValidatorTest {
    private val arm = listOf("arm64-v8a")
    private val base = ApkMetadata("dev.agentphone.probe", 2, setOf("0".repeat(64)), null)
    private val config = base.copy(splitName = "config.arm64_v8a")

    @Test
    fun rejectsMissingOrMultipleBases() {
        reject(InstallErrorCode.INVALID_PACKAGE, emptyList())
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(config))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base, base))
    }

    @Test
    fun rejectsMissingRequiredSplitAndAcceptsItWhenPresent() {
        val required = setOf("config.arm64_v8a")
        assertEquals(
            InstallErrorCode.MISSING_REQUIRED_SPLIT,
            (PackageSetValidator.validate(listOf(base), arm, required) as PackageValidation.Rejected).code,
        )
        assertEquals(PackageValidation.Valid(null), PackageSetValidator.validate(listOf(config, base), arm, required))
    }

    @Test
    fun rejectsDuplicateAndBlankSplitNames() {
        reject(InstallErrorCode.DUPLICATE_SPLIT, listOf(base, config, config))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base, config.copy(splitName = " ")))
    }

    @Test
    fun rejectsMixedSigningAndMissingSigners() {
        reject(InstallErrorCode.MIXED_SIGNING, listOf(base, config.copy(signingCertSha256 = setOf("1".repeat(64)))))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base.copy(signingCertSha256 = emptySet())))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base.copy(signingCertSha256 = setOf("bad hash"))))
    }

    @Test
    fun rejectsDifferentPackagesOrVersions() {
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base, config.copy(packageName = "other.package")))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base, config.copy(versionCode = 3)))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base.copy(packageName = "")))
        reject(InstallErrorCode.INVALID_PACKAGE, listOf(base.copy(versionCode = -1)))
    }

    @Test
    fun rejectsWrongAbiAndCrossAbiSets() {
        val x86 = base.copy(abis = setOf("x86_64"))
        reject(InstallErrorCode.WRONG_ABI, listOf(x86))
        val mixed = listOf(x86, config.copy(abis = setOf("arm64-v8a")))
        assertEquals(
            InstallErrorCode.WRONG_ABI,
            (PackageSetValidator.validate(mixed, listOf("x86_64", "arm64-v8a")) as PackageValidation.Rejected).code,
        )
    }

    @Test
    fun rejectsOnly32BitEvenWhenDeviceListsIt() {
        val legacy = listOf(base, config.copy(abis = setOf("armeabi-v7a", "x86")))
        val validation = PackageSetValidator.validate(legacy, arm + "armeabi-v7a")
        assertEquals(InstallErrorCode.ONLY_32BIT, (validation as PackageValidation.Rejected).code)
    }

    @Test
    fun acceptsNativeAndBytecodeOnlyPackages() {
        val universal = config.copy(abis = setOf("arm64-v8a", "x86_64", "armeabi-v7a"))
        assertEquals(PackageValidation.Valid("arm64-v8a"), PackageSetValidator.validate(listOf(base, universal), arm))
        assertEquals(PackageValidation.Valid("x86_64"), PackageSetValidator.validate(listOf(base, universal), listOf("x86_64")))
        assertEquals(PackageValidation.Valid(null), PackageSetValidator.validate(listOf(base, config), emptyList()))
    }

    private fun reject(code: InstallErrorCode, apks: List<ApkMetadata>) {
        assertEquals(code, (PackageSetValidator.validate(apks, arm) as PackageValidation.Rejected).code)
    }
}
