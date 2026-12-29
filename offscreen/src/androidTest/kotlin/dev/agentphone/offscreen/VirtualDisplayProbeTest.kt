package dev.agentphone.offscreen

import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import dev.agentphone.bridge.ActionResult
import dev.agentphone.bridge.InspectRequest
import dev.agentphone.bridge.SessionId
import dev.agentphone.bridge.SessionLease
import dev.agentphone.bridge.TreeSnapshot
import dev.agentphone.bridge.UiAction
import dev.agentphone.bridge.UiActionRequest
import dev.agentphone.bridge.UiRole
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Device probe for ordinary View semantics. It is intended for device execution and is unrun here. */
class VirtualDisplayProbeTest {
    @Test
    fun privateDisplayLaunchSemanticReadWrite() {
        val instrumentation = requireNotNull(ProbeInstrumentation.current)
        val targetContext = instrumentation.targetContext
        assertTrue(
            targetContext.packageManager.hasSystemFeature(
                PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS,
            ),
        )
        val context = instrumentation.context
        val thread = HandlerThread("probe-consumer").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 2)
        val frame = CountDownLatch(1)
        var display: android.hardware.display.VirtualDisplay? = null
        var activity: ProbeActivity? = null
        try {
            reader.setOnImageAvailableListener({ source ->
                source.acquireLatestImage()?.use { frame.countDown() }
            }, handler)
            val displayManager = context.getSystemService(DisplayManager::class.java)
            display = displayManager.createVirtualDisplay(
                "probe-private",
                640,
                960,
                320,
                reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
            assertNotNull("private VirtualDisplay was not created", display)
            val displayId = requireNotNull(display).display.displayId
            assertNotEquals(Display.DEFAULT_DISPLAY, displayId)
            val intent = Intent(context, ProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(
                intent,
                ActivityOptions.makeBasic().setLaunchDisplayId(displayId).toBundle(),
            )
            assertTrue("display output did not produce a frame", frame.await(10, TimeUnit.SECONDS))
            repeat(100) {
                if (ProbeActivity.instance == null) Thread.sleep(50)
            }
            activity = requireNotNull(ProbeActivity.instance) { "probe Activity did not launch" }
            assertEquals(displayId, activity.window.decorView.display?.displayId)

            val lease = SessionLease(SessionId("instrumentation-probe"), 1)
            val bridge = GuestViewBridge(activity, { lease }, { it == lease }, "probe-window")
            val before = requireNotNull(bridge.inspect(InspectRequest(lease), 3_000).value)
            assertTrue("view tree was empty or incomplete", before.nodes.size >= 4)
            val token = "probe-${UUID.randomUUID()}"
            val field = before.nodes.first { it.role == UiRole.TEXT_FIELD }
            val setText = bridge.perform(
                UiActionRequest(
                    lease, "probe-window", before.treeRevision, field.handle, "input-1",
                    UiAction.SetText(token), 3_000,
                ),
            )
            assertTrue("SetText was not verified: $setText", setText is ActionResult.Verified)

            val beforeClick: TreeSnapshot = requireNotNull(bridge.inspect(InspectRequest(lease), 3_000).value)
            val button = beforeClick.nodes.first { it.text == "Save probe" }
            val click = bridge.perform(
                UiActionRequest(
                    lease, "probe-window", beforeClick.treeRevision, button.handle, "click-1",
                    UiAction.Click, 3_000,
                ),
            )
            assertTrue("Click was not verified: $click", click is ActionResult.Verified)
            val after = requireNotNull(bridge.inspect(InspectRequest(lease), 3_000).value)
            assertTrue("random value was not read back after click", after.nodes.any { it.text == token })
        } finally {
            activity?.runOnUiThread { activity?.finish() }
            display?.release()
            reader.close()
            thread.quitSafely()
        }
    }
}
