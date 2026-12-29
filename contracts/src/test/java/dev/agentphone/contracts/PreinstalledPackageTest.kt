package dev.agentphone.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PreinstalledPackageTest {
    private val valid = PreinstalledPackageManifest(
        appId = AppId("browser.chrome"),
        packageName = "com.android.chrome",
        versionName = "verified-by-bootstrap",
        versionCode = 1,
        abi = "arm64-v8a",
        assetPath = "preinstalled/chrome/base.apk",
        sha256 = "a".repeat(64),
        signingCertificateSha256 = "b".repeat(64),
        sourceUrl = "https://trusted.example/chrome.apk",
        licenseNote = "Distribution review required",
    )

    @Test
    fun acceptsManifestWithCanonicalDigestsAndRequiredFields() {
        assertEquals("com.android.chrome", valid.packageName)
        assertEquals("arm64-v8a", valid.abi)
        assertEquals("a".repeat(64), valid.sha256)
    }

    @Test
    fun rejectsInvalidSha256AndSigningCertificateDigests() {
        val invalidDigests = listOf("", "A".repeat(64), "g".repeat(64), "a".repeat(63), "a".repeat(65))
        for (digest in invalidDigests) {
            assertThrows(IllegalArgumentException::class.java) { valid.copy(sha256 = digest) }
            assertThrows(IllegalArgumentException::class.java) {
                valid.copy(signingCertificateSha256 = digest)
            }
        }
    }

    @Test
    fun rejectsBlankRequiredFieldsAndNonPositiveVersionCode() {
        assertThrows(IllegalArgumentException::class.java) { valid.copy(packageName = " ") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(versionName = "") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(versionCode = 0) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(versionCode = -1) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(abi = " ") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(assetPath = "") }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(sourceUrl = "  ") }
    }
}
