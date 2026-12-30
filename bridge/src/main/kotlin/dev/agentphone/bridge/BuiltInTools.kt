package dev.agentphone.bridge

import dev.agentphone.contracts.AppId
import java.net.URI
import java.util.concurrent.TimeUnit

private fun string(description: String, values: List<String>? = null) =
    JsonSchema(JsonType.STRING, description = description, enumValues = values)

private fun number(description: String) = JsonSchema(JsonType.NUMBER, description = description)
private val appIdField = "appId" to string("apps_list 返回的容器实例标识")
private val packageField = "packageName" to string("Android 包名，区分大小写")
private val leaseFields = mapOf("sessionId" to string("离屏 session.sessionId"), "epoch" to number("同一会话的租约代次"))
private val windowField = "windowId" to string("当前离屏窗口标识")
private val timeoutField = "timeoutMillis" to number("等待上限，默认 10000 毫秒，限制在 100 到 60000 毫秒")
private val operationField = "operationId" to string("可选。重试同一次写操作时沿用原 ID，新操作必须换 ID")

private fun ToolCall.integer(key: String): Long {
    val value = arguments.getValue(key) as Number
    require(value.toDouble() == value.toLong().toDouble()) { "$key 必须是整数" }
    return value.toLong()
}
private fun ToolCall.lease() = SessionLease(SessionId(arguments["sessionId"] as String), integer("epoch"))
private fun ToolCall.timeout() = ((arguments["timeoutMillis"] as? Number)?.toLong() ?: 10_000L).coerceIn(100, 60_000)

private fun ToolRegistry.add(
    name: String, description: String, effect: SideEffect,
    fields: Map<String, JsonSchema> = emptyMap(), required: Set<String> = emptySet(),
    handler: ToolHandler,
) {
    val props = if (effect == SideEffect.READ_ONLY) fields else fields + operationField
    register(ToolDescriptor(name, ContractVersion("1.0"), description, JsonSchema(JsonType.OBJECT, props, required), effect), handler)
}

private fun PortResult<*>.error(): ToolResult {
    val reason = sourceCode ?: code?.name ?: "UNKNOWN_OUTCOME"
    val body = mutableMapOf<String, Any?>("code" to reason, "message" to (message ?: "未确认结果"))
    currentWindowId?.let { body["currentWindowId"] = it }
    when (reason) {
        "USER_ACTIVE" -> body["nextStep"] = "已有 guest session 占用操作权。若为 PAUSED_USER_TAKEOVER，请先 session_status 等它恢复，或 session_close 后再打开其他应用。"
        "PAUSED_USER_TAKEOVER" -> body["nextStep"] = "用户正在前台操作此应用。不要重试 UI 动作，等待 session_status 返回 READY 后重新 ui_snapshot。"
        "STALE_TREE" -> body["nextStep"] = "用 currentWindowId 从头 ui_snapshot（省略 windowId 也会自动跟随到新窗口），使用新版本和句柄"
        "NOT_INSTALLED" -> body["nextStep"] = "先调用 app_install"
        "NOT_READY" -> body["nextStep"] = "核对 apps_list 和已有会话的 session_status"
        "ENGINE_UNAVAILABLE" -> body["nextStep"] = "停止操作，向用户报告 guest 内核不可用"
        "GUEST_CRASHED" -> body["nextStep"] = "guest 主进程已崩溃，勿自动重放；查 logs/engine.log 的 guest_crash/process_died/exit_reason 后报告"
    }
    return ToolResult(body, true, code)
}

private inline fun <T : Any> PortResult<T>.encode(content: (T) -> Map<String, Any?>): ToolResult =
    if (isSuccess) ToolResult(content(requireNotNull(value))) else error()

private fun PortResult<SessionInfo>.sessionResult() = encode {
    buildMap<String, Any?> {
        put("session", sessionMap(it))
        if (it.state == SessionState.PAUSED_USER_TAKEOVER) {
            put("nextStep", "用户正在前台操作此应用。不要派发 UI 动作，等用户切走后调用 session_status，READY 后重新 ui_snapshot。")
        }
    }
}
private fun InstallOutcome.result() = ToolResult(
    installMap(this), status == InstallStatus.FAILED || code != null, ErrorCode.entries.find { it.name == code },
)

internal fun ToolRegistry.registerLegacyCatalog(catalog: AppCatalogPort) {
    add("apps_list", "查询已就绪的容器应用 ID 列表。", SideEffect.READ_ONLY) {
        catalog.listApps(10_000).encode { ids -> mapOf("apps" to ids.map { it.value }) }
    }
}

