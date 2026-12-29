package dev.agentphone.app

import dev.agentphone.catalog.CatalogRecord
import dev.agentphone.contracts.AppId
import dev.agentphone.contracts.BootstrapPhase
import dev.agentphone.contracts.BootstrapSource
import dev.agentphone.contracts.BootstrapState
import dev.agentphone.contracts.LaunchOrigin
import dev.agentphone.contracts.LaunchRequest
import dev.agentphone.contracts.LaunchResult
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.EngineStatus
import dev.agentphone.engine.api.EngineResult
import dev.agentphone.engine.api.RegistryState
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.api.InstallRequest
import dev.agentphone.engine.api.InstallResult
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult

internal interface LaunchEngineGateway {
    fun install(request: InstallRequest): InstallResult
    fun open(appId: AppId, mode: OpenMode, displayLease: DisplayLease?): OpenResult
    fun status(appId: AppId): EngineStatus
}

internal interface ManagedEngine : LaunchEngineGateway {
    fun close(appId: AppId): EngineResult
    fun revoke(appId: AppId): EngineResult
}

internal fun interface ManualOpenFallback {
    /** Null means no host-side path is available. */
    fun launch(record: CatalogRecord): LaunchResult?
}

internal fun interface LocalRuntimeGateway {
    fun open(appId: AppId): LaunchResult
}

/**
 * 所有条目共用一路由，只按目录来源选择装入方式。
 * MANUAL_DESKTOP 在 guest 引擎不能打开时可调用宿主/安装器回退。Agent 永远保持离屏 fail-closed。
 */
