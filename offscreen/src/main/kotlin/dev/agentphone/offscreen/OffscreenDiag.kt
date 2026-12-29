package dev.agentphone.offscreen

import android.util.Log
import java.io.File
import java.io.FileWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Stage diagnostics use a separate file because bcore EngineDiag has its own
 *  synchronous writer and lock. This queue avoids racing its append/rotation. */
object OffscreenDiag {
    @Volatile private var filesDir: File? = null
    private val queue = DiagQueue()
    private val timestamp = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    @Volatile private var writerStarted = false

    @Synchronized fun init(dir: File) {
        filesDir = dir
        if (writerStarted) return
        writerStarted = true
        Thread({ writeLoop() }, "agentphone-offscreen-diag").apply { isDaemon = true }.start()
    }

    fun log(stage: String, detail: String) {
        val boundedDetail = detail.take(MAX_DETAIL_CHARS)
        Log.i("AgentPhoneOffscreen", "[$stage] $boundedDetail")
        val lifecycleStage = boundedDetail.contains("stage=session_failed") || boundedDetail.contains("stage=launch") ||
            boundedDetail.contains("stage=frame_check") || boundedDetail.contains("stage=session_ready")
        if (!queue.offer(DiagLine(stage.take(128), boundedDetail, lifecycleStage))) {
            // Queue overflow is visible immediately in logcat. The exact count
            // is also exposed for tests/diagnostics and written after the next drain.
            Log.w("AgentPhoneOffscreen", "diagnostic queue full dropped=${queue.droppedCount()} stage=$stage")
        }
    }

    fun droppedLineCount(): Long = queue.droppedCount()

    private fun writeLoop() {
        while (!Thread.currentThread().isInterrupted) {
            val batch = try { queue.takeBatch(64, 500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt(); return
            }
            if (batch.isEmpty()) continue
            val root = filesDir ?: continue
            runCatching {
                val dir = File(root, "logs")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "offscreen.log")
                if (file.length() > 262144) {
                    val previous = File(dir, "offscreen.log.1")
                    if (previous.exists()) previous.delete()
                    file.renameTo(previous)
                }
                val dropped = queue.takeDropped()
                FileWriter(file, true).use { writer ->
                    if (dropped > 0) writer.append(timestamp.format(Instant.now())).append(" [diag] dropped_lines=").append(dropped.toString()).append('\n')
                    for (line in batch) {
                        writer.append(timestamp.format(Instant.now())).append(" [").append(line.stage).append("] ")
                            .append(line.detail).append('\n')
                    }
                }
            }.onFailure { Log.w("AgentPhoneOffscreen", "diagnostic batch write failed", it) }
        }
    }

    private const val MAX_DETAIL_CHARS = 4096
}

/** Kotlin mirror of bcore OffscreenDisplay config format:
 *  one line per guest "pkg displayId epoch sessionId appId". */
object OffscreenConfig {
    const val FILE_NAME = "offscreen_display.txt"

    data class Entry(
        val pkg: String, val displayId: Int, val epoch: Long,
        val sessionId: String, val appId: String,
    )

    fun parse(text: String): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        for (raw in text.lineSequence()) {
            val p = raw.trim().split(Regex("\\s+"))
            if (p.size < 5) continue
            val id = p[1].toIntOrNull() ?: continue
            val epoch = p[2].toLongOrNull() ?: continue
            if (id <= 0 || epoch <= 0 || p[3].isEmpty() || p[4].isEmpty()) continue
            if (out.values.any { it.displayId == id } || out.containsKey(p[0])) continue
            out[p[0]] = Entry(p[0], id, epoch, p[3], p[4])
        }
        return out
    }

    fun read(filesDir: File): Map<String, Entry> = try {
        val f = File(filesDir, FILE_NAME)
        if (f.exists()) parse(f.readText()) else emptyMap()
    } catch (_: Throwable) {
        emptyMap()
    }

    fun entryForPkg(filesDir: File, pkg: String): Entry? = read(filesDir)[pkg]

    /** Host-side cleanup when a session ends (guest must not stay redirected). */
    @Synchronized
    fun clearByAppId(filesDir: File, appId: String): Boolean = try {
        val map = read(filesDir).filterValues { it.appId != appId }
        val f = File(filesDir, FILE_NAME)
        if (map.isEmpty()) {
            !f.exists() || f.delete()
        } else {
            val text = map.values.joinToString("\n", postfix = "\n") {
                "${it.pkg} ${it.displayId} ${it.epoch} ${it.sessionId} ${it.appId}"
            }
            val tmp = File(filesDir, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
            true
        }
    } catch (_: Throwable) {
        false
    }
}
