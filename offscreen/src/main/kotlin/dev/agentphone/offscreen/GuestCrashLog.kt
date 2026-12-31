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

    enum class Kind { MAIN_PROCESS, RENDERER_OR_WEBVIEW_CHILD, TBS_NATIVE, UNKNOWN }
    data class Event(val line: String, val packageName: String, val processName: String, val kind: Kind)

    /** Classifies generic process evidence without relying on an application name. */
    fun classify(line: String, packageName: String, processName: String): Kind {
        val lower = line.lowercase()
        val child = processName != packageName &&
            (processName.startsWith("$packageName:") || processName.contains(":"))
        val native = lower.contains("native") || lower.contains("signal") ||
            lower.contains("tombstone") || lower.contains("abort")
        val webviewKernel = lower.contains("tbs") || lower.contains("x5") ||
            lower.contains("webview")
        return when {
            native && webviewKernel -> Kind.TBS_NATIVE
            child -> Kind.RENDERER_OR_WEBVIEW_CHILD
            processName == packageName -> Kind.MAIN_PROCESS
            else -> Kind.UNKNOWN
        }
    }

    /** First matching process death, including renderer/native classification. */
    fun findEvent(text: String, pkg: String): Event? {
        if (pkg.isBlank()) return null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val fields = parse(line)
            if (fields["stage"] !in stages || fields["pkg"] != pkg) continue
            val process = fields["process"] ?: continue
            return Event(line, pkg, process, classify(line, pkg, process))
        }
        return null
    }

    /**
     * Returns the latest matching crash line for [pkg]'s main process, or
     * null. A crash superseded by a later main-process init/resume in the
     * same segment is stale (previous instance pruned during relaunch, or
     * the guest restarted itself): reporting it fails a live manual open
     * and the failure dialog then intercepts all guest touch input.
     */
    fun findMainProcessCrash(text: String, pkg: String): String? {
        if (pkg.isBlank()) return null
        var crash: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val fields = parse(line)
            if (fields["pkg"] != pkg) continue
            when (fields["stage"]) {
                in stages -> {
                    // Main process only; missing process field is not proof.
                    if (fields["process"] == pkg) crash = line
                }
                "init_process", "guest_resumed" -> {
                    if (fields["process"] == pkg || fields["stage"] == "guest_resumed") {
                        crash = null
                    }
                }
            }
        }
        return crash
    }

    private fun parse(line: String): HashMap<String, String> {
        val fields = HashMap<String, String>()
        for (token in line.split(Regex("\\s+"))) {
            val eq = token.indexOf('=')
            if (eq > 0) fields[token.substring(0, eq)] = token.substring(eq + 1)
        }
        return fields
    }
}
