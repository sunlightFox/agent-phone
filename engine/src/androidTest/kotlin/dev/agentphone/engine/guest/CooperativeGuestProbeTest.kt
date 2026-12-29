package dev.agentphone.engine.guest

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.agentphone.contracts.AppId
import dev.agentphone.engine.api.ApkArtifact
import dev.agentphone.engine.api.DisplayLease
import dev.agentphone.engine.api.ApkRole
import dev.agentphone.engine.api.InstallErrorCode
import dev.agentphone.engine.api.InstalledPackage
import dev.agentphone.engine.api.OpenMode
import dev.agentphone.engine.api.OpenResult
import dev.agentphone.engine.api.PackageIdentity
import dev.agentphone.engine.api.PackageSource
import dev.agentphone.engine.blackbox.NewBlackboxKernel
import dev.agentphone.engine.blackbox.ReflectiveBlackBoxBridge
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cooperative guest plumbing probe only. It makes no third-party app kernel claim. */
class CooperativeGuestProbeTest {
    @Test
    fun manualLaunchShowsGuestTreeAndButtonWritesThenReadsData() {
        val instrumentation = requireNotNull(ProbeInstrumentation.current)
        val context = instrumentation.targetContext
        val apkPath = instrumentationApkPath(instrumentation)
        val appId = AppId("manual-probe")
        val installed = installed(appId, apkPath)
        val kernel = CooperativeGuestKernel(context, { ENTRY_CLASS })
        assertTrue(kernel.register(installed) is dev.agentphone.engine.api.EngineResult.Completed)
        assertTrue(kernel.open(installed, OpenMode.MANUAL_FOREGROUND) is OpenResult.Accepted)
        val activity = awaitActivity(appId)
        instrumentation.runOnMainSync {
            assertEquals(TITLE, findText(activity.window.decorView, TITLE)?.text?.toString())
            clickAndAssertOnMain(activity)
        }
        kernel.close(appId)
    }

