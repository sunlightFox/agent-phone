package dev.agentphone.offscreen

import dev.agentphone.bridge.*
import dev.agentphone.contracts.AppId
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OffscreenRouteTest {
    @Test fun configParseExactPkgAndRejectsDupAndMalformed() {
        val parsed = OffscreenConfig.parse(
            """
            com.example.app 42 7 session-1 app-one
            com.other 42 8 session-2 app-two
            com.example.app 43 9 session-3 app-one
            bad line
            com.zero 0 1 s app-zero
            com.neg 44 0 s app-neg
            """.trimIndent()
        )
        assertEquals(setOf("com.example.app"), parsed.keys)
        assertEquals(42, parsed.getValue("com.example.app").displayId)
        assertEquals("session-1", parsed.getValue("com.example.app").sessionId)
    }

    @Test fun configClearByAppIdKeepsOtherGuests() {
        val dir = Files.createTempDirectory("offscreen-config").toFile()
        try {
            File(dir, OffscreenConfig.FILE_NAME).writeText(
                "com.a 42 1 s1 app-a\ncom.b 43 2 s2 app-b\n")
            assertTrue(OffscreenConfig.clearByAppId(dir, "app-a"))
            assertEquals(setOf("com.b"), OffscreenConfig.read(dir).keys)
            assertTrue(OffscreenConfig.clearByAppId(dir, "app-b"))
            assertFalse(File(dir, OffscreenConfig.FILE_NAME).exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun windowInfoRoundTrips() {
        val lease = SessionLease(SessionId("s-9"), 3)
        val info = GuestWindowInfo(
            GuestWindowDeclaration(AppId("app"), lease, 42, "win", "proc:123"),
            appliedDisplayId = 42, decorDisplayId = 0, attached = true,
            activityClass = "sample.MainActivity", decorWidth = 1080, decorHeight = 2400,
            treeNodeCount = 18, visibleChainNodeCount = 12, contentPresent = true, contentNodeCount = 10,
        )
        assertEquals(info, GuestWireCodec.decodeWindowInfo(GuestWireCodec.encodeWindowInfo(info)))
        assertNull(GuestWireCodec.decodeWindowInfo(GuestWireCodec.encodeWindowInfo(null)))
    }

    @Test fun managerRejectsControlWithoutAReadySessionLease() {
        val lease = SessionLease(SessionId("s-1"), 1)
        val tree = TreeSnapshot(lease.sessionId, 1, "win", 5, emptyList(), false, null)
        val channel = object : GuestUiChannel {
            override fun declareWindow(declaration: GuestWindowDeclaration) = PortResult(Unit)
            override fun windowGone(lease: SessionLease, windowId: String, processId: String) = PortResult(Unit)
            override fun revoke(lease: SessionLease, timeoutMillis: Long) = PortResult(Unit)
            override fun setDeathListener(listener: GuestUiChannelDeathListener?) {}
            override fun inspect(request: InspectRequest, timeoutMillis: Long) = PortResult(tree)
            override fun waitFor(request: WaitRequest) = PortResult(tree)
            override fun perform(request: UiActionRequest) = ActionResult.Verified("ok", 6)
        }
        val manager = AndroidOffscreenSessionManager(
            factory = DisplayBackendFactory { error("unused") },
            launcher = GuestLauncher { _, _, _ -> PortResult(Unit) },
            windowProbe = object : TargetWindowProbe {
                override fun awaitTargetWindow(appId: AppId, lease: SessionLease, expectedDisplay: Int, timeoutMillis: Long) = null
                override fun blockInput(lease: SessionLease) {}
                override fun detachBridge(lease: SessionLease) {}
                override fun closeTargetWindow(lease: SessionLease) {}
            },
        )
        assertEquals(ErrorCode.SESSION_EXPIRED,
            manager.inspect(InspectRequest(lease), 100).code)
        manager.attachGuestUiChannel(channel)
        assertEquals(ErrorCode.SESSION_EXPIRED, manager.inspect(InspectRequest(lease), 100).code)
        assertEquals(ErrorCode.SESSION_EXPIRED, manager.waitFor(WaitRequest(lease, NodePredicate(text = "x"), 100)).code)
        assertEquals(ErrorCode.SESSION_EXPIRED,
            (manager.perform(UiActionRequest(lease, "win", 5, "h", "op", UiAction.Click, 100)) as ActionResult.Rejected).code)
    }
}
