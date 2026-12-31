package dev.agentphone.app

/** Pure bounded watcher policy for a manual launch accepted by the engine. */
object ManualOpenRecovery {
    const val DEFAULT_TIMEOUT_MS = 20_000L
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
        return if (elapsedMs >= timeoutMs) Outcome.WINDOW_TIMEOUT else Outcome.WAIT
    }

    fun nextPollDelay(previousMs: Long): Long =
        (previousMs * 2).coerceAtLeast(INITIAL_POLL_MS).coerceAtMost(MAX_POLL_MS)
}
