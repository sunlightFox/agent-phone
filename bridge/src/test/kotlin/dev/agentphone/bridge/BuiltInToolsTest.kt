package dev.agentphone.bridge

import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class BuiltInToolsTest {
    private val id = AppId("guest.example")
    private val lease = SessionLease(SessionId("s"), 5)
    private var info = SessionInfo(lease, id, SessionState.READY, "w", 42)
    private var confirmClose = true
    private val sessions = object : OffscreenSessionManager {
        override fun open(request: OpenSessionRequest) = PortResult(info)
        override fun status(lease: SessionLease, timeoutMillis: Long) = PortResult(info)
        override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
            if (confirmClose) info = info.copy(state = SessionState.CLOSED)
            return PortResult(Unit)
        }
    }
    private val node = UiNode("field", "form", UiRole.TEXT_FIELD, "EditText", null, "密码", "password",
        UiBounds(1, 2, 20, 40), true, true, true, null, false, true, setOf(UiActionKind.SET_TEXT), true)
    private val tree = TreeSnapshot(lease.sessionId, lease.epoch, "w", 8, listOf(node), true, "8:1")
    private var performed: UiActionRequest? = null
    private var outcome: ActionResult = ActionResult.Verified("文本已回读", 8)
    private val guest = object : GuestBridge {
        override fun inspect(request: InspectRequest, timeoutMillis: Long) = PortResult(tree)
        override fun waitFor(request: WaitRequest) = PortResult(tree)
        override fun perform(request: UiActionRequest): ActionResult {
            performed = request
            return outcome
        }
    }
    private var installRequest: AppInstallRequest? = null
    private var installResult = InstallOutcome("one", InstallStatus.INSTALLED, id, message = "已登记", nextSteps = listOf("app_open"))
    private val apps = object : AppManagerPort {
        override fun list(timeoutMillis: Long) = PortResult(listOf(
            ContainerApp(id, "示例", "example.app", true, "host_reference", "v2", 2, "READY"),
        ))
        override fun open(appId: AppId?, packageName: String?, timeoutMillis: Long): PortResult<SessionInfo> =
            if (packageName == "example.app") PortResult(info) else PortResult(code = ErrorCode.ENGINE_UNAVAILABLE)
        override fun install(request: AppInstallRequest): InstallOutcome {
            installRequest = request
            return installResult
        }
        override fun installStatus(installId: String, timeoutMillis: Long): PortResult<InstallOutcome> =
            if (installId == installResult.installId) PortResult(installResult) else PortResult(code = ErrorCode.NOT_READY)
        override fun uninstall(appId: AppId, timeoutMillis: Long): PortResult<AppMutationResult> =
            if (appId == id) PortResult(AppMutationResult(id, "uninstalled", "已移除"))
            else PortResult(sourceCode = "IO_FAILURE", message = "无法撤销")
        override fun stop(appId: AppId, timeoutMillis: Long): PortResult<AppMutationResult> =
            if (appId == id) PortResult(AppMutationResult(id, "already_stopped", "未运行"))
            else PortResult(code = ErrorCode.ENGINE_UNAVAILABLE)
    }
    private val registry = ToolRegistry.builtIns(sessions, guest, apps, null, apps)
    private val dispatcher = ToolDispatcher(registry)
    private val ref = mapOf("sessionId" to "s", "epoch" to 5L)
    private val target = ref + mapOf("windowId" to "w", "treeRevision" to 7, "handle" to "field")
    private var sequence = 0
    private fun call(name: String, args: Map<String, Any?> = emptyMap()) =
        dispatcher.call(ToolCall(name, args, "op-${++sequence}"))

    @Test fun listAndSessionAreStructuredAndCloseRequiresReadback() {
        val app = (call("apps_list").content["apps"] as List<*>).single() as Map<*, *>
        assertEquals(id.value, app["appId"])
        assertEquals("v2", app["versionName"])
        assertEquals(2L, app["versionCode"])
        assertEquals("READY", app["state"])
        assertEquals(true, app["ready"])
        assertEquals(true, app["installReady"])
        assertEquals(null, app["sessionState"])
        assertEquals(null, app["sessionProcessAlive"])
        val opened = call("app_open", mapOf("packageName" to "example.app"))
        assertEquals(ref + mapOf("appId" to id.value, "state" to "READY", "windowId" to "w", "displayId" to 42,
            "tier" to "tier4_container", "mode" to "container",
            "processAlive" to true, "processEvidence" to "guest_window_status"),
            opened.content["session"])
        assertEquals(opened, call("session_status", ref))
        assertEquals("INVALID_PARAMS", call("app_open", mapOf("packageName" to "example.app", "appId" to id.value)).content["code"])
        val failed = call("app_open", mapOf("appId" to id.value))
        assertTrue(failed.isError)
        assertFalse("session" in failed.content)
        assertEquals("ENGINE_UNAVAILABLE", failed.content["code"])
        confirmClose = false
        assertEquals(ErrorCode.UNKNOWN_OUTCOME, call("session_close", ref).code)
        confirmClose = true
        val closed = call("session_close", ref)
        assertEquals(true, closed.content["closed"])
        assertEquals("CLOSED", (closed.content["session"] as Map<*, *>)["state"])
    }

    @Test fun snapshotAndWaitReturnCompleteNodesAndRedactPasswords() {
        val result = call("ui_snapshot", ref)
        assertEquals(result, call("ui_inspect", ref))
        val snapshot = result.content["snapshot"] as Map<*, *>
        assertEquals(snapshot, call("ui_wait", ref + ("role" to "TEXT_FIELD")).content["snapshot"])
        assertEquals("s", snapshot["sessionId"])
        assertEquals(5L, snapshot["epoch"])
        assertEquals("w", snapshot["windowId"])
        assertEquals(8L, snapshot["treeRevision"])
        assertEquals(true, snapshot["truncated"])
        assertEquals("8:1", snapshot["continuationCursor"])
        val encoded = (snapshot["nodes"] as List<*>).single() as Map<*, *>
        assertEquals(mapOf(
            "handle" to "field", "parentHandle" to "form", "role" to "TEXT_FIELD", "className" to "EditText",
            "text" to null, "contentDescription" to "密码", "resourceId" to "password", "password" to true,
            "bounds" to mapOf("left" to 1, "top" to 2, "right" to 20, "bottom" to 40),
            "visible" to true, "enabled" to true, "editable" to true, "checked" to null, "selected" to false,
            "focused" to true, "availableActions" to listOf("SET_TEXT"),
        ), encoded)
    }

    @Test fun actionsExposeEvidenceAndStaleOrUncertainOutcomes() {
        val verified = call("ui_scroll", target + ("direction" to "backward"))
        assertEquals(UiAction.Scroll(false), performed?.action)
        assertEquals("verified", verified.content["status"])
        assertEquals("文本已回读", verified.content["evidence"])
        assertEquals(8L, verified.content["treeRevision"])
        assertEquals(1, (verified.content["readback"] as Map<*, *>)["nodeCount"])
        outcome = ActionResult.Rejected(ErrorCode.STALE_TREE, "句柄已过期")
        val stale = call("ui_click", target)
        assertTrue(stale.isError)
        assertEquals("STALE_TREE", stale.content["code"])
        assertEquals("rejected", stale.content["status"])
        assertTrue((stale.content["nextStep"] as String).contains("ui_snapshot"))
        outcome = ActionResult.DispatchedUnverified("不可读回")
        assertEquals("dispatched_unverified", call("ui_input", target + ("text" to "输入")).content["status"])
        outcome = ActionResult.UnknownOutcome("超时")
        val unknown = call("ui_back", target - "handle")
        assertEquals("unknown_outcome", unknown.content["status"])
        assertEquals("UNKNOWN_OUTCOME", unknown.content["code"])
    }

    @Test fun pausedTakeoverStatusAndActionExplainToWaitWithoutRetrying() {
        info = info.copy(state = SessionState.PAUSED_USER_TAKEOVER)
        val status = call("session_status", ref)
        assertEquals("PAUSED_USER_TAKEOVER", (status.content["session"] as Map<*, *>) ["state"])
        assertTrue((status.content["nextStep"] as String).contains("session_status"))
        outcome = ActionResult.Rejected(ErrorCode.PAUSED_USER_TAKEOVER, "用户正在使用")
        val action = call("ui_click", target)
        assertTrue(action.isError)
        assertEquals("PAUSED_USER_TAKEOVER", action.content["code"])
        val nextStep = action.content["nextStep"] as String
        assertTrue(nextStep.contains("不要重试"))
        assertTrue(nextStep.contains("READY"))
    }

    @Test fun installSchemaAndDispatchCheckArraysAndPropagateFailures() {
        val schema = registry.list().single { it.name == "app_install" }.inputSchema.toJson()
        assertTrue(schema.contains("\"items\":{\"type\":\"string\""))
        assertTrue(schema.contains("\"enum\":[\"auto\",\"host_reference\""))
        assertTrue(schema.contains("\"description\""))
        val args = mapOf("source" to "apk_path", "apkPaths" to listOf("base.apk", "split.apk"), "timeoutMillis" to 90_000)
        assertEquals("INVALID_PARAMS", call("app_install", args + ("apkPaths" to listOf(1))).content["code"])
        assertEquals("INVALID_PARAMS", call("app_install", args + ("source" to "invalid")).content["code"])
        assertNull(installRequest)
        val result = call("app_install", args)
        assertEquals(AppInstallRequest(null, null, InstallSource.APK_PATH, listOf("base.apk", "split.apk"), 60_000), installRequest)
        assertEquals("installed", result.content["status"])
        assertEquals(id.value, result.content["appId"])
        assertEquals(listOf("app_open"), result.content["nextSteps"])
        assertEquals(result, call("app_install_status", mapOf("installId" to "one")))
        assertEquals(ErrorCode.NOT_READY, call("app_install_status", mapOf("installId" to "missing")).code)
        installResult = InstallOutcome("two", InstallStatus.FAILED, code = "ENGINE_UNAVAILABLE", message = "内核不可用")
        val failed = call("app_install", mapOf("packageName" to "example.app"))
        assertTrue(failed.isError)
        assertEquals("failed", failed.content["status"])
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, failed.code)
        assertEquals(failed, call("app_install_status", mapOf("installId" to "two")))
        val valid = mapOf("appId" to id.value)
        val invalid = mapOf("appId" to "unknown")
        assertEquals("uninstalled", call("app_uninstall", valid).content["status"])
        assertEquals("already_stopped", call("app_stop", valid).content["status"])
        assertEquals("IO_FAILURE", call("app_uninstall", invalid).content["code"])
        assertEquals(ErrorCode.ENGINE_UNAVAILABLE, call("app_stop", invalid).code)
    }

    @Test fun installOpenSnapshotActionReadbackAndCloseEndToEnd() {
        val installed = call("app_install", mapOf("appName" to "小红书"))
        assertEquals("installed", installed.content["status"])
        val installId = installed.content["installId"]
        assertEquals("installed", call("app_install_status", mapOf("installId" to installId)).content["status"])
        val opened = call("app_open", mapOf("packageName" to "example.app"))
        assertEquals("READY", (opened.content["session"] as Map<*, *>) ["state"])
        val snapshot = call("ui_snapshot", ref).content["snapshot"] as Map<*, *>
        assertEquals("w", snapshot["windowId"])
        val click = call("ui_click", target)
        assertEquals("verified", click.content["status"])
        val input = call("ui_input", target + ("text" to "小红书"))
        assertEquals("verified", input.content["status"])
        assertEquals(true, call("session_close", ref).content["closed"])
        assertEquals("CLOSED", (call("session_status", ref).content["session"] as Map<*, *>) ["state"])
    }

    @Test fun needsUiActionCarriesNextStepsAndEngineUnavailableFailsClosed() {
        installResult = InstallOutcome("needs", InstallStatus.NEEDS_UI_ACTION, code = "ENGINE_UNAVAILABLE",
            message = "guest engine unavailable", nextSteps = listOf("start_guest_kernel", "retry_app_install"), targetAppId = id)
        val result = call("app_install", mapOf("appName" to "小红书"))
        assertTrue(result.isError)
        assertEquals("needs_ui_action", result.content["status"])
        assertEquals(listOf("start_guest_kernel", "retry_app_install"), result.content["nextSteps"])
        assertEquals("ENGINE_UNAVAILABLE", result.content["code"])
        val open = call("app_open", mapOf("appId" to id.value))
        assertEquals("ENGINE_UNAVAILABLE", open.content["code"])
        assertFalse(open.content.containsKey("session"))
    }
}