internal fun ToolRegistry.registerApps(apps: AppManagerPort) {
    add("apps_list", "先查应用与可用层级。tier/availableTiers/hostInstalled：宿主已装应用默认 tier1_host_native（host_app_open+host_ui_* 操作，性能网络与宿主一致），容器登记为 tier4_container 回退（app_open+ui_*）。ready/installReady 表示装入与目录已就绪，不表示 guest 进程存活。sessionState 和 sessionProcessAlive 描述当前离屏会话状态，NOT_OPEN 表示没有活动离屏会话，null 表示无可验证证据。跳过 isSelf 的 dsh。选层前可调 tier_status。",
        SideEffect.READ_ONLY) {
        apps.list(10_000).encode { mapOf("apps" to it.map(::appMap)) }
    }
    add("app_install", "装入容器。auto 按包名优先引用可见宿主包，只有名称或需下载时引导离屏搜索。可选应用宝或 Chrome。已有文件用 apk_path。返回 installId，in_progress 用 app_install_status 查。needs_ui_action 须按 nextSteps 继续，遇 ENGINE_UNAVAILABLE 停止。installed 仅证明引擎登记和目录回读成功。",
        SideEffect.SESSION_CONTROL, mapOf(
            packageField, "appName" to string("应用名称，仅供搜索，不据此猜包名"),
            "source" to string("默认 auto。host_reference 必须提供 packageName，只查宿主。yingyongbao 和 chrome 需要离屏操作",
                InstallSource.entries.map { it.name.lowercase() }),
            "apkPaths" to JsonSchema(JsonType.ARRAY, description = "apk_path 专用，base 在前，随后为全部 split",
                items = string("已落盘且容器可读的 .apk 绝对路径")),
            timeoutField,
        )) { call ->
        val a = call.arguments
        val source = InstallSource.valueOf((a["source"] as? String ?: "auto").uppercase())
        val paths = (a["apkPaths"] as? List<*>)?.map { it as String }.orEmpty()
        val pkg = a["packageName"] as? String
        val name = a["appName"] as? String
        if (source == InstallSource.APK_PATH) require(paths.isNotEmpty())
        else {
            require("apkPaths" !in a && (!pkg.isNullOrBlank() || !name.isNullOrBlank()))
            if (source == InstallSource.HOST_REFERENCE) require(!pkg.isNullOrBlank())
        }
        apps.install(AppInstallRequest(pkg, name, source, paths, call.timeout())).result()
    }
    add("app_install_status", "用 installId 续查装入状态、错误和 nextSteps。needs_ui_action 每次回读真实 session（windowId 跟随当前窗口）和目录：session 已关闭时返回 CLOSED 或 session=null 及重新 app_install/app_open 的下一步，勿重试旧 session；下载已接管装入时返回 installed。记录保存在进程内，重启后请查 apps_list。",
        SideEffect.READ_ONLY, mapOf("installId" to string("app_install 返回的唯一 ID"), timeoutField), setOf("installId")) { call ->
        val result = apps.installStatus(call.arguments["installId"] as String, call.timeout())
        if (result.isSuccess) requireNotNull(result.value).result() else result.error()
    }
    fun mutation(name: String, description: String, invoke: (AppId, Long) -> PortResult<AppMutationResult>) {
        add(name, description, SideEffect.SESSION_CONTROL, mapOf(appIdField, timeoutField), setOf("appId")) { call ->
            invoke(AppId(call.arguments["appId"] as String), call.timeout()).encode {
                mapOf("appId" to it.appId.value, "status" to it.status, "message" to it.message)
            }
        }
    }
    mutation("app_stop", "按 appId 停止容器应用。关闭离屏会话和引擎实例，回读会话后返回 stopped 或 already_stopped，保留登记。", apps::stop)
    mutation("app_uninstall", "按 appId 撤销容器实例，会删除容器数据。仅在用户要求时调用，禁止卸载 dsh。引擎撤销并回读目录移除后返回 uninstalled，不影响宿主包。", apps::uninstall)
}

internal fun ToolRegistry.registerOpen(sessions: OffscreenSessionManager?, apps: AppManagerPort?) {
    add("app_open", "传 appId 或 packageName 二选一。只离屏打开已就绪应用，不切用户屏幕。收到 READY 后用 session 的 sessionId、epoch、windowId 调 ui_snapshot。NOT_INSTALLED 先装入，ENGINE_UNAVAILABLE 停止并报告。",
        SideEffect.SESSION_CONTROL, mapOf(appIdField, packageField, timeoutField)) { call ->
        val id = (call.arguments["appId"] as? String)?.let(::AppId)
        val pkg = call.arguments["packageName"] as? String
        require((id == null) != (pkg == null) && (pkg == null || pkg.isNotBlank()))
        val result = if (apps != null) apps.open(id, pkg, call.timeout())
            else requireNotNull(sessions).open(OpenSessionRequest(requireNotNull(id), call.timeout()))
        result.sessionResult()
    }
}

