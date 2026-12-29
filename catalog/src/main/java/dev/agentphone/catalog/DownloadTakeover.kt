package dev.agentphone.catalog

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Snapshot before the market click, including files already present on external storage. */
fun interface DownloadTakeover {
    fun watch(packageName: String): DownloadWatch
}

fun interface DownloadWatch {
    fun await(timeoutMillis: Long): File?
}

class PollingDownloadTakeover(
    private val roots: () -> List<File>,
    private val inspector: ArchiveInspector,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) : DownloadTakeover {
    private fun candidates(): List<File> = roots().flatMap { root ->
        runCatching {
            if (!root.canRead() || root.canonicalFile != root.absoluteFile) return@runCatching emptyList<File>()
            root.listFiles().orEmpty().filter {
                it.extension.equals("apk", ignoreCase = true) && it.canRead() &&
                    Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
            }
        }.getOrDefault(emptyList())
    }.distinct()

    override fun watch(packageName: String): DownloadWatch {
        val previous = candidates().toSet()
        return DownloadWatch { timeout ->
            val start = System.nanoTime()
            fun remaining() = timeout - (System.nanoTime() - start) / 1_000_000
            var last = emptyMap<File, Long>()
            var found: File? = null
            while (remaining() > 0) {
                val sizes = candidates().filterNot { it in previous }.associateWith { it.length() }
                found = sizes.entries.firstOrNull { (file, size) ->
                    remaining() > 0 && size > 0 && last[file] == size && inspector.inspect(file)?.packageName == packageName
                }?.key
                if (found != null) break
                last = sizes
                pause(remaining().coerceIn(0, 500))
            }
            found.takeIf { remaining() > 0 }
        }
    }
}
