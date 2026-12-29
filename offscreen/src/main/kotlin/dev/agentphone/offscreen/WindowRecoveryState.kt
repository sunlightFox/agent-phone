package dev.agentphone.offscreen

/** Platform-free terminal semantics for display/window recovery integration. */
object WindowRecoveryState {
    enum class Status { STARTING, READY, FAILED, USER_TAKEOVER }
    enum class Code { MIGRATION_TIMEOUT, APPLIED_MISMATCH, GUEST_CRASHED, BINDER_DEAD, CRASH_FUSE_OPEN }
    enum class Signal {
        READY, MIGRATION_TIMEOUT, APPLIED_MISMATCH, GUEST_CRASHED,
        BINDER_DEAD, CRASH_FUSE_OPEN, USER_TAKEOVER
    }
    data class Result(
        val status: Status,
        val code: Code? = null,
        val retryable: Boolean,
        val suggestedAction: String,
    )

    fun resolve(signal: Signal): Result = when (signal) {
        Signal.READY -> Result(Status.READY, retryable = false, suggestedAction = "继续操作")
        Signal.USER_TAKEOVER -> Result(Status.USER_TAKEOVER, retryable = false,
            suggestedAction = "等待用户完成前台操作后重新读取状态")
        Signal.MIGRATION_TIMEOUT -> failed(Code.MIGRATION_TIMEOUT, "重试打开，仍失败则关闭会话后重开")
        Signal.APPLIED_MISMATCH -> failed(Code.APPLIED_MISMATCH, "重试窗口迁移，仍失败则关闭会话后重开")
        Signal.GUEST_CRASHED -> failed(Code.GUEST_CRASHED, "等待熔断冷却后重试打开")
        Signal.BINDER_DEAD -> failed(Code.BINDER_DEAD, "关闭会话后重开")
        Signal.CRASH_FUSE_OPEN -> failed(Code.CRASH_FUSE_OPEN, "等待熔断冷却后重试打开")
    }

    private fun failed(code: Code, action: String) =
        Result(Status.FAILED, code, retryable = true, suggestedAction = action)
}
