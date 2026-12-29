package dev.agentphone.engine

import java.io.File
import java.io.IOException
import java.nio.file.Path

object ZeroCopyVerifier {
    data class Evidence(val before: Set<Path>, val after: Set<Path>)
    data class Verification(val violations: List<String>) {
        val valid: Boolean get() = violations.isEmpty()
    }

    /**
     * The probe supplies inventories of copied APKs or extracted libraries from before/after install.
     * Production path registration omits inventories and does not scan the container filesystem.
     */
    fun verifyPaths(
        original: List<Path>,
        registered: List<Path>,
        privateDirectory: Path,
        evidence: Evidence? = null,
    ): Verification {
        val violations = mutableListOf<String>()
        val root = privateDirectory.toAbsolutePath().normalize()
        if (original.isEmpty() || original != registered || registered.toSet().size != registered.size) {
            violations += "Registered paths differ from the original base/splits or contain duplicates"
        }
        if (registered.any { !it.isAbsolute || it.normalize().startsWith(root) }) {
            violations += "A reference is relative or points inside the container"
        }
        if (evidence != null && (evidence.after - evidence.before).isNotEmpty()) {
            violations += "New APK or native-library copy present"
        }
        return Verification(violations.toList())
    }

    fun verifyFiles(
        original: List<File>,
        registered: List<File>,
        privateDirectory: File,
        evidence: Evidence? = null,
    ): Verification {
        val result = verifyPaths(
            original.map(File::toPath), registered.map(File::toPath), privateDirectory.toPath(), evidence,
        )
        if (!result.valid) return result
        return try {
            val root = privateDirectory.canonicalFile.toPath()
            for (file in registered) {
                if (!file.isFile || file.canonicalFile.toPath().startsWith(root)) {
                    return Verification(listOf("Invalid host reference: $file"))
                }
                // FileInputStream opens the original with read access only.
                file.inputStream().use { }
            }
            result
        } catch (failure: IOException) {
            Verification(listOf("Cannot open host APK: ${failure.message}"))
        } catch (failure: SecurityException) {
            Verification(listOf("Cannot read host APK: ${failure.message}"))
        }
    }
}
