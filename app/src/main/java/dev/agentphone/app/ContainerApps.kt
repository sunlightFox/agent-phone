package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.bridge.InstallStatus
import dev.agentphone.catalog.*
import dev.agentphone.contracts.*
import dev.agentphone.engine.api.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

/** Encode upper-case letters with '-' (not legal in package names) so case cannot collide. */
internal fun appIdForPackage(packageName: String): AppId {
    require(packagePattern.matches(packageName)) { "Android 包名无效" }
    BuiltInApps.all.firstOrNull { it.packageName == packageName }?.let { return it.appId }
    return AppId(buildString {
        append("guest.")
        for (c in packageName) {
            if (c.isUpperCase()) append('-')
            append(c.lowercaseChar())
        }
    })
}

internal fun CatalogStore.containerApps(): List<ContainerApp> = recordsSnapshot().mapNotNull { (record, state) ->
    if (state?.phase == BootstrapPhase.USER_REMOVED) return@mapNotNull null
    // BootstrapSource has no imported-files case. A materialized local package uses the
    // file route in the desktop router, while MCP reports its actual external source.
    val source = when (record.source) {
        BootstrapSource.PREINSTALLED_PACKAGE ->
            if (record.verifiedSha256 == null && record.baseApkPath?.startsWith("/") == true) "apk_path"
            else "preinstalled_package"
        else -> record.source.name.lowercase()
    }
    ContainerApp(
        record.appId, record.displayName, record.packageName,
        record.ready && state?.phase == BootstrapPhase.READY, source, record.versionName, record.versionCode,
        state?.phase?.name, record.appId == BuiltInAppIds.DSH, state?.error?.code, state?.error?.message,
    )
}

internal fun registrationMatches(installed: InstalledPackage, status: EngineStatus): Boolean =
    status is EngineStatus.Registered && status.entry.state == RegistryState.AVAILABLE &&
        status.entry.installed.let {
            it.appId == installed.appId && it.identity == installed.identity &&
                it.generation == installed.generation && it.source == installed.source
        }

private fun failure(code: String, message: String): PortResult<Nothing> =
    PortResult(code = ErrorCode.entries.find { it.name == code }, sourceCode = code, message = message)

private fun PortResult<*>.failure(): PortResult<Nothing> =
    failure(sourceCode ?: code?.name ?: "UNKNOWN_OUTCOME", message ?: "无法确认操作结果")

