package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.LaunchResult

internal data class LaunchDiagnostic(val title: String, val body: String)

internal fun launchDiagnostic(record: CatalogRecord?, result: LaunchResult): LaunchDiagnostic? {
    val name = record?.displayName ?: result.appId.value
    val code: String
    val message: String
    when (result) {
        is LaunchResult.Failed -> { code = result.code; message = result.message }
        is LaunchResult.NotReady -> { code = "NOT_READY"; message = result.reason }
        is LaunchResult.Unsupported -> { code = "UNSUPPORTED"; message = result.reason }
        is LaunchResult.Accepted -> return null
    }
    val source = record?.source?.name ?: "无"
    val basePath = record?.baseApkPath ?: "无"
    val packageName = record?.packageName ?: "无"
    val next = when (code) {
        "ENGINE_UNAVAILABLE" -> "请在容器 guest 内核接通后重试。"
        "UNSUPPORTED_MODE" -> "请使用支持手动前台打开的容器内核后重试。"
        "SIGNING_MISMATCH", "SIGNATURE_MISMATCH" -> "请核对应用签名并重新装入可信来源。"
        "SOURCE_UNAVAILABLE", "NOT_READY" -> "请在桌面检查装入状态，恢复来源后重试。"
        else -> "请检查装入状态后重试。若仍失败，请复制完整错误反馈。"
    }
    val body = buildString {
        append("应用名：").append(name)
        append("\n错误码：").append(code)
        append("\n完整信息：\n").append(message)
        append("\n下一步：").append(next)
        append("\nappId：").append(result.appId.value)
        append("\n来源 source：").append(source)
        append("\nbaseApkPath：").append(basePath)
        record?.splitApkPaths?.forEach { append("\nsplitApkPath：").append(it) }
        append("\n包名：").append(packageName)
    }
    return LaunchDiagnostic("$name 启动失败 · [$code]", body)
}
