package dev.agentphone.contracts

/** app 路由使用的启动来源。S1 的 desktop 只产生手动请求。 */
enum class LaunchOrigin {
    /** 用户点击 desktop 上的普通应用图标。 */
    MANUAL_DESKTOP,

    /** Agent 只能在离屏窗口操作。离屏受阻必须停止，禁止切走用户屏幕。 */
    AGENT_OFFSCREEN,
}

/** desktop 向 app 提交的通用启动请求。内置应用与其他应用均以 AppId 寻址。 */
data class LaunchRequest(val appId: AppId, val origin: LaunchOrigin)

/** app 按原始 AppId 返回给调用方的路由结果。后端缺失必须返回 [Unsupported]。 */
enum class LaunchPath { ENGINE_GUEST, LOCAL_RUNTIME, HOST_APP, SYSTEM_INSTALLER }

sealed interface LaunchResult {
    val appId: AppId

    /** 按 path 标记已开始的路径。ENGINE_GUEST 的窗口可交互性仍需另行确认。 */
    data class Accepted(
        override val appId: AppId,
        val path: LaunchPath = LaunchPath.ENGINE_GUEST,
    ) : LaunchResult

    /** app 报告目标尚未就绪，desktop 可据此区分装入中的应用。 */
    data class NotReady(override val appId: AppId, val reason: String) : LaunchResult

    /** app 缺少所需启动能力，调用方不得将离屏请求改为前台请求。 */
    data class Unsupported(override val appId: AppId, val reason: String) : LaunchResult

    /** app 尝试启动后失败，向调用方保留错误码和原因。 */
    data class Failed(override val appId: AppId, val code: String, val message: String) : LaunchResult
}
