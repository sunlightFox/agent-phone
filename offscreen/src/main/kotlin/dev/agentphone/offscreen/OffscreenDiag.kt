package dev.agentphone.offscreen

import android.util.Log
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Stage diagnostics appended to files/logs/engine.log (same file and
 *  format as bcore EngineDiag) so one log tells the whole launch story. */
object OffscreenDiag {
    @Volatile private var filesDir: File? = null

    fun init(dir: File) { filesDir = dir }

    @Synchronized
    fun log(stage: String, detail: String) {
        val line = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date()) +
            " [$stage] $detail"
        Log.i("AgentPhoneOffscreen", line)
        try {
            val root = filesDir ?: return
            val dir = File(root, "logs")
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "engine.log")
            if (file.length() > 262144) file.renameTo(File(dir, "engine.log.1"))
            FileWriter(file, true).use { it.write(line + "\n") }
        } catch (_: Throwable) {
        }
    }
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