internal fun ToolRegistry.registerSessions(sessions: OffscreenSessionManager) {
    add("session_status", "传 sessionId 和 epoch 查询真实 session 状态、窗口和显示。READY 由当前 guest 窗口声明确认。用户接管时返回 PAUSED_USER_TAKEOVER，等用户切走后再次查询可自动恢复。窗口切换或 Binder 重连期间可能返回 NOT_READY 并给出可重试的 currentWindowId。空闲租约在活动续租后保持存活，10 分钟无活动后进入 1 分钟宽限，随后才关闭。",
        SideEffect.READ_ONLY, leaseFields + timeoutField, leaseFields.keys) { call ->
        sessions.status(call.lease(), call.timeout()).sessionResult()
    }
    add("session_close", "传 sessionId 和 epoch 结束离屏会话。切换目标或结束任务前调用，回读确认后返回 closed=true 和 CLOSED 会话。",
        SideEffect.SESSION_CONTROL, leaseFields + timeoutField, leaseFields.keys) { call ->
        val lease = call.lease()
        val closed = sessions.close(lease, call.timeout())
        if (!closed.isSuccess) return@add closed.error()
        sessions.status(lease, call.timeout()).let { read ->
            val info = read.value
            when {
                !read.isSuccess -> read.error()
                info == null || info.lease != lease || info.state != SessionState.CLOSED ->
                    PortResult<Unit>(code = ErrorCode.UNKNOWN_OUTCOME, message = "未确认 CLOSED，请查 session_status").error()
                else -> ToolResult(mapOf("closed" to true, "session" to sessionMap(info)))
            }
        }
    }
}

internal fun ToolRegistry.registerGuest(guest: GuestBridge) {
    val fields = leaseFields + mapOf(windowField, timeoutField, "cursor" to string("上页 continuationCursor"),
        "maxNodes" to number("每页节点数，默认 256，上限 512"))
    val inspect = ToolHandler { call ->
        val max = if ("maxNodes" in call.arguments) call.integer("maxNodes").coerceIn(1, 512).toInt() else 256
        val request = InspectRequest(call.lease(), call.arguments["windowId"] as? String, call.arguments["cursor"] as? String, max)
        guest.inspect(request, call.timeout()).encode { mapOf("snapshot" to snapshotMap(it)) }
    }
    add("ui_snapshot", "用 sessionId、epoch 读取离屏控件树 snapshot。按 nodes 的 handle、availableActions 和 treeRevision 操作，密码 text 恒为 null。truncated 时用 continuationCursor 续页。动作后重新读取。",
        SideEffect.READ_ONLY, fields, leaseFields.keys, inspect)
    add("ui_inspect", "ui_snapshot 的兼容同义名。传相同会话和分页参数，返回同一结构的 snapshot。",
        SideEffect.READ_ONLY, fields, leaseFields.keys, inspect)
    add("ui_wait", "用 sessionId、epoch 等待 text、resourceId、role 至少一项，多个条件同时完全匹配。用户接管期间立即返回 PAUSED_USER_TAKEOVER，不在用户操作时等待或派发。",
        SideEffect.READ_ONLY, leaseFields + mapOf(
            "text" to string("节点文本"), "resourceId" to string("节点资源 ID"),
            "role" to string("节点角色", UiRole.entries.map { it.name }), timeoutField,
        ), leaseFields.keys) { call ->
        val a = call.arguments
        val predicate = NodePredicate(a["text"] as? String, a["resourceId"] as? String, (a["role"] as? String)?.let { UiRole.valueOf(it) })
        guest.waitFor(WaitRequest(call.lease(), predicate, call.timeout())).encode {
            mapOf("matched" to true, "snapshot" to snapshotMap(it))
        }
    }
    fun action(name: String, description: String, extra: Map<String, JsonSchema> = emptyMap(), make: (Map<String, Any?>) -> UiAction) {
        val refs = leaseFields + mapOf(windowField, "treeRevision" to number("最新 snapshot 的树版本"))
        val args = refs + mapOf("handle" to string("本页节点句柄，仅 ui_back 可省略"), timeoutField) + extra
        val required = refs.keys + (if (name == "ui_back") emptySet() else setOf("handle")) +
            (if (name == "ui_input") setOf("text") else emptySet())
        add(name, "$description 使用最新快照的会话、窗口和树版本。返回 verified、dispatched_unverified、rejected 或 unknown_outcome 及证据或原因。动作后或 STALE_TREE 时重新 ui_snapshot，未知结果勿重放。",
            SideEffect.UI_WRITE, args, required) { call ->
            val a = call.arguments
            val request = UiActionRequest(call.lease(), a["windowId"] as String, call.integer("treeRevision"),
                a["handle"] as? String, requireNotNull(call.operationId), make(a), call.timeout())
            perform(guest, request)
        }
    }
    action("ui_click", "按 handle 点击可点击节点。") { UiAction.Click }
    action("ui_scroll", "按 handle 滑动可滚动节点，direction 默认 forward。", mapOf(
        "direction" to string("向前或向后滚动", listOf("forward", "backward")),
        "forward" to JsonSchema(JsonType.BOOLEAN, description = "旧参数，true 向前，false 向后"),
    )) { a ->
        require("direction" !in a || "forward" !in a)
        UiAction.Scroll((a["forward"] as? Boolean) ?: (a["direction"] != "backward"))
    }
    action("ui_input", "按 handle 向可编辑节点输入 text，密码输入不可读回。", mapOf("text" to string("目标文本"))) {
        UiAction.SetText(it["text"] as String)
    }
    action("ui_back", "仅在离屏目标窗口执行返回，handle 可省。") { UiAction.Back }
}

