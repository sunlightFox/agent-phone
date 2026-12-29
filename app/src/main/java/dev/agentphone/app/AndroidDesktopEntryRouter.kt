package dev.agentphone.app

import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult

/** 所有桌面条目共用的启动入口。S2 接入容器启动后端，S4 接入本机 dsh web 宿主页。 */
class AndroidDesktopEntryRouter {
    fun route(request: LaunchRequest): LaunchResult =
        LaunchResult.Unsupported(request.appId, "S1 尚未接入应用启动后端")
}
