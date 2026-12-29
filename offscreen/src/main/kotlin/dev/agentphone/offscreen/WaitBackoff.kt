package dev.agentphone.offscreen

/** Bounded exponential delay for worker-side readiness checks. It reduces
 * repeated Binder/main-thread tree walks while retaining prompt first polls
 * and the caller's original deadline. */
internal fun waitPollDelayMs(attempt: Int, remainingMs: Long, initialMs: Long = 20, maxMs: Long = 200): Long {
    require(initialMs > 0 && maxMs >= initialMs)
    val shift = attempt.coerceIn(0, 30)
    val factor = 1L shl shift
    val scaled = if (initialMs > maxMs / factor) maxMs else initialMs * factor
    return minOf(scaled, remainingMs.coerceAtLeast(1)).coerceAtLeast(1)
}