private fun perform(guest: GuestBridge, request: UiActionRequest): ToolResult {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(request.timeoutMillis)
    val outcome = try {
        guest.perform(request)
    } catch (_: Exception) {
        ActionResult.UnknownOutcome("动作异常中断，无法确认是否已派发")
    }
    val content = mutableMapOf<String, Any?>("treeRevision" to null, "nextStep" to "调用 ui_snapshot 回读页面并核对目标")
    val code = when (outcome) {
        is ActionResult.Verified -> {
            content["status"] = "verified"
            content["evidence"] = outcome.evidence
            content["treeRevision"] = outcome.revision
            null
        }
        is ActionResult.DispatchedUnverified -> {
            content["status"] = "dispatched_unverified"
            content["detail"] = outcome.detail
            null
        }
        is ActionResult.Rejected -> {
            content["status"] = "rejected"
            content["detail"] = outcome.detail
            outcome.currentWindowId?.let { content["currentWindowId"] = it }
            content["nextStep"] = when (outcome.code) {
                ErrorCode.PAUSED_USER_TAKEOVER -> "用户正在前台操作此应用。不要重试动作，等 session_status 返回 READY 后重新 ui_snapshot。"
                ErrorCode.STALE_TREE -> "用 currentWindowId 重新 ui_snapshot，使用最新 handle 和 treeRevision"
                ErrorCode.ENGINE_UNAVAILABLE -> "停止操作，向用户报告 guest 内核不可用"
                else -> "检查 session_status 和拒绝原因"
            }
            outcome.code
        }
        is ActionResult.UnknownOutcome -> {
            content["status"] = "unknown_outcome"
            content["detail"] = outcome.detail
            content["nextStep"] = "不要重放动作，先调用 session_status 和 ui_snapshot"
            outcome.code
        }
    }
    content["code"] = code?.name
    val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
    if (remaining > 0 && code == null) {
        // A second read may fail after dispatch. Never turn that failure into a safe-to-retry rejection.
        val read = try {
            guest.inspect(InspectRequest(request.lease, request.windowId, maxNodes = 32), minOf(remaining, 1000))
        } catch (_: Exception) { null }
        if (read?.isSuccess == true) {
            val tree = requireNotNull(read.value)
            content["treeRevision"] = tree.treeRevision
            content["readback"] = mapOf("windowId" to tree.windowId, "nodeCount" to tree.nodes.size, "truncated" to tree.truncated)
        }
    }
    return ToolResult(content, code != null, code)
}

internal fun ToolRegistry.registerBrowser(browser: BrowserPort) {
    add("browser_open", "沿 app_open 路径离屏打开容器 Chrome，返回 session。内核或窗口未就绪时停止，不启动系统浏览器。",
        SideEffect.SESSION_CONTROL, mapOf(timeoutField)) { call -> browser.open(call.timeout()).sessionResult() }
    add("browser_navigate", "传 Chrome 的 sessionId、epoch、url。须核实导航后才返回最终 URL。当前导航语义未接入，返回 NOT_READY，不唤起系统浏览器。",
        SideEffect.NAVIGATION, leaseFields + mapOf("url" to string("目标 HTTP 或 HTTPS 地址"), timeoutField),
        leaseFields.keys + "url") { call ->
        val url = call.arguments["url"] as String
        val uri = URI.create(url)
        require(uri.scheme?.lowercase() in setOf("http", "https") && uri.host != null)
        browser.navigate(call.lease(), url, call.timeout()).encode { mapOf("status" to "verified", "url" to it) }
    }
}
