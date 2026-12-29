package dev.agentphone.bridge

import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test

class BridgeTest {
    private fun schema(vararg pairs: Pair<String, JsonSchema>) = JsonSchema(JsonType.OBJECT, pairs.toMap(), pairs.map { it.first }.toSet())
    @Test fun registryFiltersCapabilitiesAndRejectsDuplicates() {
        val tools = ToolRegistry.builtIns(null, null, null, null)
        assertTrue(tools.list().isEmpty())
        val catalogOnly = ToolRegistry.builtIns(null, null, object : AppCatalogPort { override fun listApps(timeoutMillis: Long) = PortResult(listOf(AppId("one"))) }, null)
        assertEquals(listOf("apps_list"), catalogOnly.list().map { it.name })
        val d = ToolDescriptor("x", ContractVersion("1"), "x", schema(), SideEffect.READ_ONLY)
        tools.register(d, ToolHandler { ToolResult(emptyMap()) })
        try { tools.register(d, ToolHandler { ToolResult(emptyMap()) }); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun dispatcherValidatesUnknownMissingAndTypes() {
        val r = ToolRegistry(); r.register(ToolDescriptor("echo", ContractVersion("1"), "echo", schema("value" to JsonSchema(JsonType.STRING)), SideEffect.READ_ONLY), ToolHandler { ToolResult(it.arguments) })
        val d = ToolDispatcher(r)
        assertTrue(d.call(ToolCall("missing", emptyMap())).isError)
        assertTrue(d.call(ToolCall("echo", emptyMap())).isError)
        assertTrue(d.call(ToolCall("echo", mapOf("value" to 2))).isError)
        assertTrue(d.call(ToolCall("echo", mapOf("value" to "a", "oops" to 1))).isError)
    }
    @Test fun idempotencyCachesUnknownOutcomeWithoutReplay() {
        var calls = 0
        val r = ToolRegistry(); r.register(ToolDescriptor("write", ContractVersion("1"), "write", schema("value" to JsonSchema(JsonType.STRING)), SideEffect.UI_WRITE), ToolHandler { calls++; ToolResult(mapOf("outcome" to "unknown"), true, ErrorCode.UNKNOWN_OUTCOME) })
        val d = ToolDispatcher(r)
        val call = ToolCall("write", mapOf("value" to "x"), "stable")
        assertEquals(d.call(call), d.call(call)); assertEquals(1, calls)
    }
    @Test fun sessionEnvelopeOperationIdRunsAndDeduplicates() {
        var calls = 0
        val sessions = object : OffscreenSessionManager {
            override fun open(request: OpenSessionRequest): PortResult<SessionInfo> { calls++; return PortResult(code = ErrorCode.UNKNOWN_OUTCOME, message = "lost") }
            override fun status(lease: SessionLease, timeoutMillis: Long) = PortResult<SessionInfo>(code = ErrorCode.NOT_READY)
            override fun close(lease: SessionLease, timeoutMillis: Long) = PortResult<Unit>(code = ErrorCode.NOT_READY)
        }
        val dispatcher = ToolDispatcher(ToolRegistry.builtIns(sessions, null, null, null))
        val call = ToolCall("app_open", mapOf("appId" to "sample"), "open-once")
        val first = dispatcher.call(call)
        assertTrue(first.isError); assertEquals(first, dispatcher.call(call)); assertEquals(1, calls)
    }
    @Test fun uiInputRequiresText() {
        val sessions = object : OffscreenSessionManager {
            override fun open(request: OpenSessionRequest) = PortResult<SessionInfo>(code = ErrorCode.NOT_READY)
            override fun status(lease: SessionLease, timeoutMillis: Long) = PortResult<SessionInfo>(code = ErrorCode.NOT_READY)
            override fun close(lease: SessionLease, timeoutMillis: Long) = PortResult<Unit>(code = ErrorCode.NOT_READY)
        }
        val dispatcher = ToolDispatcher(ToolRegistry.builtIns(sessions, object : GuestBridge {
            override fun inspect(request: InspectRequest, timeoutMillis: Long) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun waitFor(request: WaitRequest) = PortResult<TreeSnapshot>(code = ErrorCode.NOT_READY)
            override fun perform(request: UiActionRequest) = ActionResult.Rejected(ErrorCode.NOT_READY, "no")
        }, null, null))
        val result = dispatcher.call(ToolCall("ui_input", mapOf("sessionId" to "s", "epoch" to 1, "windowId" to "w", "treeRevision" to 1, "handle" to "h"), "op"))
        assertTrue(result.isError); assertEquals("INVALID_PARAMS", result.content["code"])
    }
    @Test fun staleHandleIsRejectedAndTreeCursorContinues() {
        val lease = SessionLease(SessionId("s"), 1)
        val table = HandleRegistry<Any>(); val target = Any(); table.register("h", target, lease, 3)
        assertSame(target, table.resolve("h", lease, 3)); assertNull(table.resolve("h", lease, 4)); assertNull(table.resolve("h", SessionLease(lease.sessionId, 2), 3))
        fun node(i: Int) = UiNode("$i", null, UiRole.TEXT, null, "$i", null, null, UiBounds(0,0,1,1), true,true,false,null,false,false,emptySet())
        val all = (0..4).map(::node); val p = TreePager.page(all, 0, 2)
        assertTrue(p.truncated); assertEquals("2", p.continuationCursor); assertEquals(listOf("2", "3"), TreePager.resume(all, p.continuationCursor!!, 2).nodes.map { it.handle })
    }
    @Test fun stateMachineRejectsIllegalTransitions() {
        SessionTransitions.requireAllowed(SessionState.STARTING, SessionState.READY)
        try { SessionTransitions.requireAllowed(SessionState.CLOSED, SessionState.READY); fail() } catch (_: IllegalArgumentException) {}
    }
    @Test fun takeoverErrorIsAppendedToPreserveExistingWireOrdinals() {
        assertEquals(ErrorCode.entries.size - 1, ErrorCode.PAUSED_USER_TAKEOVER.ordinal)
    }
    @Test fun passwordValueRejected() {
        try { UiNode("h", null, UiRole.TEXT_FIELD, null, "secret", null, null, UiBounds(0,0,1,1), true,true,true,null,false,false,emptySet(),true); fail() } catch (_: IllegalArgumentException) {}
    }
}
