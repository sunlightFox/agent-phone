package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.LaunchPath
import dev.agentphone.contracts.LaunchResult

internal data class LaunchDiagnostic(val title: String, val body: String, val installerNotice: Boolean)

internal fun launchDiagnostic(record: CatalogRecord?, result: LaunchResult): LaunchDiagnostic? {
    if (result is LaunchResult.Accepted) {
        if (result.path != LaunchPath.SYSTEM_INSTALLER) return null
        val name = record?.displayName ?: result.appId.value
        return LaunchDiagnostic(
            "$name 安装器已打开",
            "手动桌面启动结果：系统安装器。此时 APK 仍是宿主设备上的安装流程，不代表容器 guest 已打开。安装完成后返回桌面再点图标。",
            true,
        )
    }
    val name = record?.displayName ?: result.appId.value
    val code: String
    val message: String
    when (result) {
        is LaunchResult.Failed -> { code = result.code; message = result.message }
        is LaunchResult.NotReady -> { code = "NOT_READY"; message = result.reason }
        is LaunchResult.Unsupported -> { code = "UNSUPPORTED"; message = result.reason }
        is LaunchResult.Accepted -> error("Handled above")
    }
    val source = record?.source?.name ?: "无"
    val basePath = record?.baseApkPath ?: "无"
    val packageName = record?.packageName ?: "无"
    val body = buildString {
        append("应用名：").append(name)
        append("\n错误码：").append(code)
        append("\n完整信息：\n").append(message)
        append("\nappId：").append(result.appId.value)
        append("\n来源 source：").append(source)
        append("\nbaseApkPath：").append(basePath)
        append("\n包名：").append(packageName)
    }
    return LaunchDiagnostic("$name 启动失败", body, false)
}
