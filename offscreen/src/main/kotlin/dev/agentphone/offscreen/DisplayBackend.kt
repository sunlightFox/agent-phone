package dev.agentphone.offscreen

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplay.Callback
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

/** Owns a private, non-mirrored display. Frame images are acquired and immediately closed without decoding. */
interface DisplayBackend {
    val displayId: Int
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
    private val reader = try {
        require(width > 0 && height > 0 && densityDpi > 0)
        ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
    } catch (e: RuntimeException) {
        thread.quitSafely()
        throw e
    }
    @Volatile private var stopped: (() -> Unit)? = null
    private val display: VirtualDisplay
    override val displayId: Int get() = display.display.displayId

    init {
        try {
            reader.setOnImageAvailableListener({ source ->
                val image = try { source.acquireLatestImage() } catch (_: IllegalStateException) { null }
                // Counts empty/failed acquisitions, not FrameTimeline deadline misses.
                if (image == null) dropped.incrementAndGet()
                else image.use { consumed.incrementAndGet() }
            }, handler)
            display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).createVirtualDisplay(
                "agentphone-private-${System.identityHashCode(this)}", width, height, densityDpi, reader.surface,
                // PUBLIC: untrusted private displays reject activity launches on
                // Android 14+ (SecurityException launchDisplayId). Content still
                // renders only to our ImageReader surface, never the physical screen.
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                object : Callback() { override fun onStopped() { if (!released.get()) stopped?.invoke() } }, handler,
            ) ?: throw IllegalStateException("Virtual display creation rejected")
        } catch (e: RuntimeException) {
            reader.close()
            thread.quitSafely()
            throw e
        }
    }

    override fun setOnStopped(callback: () -> Unit) { stopped = callback }
    override fun statistics() = FrameStatistics(consumed.get(), dropped.get())
    override fun release() {
        if (!released.compareAndSet(false, true)) return
        runCatching { display.setSurface(null) }
        runCatching { display.release() }
        runCatching { reader.setOnImageAvailableListener(null, null) }
        reader.close()
        thread.quitSafely()
        stopped = null
    }
}
