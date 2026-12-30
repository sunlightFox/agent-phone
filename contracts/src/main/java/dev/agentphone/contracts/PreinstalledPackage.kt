package dev.agentphone.contracts

/**
 * 已随应用包提供、供 bootstrap 首启校验和装入的 APK 清单。
 * Chrome 实例的 [packageName] 必须为 `com.android.chrome`，签名必须是 Google 签名，
 * [abi] 必须与目标设备 ABI 匹配（arm64 真机 / x86_64 模拟器）。实际值由 bootstrap lane 下载并校验后填入，
 * 此契约不预先硬编码未经核实的哈希或版本。
 */
data class PreinstalledPackageManifest(
    val appId: AppId,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val abi: String,
    /** APK 在应用包内的相对资源路径。 */
    val assetPath: String,
    val sha256: String,
    val signingCertificateSha256: String,
    val sourceUrl: String,
    /** 用于记录并审查随应用分发此软件包的许可风险。 */
    val licenseNote: String,
) {
    init {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(versionName.isNotBlank()) { "versionName must not be blank" }
        require(versionCode > 0) { "versionCode must be positive" }
        require(abi.isNotBlank()) { "abi must not be blank" }
        require(assetPath.isNotBlank()) { "assetPath must not be blank" }
        require(sourceUrl.isNotBlank()) { "sourceUrl must not be blank" }
        require(SHA256_PATTERN.matches(sha256)) { "sha256 must be 64 lowercase hexadecimal characters" }
        require(SHA256_PATTERN.matches(signingCertificateSha256)) {
            "signingCertificateSha256 must be 64 lowercase hexadecimal characters"
        }
    }

    private companion object {
        val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
