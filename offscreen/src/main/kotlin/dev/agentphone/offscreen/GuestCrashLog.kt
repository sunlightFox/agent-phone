package dev.agentphone.offscreen

/**
 * Pure parsing of engine.log crash lines for fast open failure.
 *
 * bcore writes, into files/logs/engine.log:
 *   [process] stage=guest_crash pkg=<pkg> process=<process> pid=.. cause=..
 *   [process] stage=process_died pkg=<pkg> process=<process> pid=..
 * (guest_crash from the guest-process uncaught handler; process_died
 * from the server-side binder death recipient, which also fires for
 * native crashes such as libchrome JniAndroid aborts where no Java
 * handler runs.)
 *
 * Only the guest *main* process (process == pkg) fails an open fast:
 * a Chromium sandboxed/privileged renderer death alone may recover
 * and must not kill a window that is about to become READY. Other
 * guests' crash loops (e.g. a daemon restarting) must not fail this
 * app's open either, so pkg must match exactly.
 */
object GuestCrashLog {
    private val stages = setOf("guest_crash", "process_died")

    /** Returns the first matching crash line for [pkg]'s main process, or null. */
    fun findMainProcessCrash(text: String, pkg: String): String? {
        if (pkg.isBlank()) return null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val fields = HashMap<String, String>()
            for (token in line.split(Regex("\\s+"))) {
                val eq = token.indexOf('=')
                if (eq > 0) fields[token.substring(0, eq)] = token.substring(eq + 1)
            }
            if (fields["stage"] !in stages) continue
            if (fields["pkg"] != pkg) continue
            // Main process only; missing process field is not proof.
            if (fields["process"] != pkg) continue
            return line
        }
        return null
    }
}
