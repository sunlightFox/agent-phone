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
        "CRASH_FUSE_OPEN" -> "guest 正在熔断冷却，请稍候点击重试。"
        "GUEST_CRASHED" -> "guest 打开后崩溃，请查看诊断日志，稍候点击重试。"
        "WINDOW_TIMEOUT", "MIGRATION_TIMEOUT", "APPLIED_MISMATCH" ->
            "窗口未在限定时间出现，请点击重试，仍失败则关闭会话后重开。"
        "BINDER_DEAD" -> "guest 控制通道已断开，请关闭会话后点击重试。"
        "IO_FAILURE" -> "引擎未确认 guest 窗口，请查看 engine.log 的 crash_fuse_open、process_died 或 window_timeout 后重试。"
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