internal class AndroidDesktopEntryRouter(
    private val findRecord: (AppId) -> CatalogRecord?,
    private val findState: (AppId) -> BootstrapState?,
    private val engine: LaunchEngineGateway,
    private val isFile: (String) -> Boolean,
    private val localRuntime: LocalRuntimeGateway = LocalRuntimeGateway {
        LaunchResult.Unsupported(it, "本地运行时宿主页不可用")
    },
    private val manualFallback: ManualOpenFallback = ManualOpenFallback { null },
) {
    fun route(request: LaunchRequest, displayLease: DisplayLease? = null): LaunchResult {
        if ((request.origin == LaunchOrigin.AGENT_OFFSCREEN) != (displayLease != null) ||
            displayLease != null && displayLease.appId != request.appId
        ) return LaunchResult.Failed(request.appId, "UNSUPPORTED_MODE", "显示租约与打开请求不符")
        return checked(request) { displayLease }
    }

    fun openAgent(appId: AppId, displayId: Int, epoch: Long): LaunchResult =
        checked(LaunchRequest(appId, LaunchOrigin.AGENT_OFFSCREEN)) { generation ->
            DisplayLease(appId, generation, displayId, epoch)
        }

    private fun checked(request: LaunchRequest, lease: (Long) -> DisplayLease?): LaunchResult = try {
        routeLaunch(request, lease)
    } catch (e: Exception) {
        LaunchResult.Failed(request.appId, "LAUNCH_EXCEPTION", e.message ?: e.javaClass.name)
    }

    private fun routeLaunch(request: LaunchRequest, lease: (Long) -> DisplayLease?): LaunchResult {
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
                    return LaunchResult.Failed(appId, "SOURCE_UNAVAILABLE", "应用 ${record.displayName}（$appId）缺少宿主包名，无法查询或打开宿主界面。请修复目录记录后重试。")
                }
                InstallRequest.HostReference(packageName, appId)
            }
            BootstrapSource.OFFICIAL_DOWNLOAD, BootstrapSource.PREINSTALLED_PACKAGE -> {
                val base = record.baseApkPath
                if (base.isNullOrBlank() || base.startsWith("assets://") || !isFile(base) ||
                    record.splitApkPaths.any { it.startsWith("assets://") || !isFile(it) }) {
                    return LaunchResult.Failed(appId, "SOURCE_UNAVAILABLE",
                        "来源 APK 尚未全部落盘为可装入文件。请重试装入，确认 base APK 和 split APK 文件存在且可读")
                }
                InstallRequest.ImportedFiles(appId, listOf(base) + record.splitApkPaths)
            }
            BootstrapSource.LOCAL_RUNTIME ->
                return localRuntime.open(appId)
        }

        val status = engine.status(appId)
        val registeredVersionMatches = status is EngineStatus.Registered &&
            status.entry.state == RegistryState.AVAILABLE &&
            status.entry.installed.identity.packageName == record.packageName &&
            (status.entry.installed.source == PackageSource.HOST_REFERENCE) == (installRequest is InstallRequest.HostReference) &&
            (record.versionCode == null || record.versionCode == status.entry.installed.identity.versionCode)
        val installed = if (registeredVersionMatches) {
            (status as EngineStatus.Registered).entry.installed
        } else {
            when (val result = engine.install(installRequest)) {
                is InstallResult.Installed -> result.installedPackage
                is InstallResult.Rejected -> return LaunchResult.Failed(appId, result.code.name, contextualEngineMessage(record, result.code.name, result.message))
                is InstallResult.NeedsUser -> return LaunchResult.Failed(appId, result.code.name, contextualEngineMessage(record, result.code.name, result.message))
            }
        }

        val mode = when (request.origin) {
            LaunchOrigin.MANUAL_DESKTOP -> OpenMode.MANUAL_FOREGROUND
            LaunchOrigin.AGENT_OFFSCREEN -> OpenMode.AGENT_OFFSCREEN
        }
        val displayLease = lease(installed.generation)
        if ((mode == OpenMode.AGENT_OFFSCREEN) != (displayLease != null) ||
            displayLease != null && (displayLease.appId != appId || displayLease.generation != installed.generation)
        ) return LaunchResult.Failed(appId, "UNSUPPORTED_MODE", "显示租约与打开请求不符")
        return when (val result = engine.open(appId, mode, displayLease)) {
            // Accepted 只表示引擎已接收请求，窗口能否交互须另行确认。
            is OpenResult.Accepted -> LaunchResult.Accepted(appId)
            is OpenResult.Failed -> openFailure(request, record, result.code.name, result.message)
            is OpenResult.NeedsUser -> openFailure(request, record, result.code.name, result.message)
        }
    }
    private fun openFailure(request: LaunchRequest, record: CatalogRecord, code: String, rawMessage: String): LaunchResult {
        if (request.origin == LaunchOrigin.MANUAL_DESKTOP &&
            (code == "ENGINE_UNAVAILABLE" || code == "UNSUPPORTED_MODE")
        ) {
            val fallback = runCatching { manualFallback.launch(record) }.getOrNull()
            if (fallback != null) return fallback
        }
        return LaunchResult.Failed(request.appId, code, contextualEngineMessage(record, code, rawMessage))
    }
}

internal fun engineErrorMessage(code: String, rawMessage: String): String {
    val chinese = when (code) {
        "ENGINE_UNAVAILABLE" -> "容器 guest 内核尚未接通，当前无法在容器内打开应用"
        "UNSUPPORTED_MODE" -> "当前引擎不支持此打开模式"
        "SOURCE_UNAVAILABLE" -> "应用来源不可用"
        "SIGNING_MISMATCH", "SIGNATURE_MISMATCH" -> "应用签名核对失败"
        else -> "引擎返回打开失败"
    }
    if (rawMessage.any { it in '\u4e00'..'\u9fff' }) return rawMessage
    return "$chinese。原始错误码 $code，原始消息：$rawMessage"
}



internal fun contextualEngineMessage(record: CatalogRecord, code: String, rawMessage: String): String {
    val localized = engineErrorMessage(code, rawMessage)
    if (code != "SOURCE_UNAVAILABLE") return localized
    val packageName = record.packageName ?: "无"
    val path = record.baseApkPath ?: "无"
    return "${record.displayName}（${record.appId}）来源 ${record.source.name}，包名=$packageName，APK 路径=$path。期望该路径可读且包名、签名、版本与目录记录一致。实际引擎错误：$localized。请恢复该来源文件或点重试重新下载。"
}
