package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.catalog.InstallCoordinator
import dev.agentphone.catalog.InstallStatus
import dev.agentphone.contracts.AppId

private val string = JsonSchema(JsonType.STRING)
private val version = ContractVersion("1.0")

internal fun ToolRegistry.registerInstallTools(installs: InstallCoordinator) {
    register(ToolDescriptor("app_install", version,
        "按名称或包名装入应用。需要 operationId。返回 in_progress 时用 app_install_status 查询。",
        JsonSchema(JsonType.OBJECT, mapOf("name" to string, "packageName" to string,
            "timeoutMillis" to JsonSchema(JsonType.NUMBER))), SideEffect.SESSION_CONTROL)) { call ->
        val args = call.arguments
        installs.install(requireNotNull(call.operationId), args["name"] as? String, args["packageName"] as? String,
            (args["timeoutMillis"] as? Number)?.toLong() ?: 120_000L).toolResult()
    }
    register(ToolDescriptor("app_install_status", version, "按 packageName 或 appId 查询装入进度和桌面可见性",
        JsonSchema(JsonType.OBJECT, mapOf("packageName" to string, "appId" to string)), SideEffect.READ_ONLY)) { call ->
        installs.status(call.arguments["packageName"] as? String, (call.arguments["appId"] as? String)?.let(::AppId)).toolResult()
    }
}

private fun InstallStatus.toolResult() = ToolResult(mapOf(
    "status" to status, "appId" to appId?.value, "displayName" to displayName, "packageName" to packageName,
    "versionName" to versionName, "versionCode" to versionCode, "phase" to phase.name,
    "code" to code, "message" to message, "retryable" to retryable, "desktopEntryVisible" to desktopEntryVisible,
), isError = status == "failed" || status == "needs_user")

internal fun ToolRegistry.registerProbeTool(collect: (String?) -> Map<String, Any?>) {
    register(ToolDescriptor("probe_collect", version, "读取当前进程的系统网络与最近离屏统计，可选 host 走系统默认解析",
        JsonSchema(JsonType.OBJECT, mapOf("host" to string)), SideEffect.READ_ONLY)) { call ->
        ToolResult(collect(call.arguments["host"] as? String))
    }
}
