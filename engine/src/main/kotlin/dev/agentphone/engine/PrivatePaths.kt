package dev.agentphone.engine

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

internal object PrivatePaths {
    fun resolve(root: Path, relative: Path): Path {
        require(!relative.isAbsolute && relative.toString().isNotEmpty() &&
            relative.none { it.toString() == "." || it.toString() == ".." }
        ) { "Expected a relative descendant path" }
        val normalizedRoot = root.toAbsolutePath().normalize()
        val target = normalizedRoot.resolve(relative).normalize()
        require(target != normalizedRoot && target.startsWith(normalizedRoot)) { "Path escapes private root" }
        return target
    }

    fun ensureDirectory(root: Path, relative: Path): Path {
        val target = resolve(root, relative)
        var current = root.toAbsolutePath().normalize()
        for (segment in relative) {
            current = current.resolve(segment)
            if (Files.notExists(current, NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(current)
                } catch (_: FileAlreadyExistsException) {
                    // Different app instances can create their shared parent at the same time.
                }
            }
            if (!Files.isDirectory(current, NOFOLLOW_LINKS)) throw IOException("Invalid private directory: $current")
        }
        return target
    }

    fun regularFile(root: Path, relative: Path): Boolean {
        val file = resolve(root, relative)
        return checkAncestorDirectories(root, relative) && Files.isRegularFile(file, NOFOLLOW_LINKS)
    }

    /** Traverse only real directories beneath the private root. Symbolic links inside the tree are leaves. */
    fun deleteTree(root: Path, relative: Path) {
        val target = resolve(root, relative)
        if (!checkAncestorDirectories(root, relative) || Files.notExists(target, NOFOLLOW_LINKS)) return

        Files.walkFileTree(target, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun checkAncestorDirectories(root: Path, relative: Path): Boolean {
        var current = root.toAbsolutePath().normalize()
        val parent = relative.parent ?: return true
        for (segment in parent) {
            current = current.resolve(segment)
            if (Files.notExists(current, NOFOLLOW_LINKS)) return false
            if (!Files.isDirectory(current, NOFOLLOW_LINKS)) throw IOException("Invalid private ancestor: $current")
        }
        return true
    }
}