    @Test
    fun offscreenLaunchUsesPrivateDisplayAndGuestTreeRemainsInteractive() {
        val instrumentation = requireNotNull(ProbeInstrumentation.current)
        val context = instrumentation.targetContext
        val apkPath = instrumentationApkPath(instrumentation)
        val appId = AppId("offscreen-probe")
        val installed = installed(appId, apkPath)
        val consumerThread = HandlerThread("guest-probe-consumer").apply { start() }
        val reader = ImageReader.newInstance(640, 960, PixelFormat.RGBA_8888, 2)
        val firstFrame = CountDownLatch(1)
        var display: android.hardware.display.VirtualDisplay? = null
        val kernel = CooperativeGuestKernel(context, { ENTRY_CLASS })
        try {
            reader.setOnImageAvailableListener({ source -> source.acquireLatestImage()?.use { firstFrame.countDown() } }, Handler(consumerThread.looper))
            display = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
                "cooperative-guest-probe", 640, 960, 320, reader.surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            )
            assertNotNull("private VirtualDisplay was not created", display)
            val displayId = requireNotNull(display).display.displayId
            assertNotEquals(Display.DEFAULT_DISPLAY, displayId)
            assertTrue(kernel.register(installed) is dev.agentphone.engine.api.EngineResult.Completed)
            assertTrue(kernel.open(installed, OpenMode.AGENT_OFFSCREEN, DisplayLease(appId, installed.generation, displayId, 1)) is OpenResult.Accepted)
            assertTrue("display produced no consumed frame", firstFrame.await(10, TimeUnit.SECONDS))
            val activity = awaitActivity(appId)
            instrumentation.runOnMainSync {
                assertEquals(displayId, activity.window.decorView.display?.displayId)
                assertEquals(TITLE, findText(activity.window.decorView, TITLE)?.text?.toString())
                clickAndAssertOnMain(activity)
            }
        } finally {
            kernel.close(appId)
            val closeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (ProxyGuestActivity.activityFor(appId) != null && System.nanoTime() < closeDeadline) Thread.sleep(25)
            display?.release()
            reader.close()
            consumerThread.quitSafely()
        }
    }

    @Test
    fun unavailableNewBlackboxBridgeOpenFailsWithoutStartingActivity() {
        val instrumentation = requireNotNull(ProbeInstrumentation.current)
        val appId = AppId("blackbox-fail-closed")
        val installed = installed(appId, instrumentationApkPath(instrumentation))
        val kernel = NewBlackboxKernel(ReflectiveBlackBoxBridge())
        val result = kernel.open(installed, OpenMode.MANUAL_FOREGROUND) as OpenResult.Failed
        assertEquals(InstallErrorCode.ENGINE_UNAVAILABLE, result.code)
        assertEquals(null, ProxyGuestActivity.activityFor(appId))
    }

    // TODO(Bcore): Enable a real guest launch and tree readback after the audited bridge is connected.

    @Test
    fun offscreenWithoutDisplayFailsAndDoesNotLaunchActivity() {
        val instrumentation = requireNotNull(ProbeInstrumentation.current)
        val context = instrumentation.targetContext
        val apkPath = instrumentationApkPath(instrumentation)
        val appId = AppId("fail-closed-probe")
        val installed = installed(appId, apkPath)
        val kernel = CooperativeGuestKernel(context, { ENTRY_CLASS })
        assertTrue(kernel.register(installed) is dev.agentphone.engine.api.EngineResult.Completed)
        val result = kernel.open(installed, OpenMode.AGENT_OFFSCREEN) as OpenResult.Failed
        assertEquals(InstallErrorCode.UNSUPPORTED_MODE, result.code)
        assertEquals(null, ProxyGuestActivity.activityFor(appId))
    }

    private fun installed(appId: AppId, apkPath: String): InstalledPackage {
        val context = requireNotNull(ProbeInstrumentation.current).targetContext
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val appInfo = requireNotNull(info.applicationInfo)
        val cert = "0".repeat(64)
        return InstalledPackage(
            appId,
            PackageIdentity("dev.agentphone.engine.guestprobe", 1, "probe", setOf(cert)),
            ApkArtifact(ApkRole.BASE, null, apkPath, File(apkPath).length()),
            emptyList(), PackageSource.IMPORTED_FILES, 1, 1, "guest-probe-data",
        ).also {
            File(appInfo.dataDir, "data-spaces/${appId.value}/${it.dataSpaceId}").mkdirs()
        }
    }

    private fun instrumentationApkPath(instrumentation: ProbeInstrumentation): String =
        requireNotNull(
            instrumentation.context.packageManager.getPackageInfo(instrumentation.context.packageName, 0).applicationInfo,
        ).sourceDir

    private fun awaitActivity(appId: AppId): ProxyGuestActivity {
        repeat(100) {
            ProxyGuestActivity.activityFor(appId)?.let { return it }
            Thread.sleep(50)
        }
        throw AssertionError("Proxy guest Activity did not launch")
    }

    private fun clickAndAssertOnMain(activity: ProxyGuestActivity) {
        val edit = findView(activity.window.decorView, EditText::class.java) { it.hint == "Probe input" }
        val button = findView(activity.window.decorView, Button::class.java) { it.text == "Probe action" }
        val count = findView(activity.window.decorView, TextView::class.java) { it.text.toString().startsWith("Count ") }
        assertNotNull(edit)
        assertNotNull(button)
        assertNotNull(count)
        val before = count!!.text.toString()
        button!!.performClick()
        val updated = findView(activity.window.decorView, TextView::class.java) { it.text.toString().startsWith("Count ") }
        assertTrue("button click did not update count", updated!!.text.toString() != before)
        assertTrue("button did not write and read a random data value", !edit!!.text.isNullOrEmpty())
    }

    private fun findText(view: View, text: String): TextView? =
        findView(view, TextView::class.java) { it.text == text }

    private fun <T : View> findView(view: View, type: Class<T>, predicate: (T) -> Boolean): T? {
        if (type.isInstance(view)) {
            type.cast(view)?.takeIf(predicate)?.let { return it }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findView(view.getChildAt(index), type, predicate)?.let { return it }
            }
        }
        return null
    }

    companion object {
        private const val ENTRY_CLASS = "dev.agentphone.engine.guest.ProbeGuestEntry"
        private const val TITLE = "COOPERATIVE_GUEST_PROBE_TITLE"
    }
}

/** Loaded from the instrumentation APK through DexClassLoader in the target process. */
class ProbeGuestEntry : CooperativeGuestEntry {
    override fun createView(activity: android.app.Activity, dataDir: File): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(activity).apply { text = "COOPERATIVE_GUEST_PROBE_TITLE" }, ViewGroup.LayoutParams(-1, -2))
            val edit = EditText(activity).apply { hint = "Probe input"; contentDescription = "Probe input" }
            addView(edit, ViewGroup.LayoutParams(-1, -2))
            val count = TextView(activity).apply { text = "Count 0" }
            val button = Button(activity).apply {
                text = "Probe action"
                setOnClickListener {
                    val value = "guest-${UUID.randomUUID()}"
                    val target = File(dataDir, "probe-value.txt")
                    target.writeText(value)
                    val readBack = target.readText()
                    val next = count.text.toString().substringAfter(' ').toInt() + 1
                    count.text = "Count $next"
                    edit.setText(readBack)
                }
            }
            addView(button, ViewGroup.LayoutParams(-1, -2))
            addView(count, ViewGroup.LayoutParams(-1, -2))
        }
        return root
    }
}
