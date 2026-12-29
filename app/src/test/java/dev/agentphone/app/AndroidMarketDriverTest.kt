package dev.agentphone.app

import dev.agentphone.bridge.*
import dev.agentphone.catalog.BuiltInApps
import org.junit.Assert.*
import org.junit.Test

class AndroidMarketDriverTest {
    private val lease = SessionLease(SessionId.create(), 1)
    private val actions = mutableListOf<UiAction>()
    private var closed = false
    private var duplicate = false
    private val sessions = object : OffscreenSessionManager {
        override fun open(request: OpenSessionRequest): PortResult<SessionInfo> {
            assertEquals(BuiltInApps.QQ_DOWNLOADER.appId, request.appId)
            return PortResult(SessionInfo(lease, request.appId, SessionState.READY, "market", 8))
        }
        override fun status(lease: SessionLease, timeoutMillis: Long): PortResult<SessionInfo> = error("unexpected status")
        override fun close(lease: SessionLease, timeoutMillis: Long): PortResult<Unit> {
            closed = true
            return PortResult(Unit)
        }
    }
    private fun node(text: String, editable: Boolean = false, handle: String = text) =
        UiNode(handle, null, UiRole.TEXT, null, text, null, null, UiBounds(0, 0, 1, 1),
            true, true, editable, null, false, false,
            setOf(if (editable) UiActionKind.SET_TEXT else UiActionKind.CLICK))

    private val guest = object : GuestBridge {
        override fun inspect(request: InspectRequest, timeoutMillis: Long): PortResult<TreeSnapshot> {
            val nodes = when (actions.size) {
                0 -> listOf(node("搜索"))
                1 -> listOf(node("输入", true))
                2 -> listOf(node("小红书", true, "field"), node("小红书")) +
                    if (duplicate) listOf(node("小红书", handle = "another")) else emptyList()
                3 -> listOf(node("小红书"), node("下载"))
                else -> listOf(node("小红书"), node("下载中"))
            }
            return PortResult(TreeSnapshot(lease.sessionId, lease.epoch, "market", actions.size.toLong(), nodes, false, null))
        }
        override fun perform(request: UiActionRequest): ActionResult {
            assertEquals(lease, request.lease)
            assertEquals(actions.size.toLong(), request.treeRevision)
            actions += request.action
            return ActionResult.DispatchedUnverified("requires read-back")
        }
        override fun waitFor(request: WaitRequest): PortResult<TreeSnapshot> = error("unexpected wait")
    }

    @Test fun verifiesEveryStepAndCloses() {
        assertNull(AndroidMarketDriver(sessions, guest).openAndDownload("小红书", "com.xingin.xhs", 5000))
        assertEquals(listOf(UiAction.Click, UiAction.SetText("小红书"), UiAction.Click, UiAction.Click), actions)
        assertTrue(closed)
    }

    @Test fun duplicateRowsStopBeforeClickAndClose() {
        duplicate = true
        val failure = requireNotNull(AndroidMarketDriver(sessions, guest).openAndDownload("小红书", "com.xingin.xhs", 5000))
        assertTrue(failure.needsUser)
        assertTrue(failure.message.contains("查找应用行"))
        assertEquals(2, actions.size)
        assertTrue(closed)
    }
}
