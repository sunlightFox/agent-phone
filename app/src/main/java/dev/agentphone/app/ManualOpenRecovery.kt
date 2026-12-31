package dev.agentphone.app

/** Pure bounded watcher policy for a manual launch accepted by the engine. */
object ManualOpenRecovery {
    const val DEFAULT_TIMEOUT_MS = 20_000L

    /**
     * A guest process that is alive but whose window has not been seen yet
     * is still loading (clean-profile first runs routinely exceed
     * [DEFAULT_TIMEOUT_MS] on slow devices). Failing at the plain timeout
     * puts a modal host dialog over a guest that fronts moments later;
     * that dialog window then stays in the window stack above the guest
     * and intercepts/obscures its touch input while key focus belongs to
     * the guest (tap dead, TAB+ENTER alive). Only give up at this cap.
     */
    const val PROCESS_ALIVE_TIMEOUT_MS = 60_000L
    const val INITIAL_POLL_MS = 100L
    const val MAX_POLL_MS = 500L

    enum class Outcome { WAIT, READY, GUEST_CRASHED, CRASH_FUSE_OPEN, WINDOW_TIMEOUT, USER_LEFT }
    data class Evidence(
        val processAlive: Boolean,
        val windowVisible: Boolean,
        val mainProcessCrash: Boolean = false,
        val crashFuseOpen: Boolean = false,
        val userLeft: Boolean = false,
    )

    fun evaluate(evidence: Evidence, elapsedMs: Long, timeoutMs: Long = DEFAULT_TIMEOUT_MS): Outcome {
        if (evidence.userLeft) return Outcome.USER_LEFT
        // A live guest window wins over crash evidence: the crash line may
        // belong to a previous instance, and failing here puts a modal
        // host dialog over the guest that intercepts its touch input.
        if (evidence.processAlive && evidence.windowVisible) return Outcome.READY
        if (evidence.mainProcessCrash) return Outcome.GUEST_CRASHED
        if (evidence.crashFuseOpen) return Outcome.CRASH_FUSE_OPEN
        // Alive process, window not seen yet: still loading, not failed.
        if (evidence.processAlive && elapsedMs < PROCESS_ALIVE_TIMEOUT_MS) return Outcome.WAIT
        return if (elapsedMs >= timeoutMs) Outcome.WINDOW_TIMEOUT else Outcome.WAIT
    }

    /** What the host may do with a manual-open failure dialog right now. */
    enum class DialogAction { PRESENT, DEFER, DISMISS_ALIVE }

    /**
     * A failure dialog may only exist while the host desktop is the
     * foreground window. If the guest window is alive, the failure is
     * stale and any presented/pending dialog must be dropped; if the
     * host is not visible (guest or another app in front), presenting
     * would leave a host window above the foreground guest intercepting
     * its touches, so defer until the host resumes and re-check.
     */
    fun dialogAction(evidence: Evidence, hostVisible: Boolean): DialogAction = when {
        evidence.processAlive && evidence.windowVisible -> DialogAction.DISMISS_ALIVE
        hostVisible -> DialogAction.PRESENT
        else -> DialogAction.DEFER
    }

    fun nextPollDelay(previousMs: Long): Long =
        (previousMs * 2).coerceAtLeast(INITIAL_POLL_MS).coerceAtMost(MAX_POLL_MS)
}