/** Engine operations and desktop launches share one worker. Status lookups never wait in its queue. */
internal class ContainerApps(
    private val store: CatalogStore,
    private val engine: ManagedEngine,
    private val sessions: OffscreenSessionManager,
    private val current: () -> SessionInfo?,
    private val worker: ExecutorService,
    private val ownPackage: String,
    private val findHost: (String) -> HostPackageInfo?,
    private val inspect: (File) -> HostPackageInfo?,
    private val trustedSigner: (AppId) -> String?,
    private val publishBuiltInHost: (CatalogRecord) -> Unit,
    private val removeBuiltIn: (AppId) -> Unit,
) : AppManagerPort {
    private val installs = ConcurrentHashMap<String, InstallOutcome>()

    override fun list(timeoutMillis: Long) = PortResult(store.containerApps())

    private fun active() = current()?.takeUnless { it.state == SessionState.CLOSED || it.state == SessionState.FAILED }

    private fun <T> submit(timeoutMillis: Long, work: (Long) -> PortResult<T>): PortResult<T> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        val future = worker.submit<PortResult<T>> {
            if (System.nanoTime() >= deadline) failure("TIMEOUT", "请求已过期，未执行")
            else work(deadline)
        }
        return try {
            future.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(false)
            failure("UNKNOWN_OUTCOME", "等待引擎超时，可能已执行。先回读目录和会话，勿自动重放")
        }
    }

    override fun open(appId: AppId?, packageName: String?, timeoutMillis: Long): PortResult<SessionInfo> {
        require((appId == null) != (packageName == null))
        val id = appId ?: store.containerApps().singleOrNull { it.packageName == packageName }?.appId
            ?: appIdForPackage(requireNotNull(packageName))
        return submit(timeoutMillis) { deadline -> openNow(id, deadline) }
    }

    private fun openNow(id: AppId, deadline: Long): PortResult<SessionInfo> {
        val app = store.containerApps().find { it.appId == id }
            ?: return failure("NOT_INSTALLED", "目录没有 $id，请先用 app_install 装入")
        if (app.isSelf || app.packageName == ownPackage) return failure("NEEDS_USER", "禁止 Agent 操作自身或容器宿主")
        if (!app.ready) {
            return failure("NOT_READY", "$id 装入阶段 ${app.state}。${app.errorMessage.orEmpty()} 请用 apps_list 复查装入状态")
        }
        if (active() != null) return failure("USER_ACTIVE", "已有活动租约，请先 session_close")
        val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        if (remaining <= 0) return failure("TIMEOUT", "等待离屏窗口前请求已超时")
        // The session allocates the display lease before its launcher calls the engine.
        val result = sessions.open(OpenSessionRequest(id, remaining))
        if (result.code == ErrorCode.ENGINE_UNAVAILABLE) {
            return failure("ENGINE_UNAVAILABLE", "离屏启动失败，guest 内核尚未就绪。${result.message.orEmpty()} 请报告阻碍并停止")
        }
        val info = result.value
        if (result.isSuccess && info != null && info.appId == id && info.state == SessionState.READY &&
            !info.windowId.isNullOrBlank() && (info.displayId ?: 0) > 0 &&
            System.nanoTime() < deadline) return result
        if (info != null) sessions.close(info.lease, 1000)
        engine.close(id)
        return if (!result.isSuccess) result else failure("NOT_READY", "未能在期限内核实离屏目标窗口")
    }

    override fun install(request: AppInstallRequest): InstallOutcome {
        val id = UUID.randomUUID().toString()
        val pending = InstallOutcome(id, InstallStatus.IN_PROGRESS, message = "正在核验来源或登记",
            nextSteps = listOf("用 app_install_status 查询 installId，勿重复提交"))
        installs[id] = pending
        val future = worker.submit<InstallOutcome> {
            val result = try {
                installNow(id, request)
            } catch (_: Exception) {
                failed(id, "UNKNOWN_OUTCOME", "装入异常中断，请先用 apps_list 回读目录")
            }
            installs[id] = result
            result
        }
        return try {
            future.get(minOf(1500L, request.timeoutMillis), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            installs.getValue(id)
        }
    }

    override fun installStatus(installId: String, timeoutMillis: Long): PortResult<InstallOutcome> =
        installs[installId]?.let { PortResult(it) } ?: failure("NOT_READY", "找不到 installId，进程重启后记录丢失。请回读 apps_list")

    private fun failed(id: String, code: String, message: String) =
        InstallOutcome(id, InstallStatus.FAILED, code = code, message = message,
            nextSteps = listOf("用 apps_list 核对目录和装入来源"))

    private fun installNow(id: String, request: AppInstallRequest): InstallOutcome {
        val pkg = request.packageName
        if (pkg == ownPackage) return failed(id, "NEEDS_USER", "不能将容器宿主装为 guest")
        if (pkg != null && !packagePattern.matches(pkg)) return failed(id, "INVALID_PACKAGE", "包名无效")
        val imported = request.source == InstallSource.APK_PATH
        val info = when {
            imported -> {
                val files = request.apkPaths.map { File(it) }
                if (files.isEmpty() || files.any { !it.isAbsolute || !it.extension.equals("apk", true) || !it.isFile || !it.canRead() }) {
                    return failed(id, "SOURCE_UNAVAILABLE", "请提供已落盘、可读的 .apk 绝对路径，base 在前")
                }
                inspect(files.first()) ?: return failed(id, "INVALID_PACKAGE", "无法解析 base APK")
            }
            request.source == InstallSource.CHROME || request.source == InstallSource.YINGYONGBAO || pkg == null ->
                return downloadSteps(id, request)
            else -> {
                val host = findHost(requireNotNull(pkg))
                if (host == null && request.source == InstallSource.AUTO) return downloadSteps(id, request)
                host ?: return failed(id, "HOST_PACKAGE_NOT_FOUND", "宿主未安装或包不可见，请核对包名或用 auto 查找来源")
            }
        }
        if (info.packageName == ownPackage || !packagePattern.matches(info.packageName) ||
            (pkg != null && pkg != info.packageName)) return failed(id, "INVALID_PACKAGE", "来源包名与目标不符或指向容器自身")
        val appId = appIdForPackage(info.packageName)
        if (active()?.appId == appId) return failed(id, "USER_ACTIVE", "请先关闭该应用的离屏会话")
        val builtin = BuiltInApps.all.find { it.appId == appId }
        if (builtin != null) {
            if (store.state(appId)?.phase in busyPhases) return failed(id, "NOT_READY", "首次装入正在执行，请稍后复查")
            val expected = trustedSigner(appId) ?: store.record(appId)?.signerSha256
            if (expected == null || !expected.equals(info.signerSha256, ignoreCase = true)) {
                return failed(id, "SIGNING_MISMATCH", "无法核实内置应用签名，保留原目录")
            }
        }
        val source = if (imported) InstallRequest.ImportedFiles(appId, request.apkPaths)
            else InstallRequest.HostReference(info.packageName, appId)
        val installed = when (val result = engine.install(source)) {
            is InstallResult.Rejected -> return failed(id, result.code.name, result.message)
            is InstallResult.NeedsUser -> return failed(id, result.code.name, result.message)
            is InstallResult.Installed -> result.installedPackage
        }
        val signer = info.signerSha256
        if (installed.appId != appId || installed.identity.packageName != info.packageName ||
            installed.identity.versionCode != info.versionCode ||
            (installed.source == PackageSource.IMPORTED_FILES) != imported ||
            (signer != null && signer !in installed.identity.signingCertSha256) ||
            !registrationMatches(installed, engine.status(appId))) {
            return failed(id, "UNKNOWN_OUTCOME", "引擎登记回读与目标不符，未发布新目录条目")
        }
        val record = CatalogRecord(
            appId, info.label.ifBlank { info.packageName }, IconSource.PackageIcon(info.packageName),
            store.record(appId)?.sortOrder ?: builtin?.sortOrder ?: store.nextSortOrder(),
            if (imported) BootstrapSource.PREINSTALLED_PACKAGE else BootstrapSource.HOST_REFERENCE,
            info.packageName, installed.identity.versionName, info.versionCode, info.signerSha256,
            installed.base.path, installed.splits.map { it.path }, ready = true,
        )
        if (builtin != null && !imported) publishBuiltInHost(record)
        else store.upsert(record, BootstrapState(appId, BootstrapPhase.READY, source = record.source))
        val listed = list(request.timeoutMillis).value.orEmpty()
        if (listed.none { it.appId == appId && it.ready && it.packageName == info.packageName && it.versionCode == info.versionCode } ||
            !registrationMatches(installed, engine.status(appId))) {
            return failed(id, "UNKNOWN_OUTCOME", "未能同时确认目录和引擎登记，请先回读 apps_list")
        }
        return InstallOutcome(id, InstallStatus.INSTALLED, appId, message = "容器登记及目录回读已确认，尚未验证 guest 启动",
            nextSteps = listOf("用 app_open 离屏打开 $appId，成功后调用 ui_snapshot"))
    }

    private fun downloadSteps(id: String, request: AppInstallRequest): InstallOutcome {
        val target = if (request.source == InstallSource.CHROME) BuiltInApps.CHROME else BuiltInApps.QQ_DOWNLOADER
        val query = request.packageName ?: request.appName ?: return failed(id, "INVALID_PACKAGE", "请提供包名或应用名")
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
        val opened = openNow(target.appId, deadline)
        val message = if (opened.isSuccess) "已打开离屏${target.displayName}，需继续查找下载"
            else "卡在离屏打开${target.displayName}。${opened.message}"
        return InstallOutcome(id, InstallStatus.NEEDS_UI_ACTION, code = opened.sourceCode ?: opened.code?.name,
            message = "$message。目标应用尚未下载或登记", session = opened.value, targetAppId = target.appId,
            nextSteps = listOf(
                "已有 session 时直接使用，否则须先解决启动阻碍，再 app_open ${target.appId}",
                "ui_snapshot 后按 handle 用 ui_input 和 ui_click 搜索「$query」，每步回读",
                "确认官方来源并下载。需授权或系统交互时停止并报告",
                "取得可读 APK 后 app_install source=apk_path，或确认宿主安装后按包名用 host_reference 复查",
            ))
    }

    private fun closeSession(id: AppId, timeoutMillis: Long): PortResult<Unit> {
        val info = active()?.takeIf { it.appId == id } ?: return PortResult(Unit)
        val result = sessions.close(info.lease, timeoutMillis)
        if (!result.isSuccess) return result
        val read = sessions.status(info.lease, timeoutMillis)
        val confirmed = read.value
        return if (read.isSuccess && confirmed != null && confirmed.lease == info.lease && confirmed.state == SessionState.CLOSED) PortResult(Unit)
            else failure("UNKNOWN_OUTCOME", "无法确认离屏会话已关闭")
    }

    override fun uninstall(appId: AppId, timeoutMillis: Long) = submit<AppMutationResult>(timeoutMillis) {
        if (appId == BuiltInAppIds.DSH) return@submit failure("NEEDS_USER", "禁止卸载正在提供 MCP 的 dsh 自身")
        if (store.containerApps().none { it.appId == appId }) return@submit failure("NOT_INSTALLED", "目标不在容器目录")
        val closed = closeSession(appId, timeoutMillis)
        if (!closed.isSuccess) return@submit closed.failure()
        val result = engine.revoke(appId)
        if (result is EngineResult.Failed) return@submit failure(result.code.name, result.message)
        if (engine.status(appId) != EngineStatus.NotRegistered) return@submit failure("UNKNOWN_OUTCOME", "撤销未确认，保留目录")
        if (BuiltInApps.all.any { it.appId == appId }) removeBuiltIn(appId) else store.remove(appId)
        if (store.containerApps().any { it.appId == appId }) return@submit failure("UNKNOWN_OUTCOME", "引擎已撤销，目录仍有此条目")
        PortResult(AppMutationResult(appId, "uninstalled", "已撤销容器实例并确认目录移除，宿主包不变"))
    }

    override fun stop(appId: AppId, timeoutMillis: Long) = submit<AppMutationResult>(timeoutMillis) {
        if (appId == BuiltInAppIds.DSH) return@submit failure("NEEDS_USER", "不能停止提供 MCP 的 dsh 自身")
        if (store.containerApps().none { it.appId == appId }) return@submit failure("NOT_INSTALLED", "目标不在容器目录")
        val running = active()?.appId == appId
        if (!running && engine.status(appId) == EngineStatus.NotRegistered) {
            return@submit PortResult(AppMutationResult(appId, "already_stopped", "未登记且无离屏会话"))
        }
        val closed = closeSession(appId, timeoutMillis)
        if (!closed.isSuccess) return@submit closed.failure()
        val result = engine.close(appId)
        if (result is EngineResult.Failed) return@submit failure(result.code.name,
            (if (running) "离屏会话已关闭" else "未发现活动离屏会话") + "，引擎关闭失败。${result.message}")
        if (active()?.appId == appId) return@submit failure("UNKNOWN_OUTCOME", "回读仍有活动离屏会话")
        PortResult(AppMutationResult(appId, if (running) "stopped" else "already_stopped",
            "引擎 close 已完成，回读无活动离屏会话。引擎未提供独立的进程存活查询"))
    }

    private companion object {
        val busyPhases = setOf(BootstrapPhase.PENDING, BootstrapPhase.ACQUIRING, BootstrapPhase.VERIFYING, BootstrapPhase.PREPARING)
    }
}
