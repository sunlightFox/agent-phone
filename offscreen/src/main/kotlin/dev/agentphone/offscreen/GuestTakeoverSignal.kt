package dev.agentphone.offscreen

import java.io.File

/** Small guest-to-host signal file for real touchscreen activity, scoped to one app and lease epoch. */
internal object GuestTakeoverSignal {
    private fun file(filesDir: File, appId: String): File {
        val safeId = appId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(filesDir, "offscreen_takeover_$safeId.txt")
    }

    fun record(filesDir: File, appId: String, epoch: Long, uptimeMs: Long) {
        val target = file(filesDir, appId)
        val temporary = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            temporary.writeText("$epoch $uptimeMs\n")
            if (!temporary.renameTo(target)) {
                target.writeText("$epoch $uptimeMs\n")
                temporary.delete()
            }
        }
    }

    fun read(filesDir: File, appId: String, epoch: Long): Long? = runCatching {
        val fields = file(filesDir, appId).readText().trim().split(Regex("\\s+"))
        if (fields.size != 2 || fields[0].toLong() != epoch) null else fields[1].toLong()
    }.getOrNull()
}
