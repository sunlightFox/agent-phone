package dev.agentphone.offscreen

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplay.Callback
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.Surface
import android.app.ActivityOptions
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/** Owns a private, non-mirrored display. Frame images are acquired and immediately closed without decoding. */
interface DisplayBackend {
    val displayId: Int
    fun launch(intent: Intent): Boolean
    fun release()
    fun setOnStopped(callback: () -> Unit)
    fun statistics(): FrameStatistics
}
data class FrameStatistics(val consumed: Long, val dropped: Long)

class VirtualDisplayBackend(
    private val context: Context,
    width: Int,
    height: Int,
    densityDpi: Int,
) : DisplayBackend {
    private val consumed = AtomicLong()
    private val dropped = AtomicLong()
    private val released = AtomicBoolean(false)
    private val thread = HandlerThread("agentphone-offscreen-frames").apply { start() }
    private val handler = Handler(thread.looper)
    private val reader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
    private var stopped: (() -> Unit)? = null
    private val display: VirtualDisplay
    override val displayId: Int get() = display.display.displayId

    init {
        require(width > 0 && height > 0 && densityDpi > 0)
        reader.setOnImageAvailableListener({ source ->
            var image = try { source.acquireLatestImage() } catch (_: IllegalStateException) { null }
            if (image != null) {
                // acquireLatestImage discards older queued buffers; never inspect pixel planes.
                consumed.incrementAndGet()
                image.close()
                image = null
            } else dropped.incrementAndGet()
        }, handler)
        display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).createVirtualDisplay(
            "agentphone-private-${System.identityHashCode(this)}", width, height, densityDpi, reader.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
            object : Callback() { override fun onStopped() { if (!released.get()) stopped?.invoke() } }, handler,
        ) ?: run { reader.close(); thread.quitSafely(); throw IllegalStateException("Virtual display creation rejected") }
    }

    override fun launch(intent: Intent): Boolean {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        return try { context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle()); true } catch (_: RuntimeException) { false }
    }
    override fun setOnStopped(callback: () -> Unit) { stopped = callback }
    override fun statistics() = FrameStatistics(consumed.get(), dropped.get())
    override fun release() {
        if (!released.compareAndSet(false, true)) return
        display.setSurface(null)
        display.release()
        reader.setOnImageAvailableListener(null, null)
        reader.close()
        thread.quitSafely()
        stopped = null
    }
}
