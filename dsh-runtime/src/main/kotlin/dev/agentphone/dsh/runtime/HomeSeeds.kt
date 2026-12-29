package dev.agentphone.dsh.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

/** One prepare attempt, including the interval before the generation pointer is published. */
internal class HomeSeeds(root: File) {
    private val home = File(root, "home")
    private val state = File(root, ".seed-state")
    private data class Change(val target: File, val previous: File?, val keepBackup: Boolean)
    private val changes = mutableListOf<Change>()

    fun seedHome(generation: File, manifest: RuntimeManifest) {
        Files.createDirectories(home.toPath())
        require(!Files.isSymbolicLink(home.toPath())) { "home 不能是符号链接" }
        val stateHash = existingHash(state)
        // Only paths in the verified manifest can select a destination. Missing records mean unknown origin.
        val previous = if (stateHash == null) emptyMap() else state.readLines().filter(String::isNotBlank).associate { line ->
            val path = line.substringBefore('\t')
            val hash = line.substringAfter('\t', "")
            require(validAssetPath(path) && path.isNotBlank() && hash.matches(Regex("[0-9a-f]{64}"))) {
                "种子状态文件损坏"
            }
            path to hash
        }
        val applied = sortedMapOf<String, String>()
        for (seed in manifest.files.filter { it.path.startsWith("seed/") }) {
            val relative = seed.path.removePrefix("seed/")
            val target = File(home, relative)
            var parent = target.parentFile
            while (parent != home) {
                require(!Files.isSymbolicLink(parent.toPath())) { "种子目标不能是符号链接" }
                parent = parent.parentFile
            }
            val hash = seed.sha256.lowercase()
            applied[relative] = hash
            val old = existingHash(target)
            if (old == hash) continue
            Files.createDirectories(target.parentFile.toPath())
            replace(target, old, keepBackup = old != null && old != previous[relative]) { temp ->
                // Never share the writable home inode with a verified generation.
                Files.copy(File(generation, seed.path).toPath(), temp.toPath(), REPLACE_EXISTING)
                require(sha256(temp) == hash) { "种子复制校验失败 $relative" }
            }
        }
        val text = applied.entries.joinToString("") { (path, hash) -> "$path\t$hash\n" }
        if (stateHash == null || state.readText() != text) {
            replace(state, stateHash, keepBackup = false) { it.writeText(text) }
        }
    }

    private fun existingHash(file: File): String? {
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) { "种子目标已存在且不是普通文件 $file" }
        return sha256(file)
    }

    private fun replace(target: File, old: String?, keepBackup: Boolean, write: (File) -> Unit) {
        val temp = File.createTempFile(".seed-", ".tmp", target.parentFile)
        var previous: File? = null
        try {
            write(temp)
            if (old != null) {
                // Unique suffixes protect existing backups even if the user restores the same edit twice.
                val prefix = if (keepBackup) "${target.name}.bak-${old.take(12)}-" else ".seed-rollback-"
                previous = File.createTempFile(prefix, "", target.parentFile)
                Files.copy(target.toPath(), previous.toPath(), REPLACE_EXISTING)
                require(sha256(previous) == old) { "种子在更新期间发生变化 $target" }
            }
            moveReplacing(temp, target)
            changes += Change(target, previous, keepBackup)
        } catch (e: Exception) {
            previous?.delete()
            throw e
        } finally {
            temp.delete()
        }
    }

    fun finish(committed: Boolean) {
        for ((target, previous, keepBackup) in changes.asReversed()) {
            if (committed) {
                if (!keepBackup) previous?.delete()
            } else {
                // Continue undoing other changes on I/O failure. Leave any unrestored copy recoverable.
                runCatching {
                    if (previous == null) Files.deleteIfExists(target.toPath())
                    else moveReplacing(previous, target)
                }
            }
        }
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), REPLACE_EXISTING)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
