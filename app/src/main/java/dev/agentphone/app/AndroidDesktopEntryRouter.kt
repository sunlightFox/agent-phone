package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapSource
import dev.agentphone.contracts.BootstrapState
import dev.agentphone.contracts.LaunchOrigin
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import dev.agentphone.engine.api.EngineStatus
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult

internal interface LaunchEngineGateway {
    fun install(request: InstallRequest): InstallResult
    fun open(appId: AppId, mode: OpenMode): OpenResult
    fun status(appId: AppId): EngineStatus
}

internal fun interface LocalRuntimeGateway {
    fun open(appId: AppId): LaunchResult
}

/**
 * 所有条目共用一路由，只按目录来源选择装入方式。
 * 手动请求直达前台，Agent 请求只打开离屏窗口。失败时不回退宿主或另一模式。
 */
internal class AndroidDesktopEntryRouter(
    private val findRecord: (AppId) -> CatalogRecord?,
    private val findState: (AppId) -> BootstrapState?,
    private val engine: LaunchEngineGateway,
    private val isFile: (String) -> Boolean,
    private val localRuntime: LocalRuntimeGateway = LocalRuntimeGateway {
        LaunchResult.Unsupported(it, "本地运行时宿主页不可用")
    },
) {
    fun route(request: LaunchRequest): LaunchResult = try {
        routeLaunch(request)
    } catch (e: Exception) {
        LaunchResult.Failed(request.appId, "LAUNCH_EXCEPTION", e.message ?: e.javaClass.name)
    }

    private fun routeLaunch(request: LaunchRequest): LaunchResult {
        val appId = request.appId
        val record = findRecord(appId)
            ?: return LaunchResult.Failed(appId, "UNKNOWN_APP", "应用不在容器目录中")
        if (record.source == BootstrapSource.LOCAL_RUNTIME && request.origin == LaunchOrigin.AGENT_OFFSCREEN) {
            return LaunchResult.Unsupported(appId, "本地运行时不支持 Agent 离屏打开")
        }
        val state = findState(appId)
        if (!record.ready || (state != null && state.phase != BootstrapPhase.READY)) {
            val reason = buildString {
                append("应用尚未就绪（装入阶段 ${state?.phase?.name ?: "未记录"}）")
                state?.error?.let { append("：[${it.code}] ${it.message}") }
            }
            return LaunchResult.NotReady(appId, reason)
        }

        val installRequest = when (record.source) {
            BootstrapSource.HOST_REFERENCE -> {
                val packageName = record.packageName
                if (packageName.isNullOrBlank()) {
                    return LaunchResult.Failed(appId, "SOURCE_UNAVAILABLE", "宿主引用缺少包名")
                }
                InstallRequest.HostReference(packageName, appId)
            }
            BootstrapSource.OFFICIAL_DOWNLOAD, BootstrapSource.PREINSTALLED_PACKAGE -> {
                val base = record.baseApkPath
                if (base.isNullOrBlank() || base.startsWith("assets://") || !isFile(base)) {
                    return LaunchResult.Failed(appId, "SOURCE_UNAVAILABLE", "来源 APK 尚未落盘为可装入文件")
                }
                InstallRequest.ImportedFiles(appId, listOf(base) + record.splitApkPaths)
            }
            BootstrapSource.LOCAL_RUNTIME ->
                return localRuntime.open(appId)
        }

        val status = engine.status(appId)
        val registeredVersionMatches = status is EngineStatus.Registered &&
            (record.versionCode == null || record.versionCode == status.entry.installed.identity.versionCode)
        if (!registeredVersionMatches) {
            when (val result = engine.install(installRequest)) {
                is InstallResult.Installed -> Unit
                is InstallResult.Rejected -> return LaunchResult.Failed(appId, result.code.name, result.message)
                is InstallResult.NeedsUser -> return LaunchResult.Failed(appId, result.code.name, result.message)
            }
        }

        val mode = when (request.origin) {
            LaunchOrigin.MANUAL_DESKTOP -> OpenMode.MANUAL_FOREGROUND
            LaunchOrigin.AGENT_OFFSCREEN -> OpenMode.AGENT_OFFSCREEN
        }
        return when (val result = engine.open(appId, mode)) {
            // Accepted 只表示引擎已接收请求，窗口能否交互须另行确认。
            is OpenResult.Accepted -> LaunchResult.Accepted(appId)
            is OpenResult.Failed -> LaunchResult.Failed(appId, result.code.name, result.message)
            is OpenResult.NeedsUser -> LaunchResult.Failed(appId, result.code.name, result.message)
        }
    }
}
