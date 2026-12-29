package dev.agentphone.engine.guest

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.agentphone.engine.GuestWindowHooks
import android.widget.TextView
import dalvik.system.DexClassLoader
import dev.agentphone.contracts.AppId
import java.io.File
import java.lang.ref.WeakReference

/** Test seam for locating the cooperative probe Activity and checking its actual window display. */
class ProxyGuestActivity : Activity() {
    private var registeredAppId: AppId? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appId = runCatching { AppId(requireNotNull(intent.getStringExtra(EXTRA_APP_ID))) }.getOrNull()
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH)
        val entryName = intent.getStringExtra(EXTRA_ENTRY_CLASS)
        val dataPath = intent.getStringExtra(EXTRA_DATA_DIR)
        if (appId == null || apkPath.isNullOrBlank() || entryName.isNullOrBlank() || dataPath.isNullOrBlank()) {
            showError("GUEST_ARGUMENTS_INVALID", "Missing or invalid guest launch arguments")
            return
        }
        registeredAppId = appId

        try {
            val dataDir = File(dataPath)
            if (!dataDir.exists() && !dataDir.mkdirs()) error("Could not create guest data directory")
            val optimizedDir = File(cacheDir, "cooperative-dex/${appId.value}").apply { mkdirs() }
            val loader = DexClassLoader(apkPath, optimizedDir.absolutePath, null, CooperativeGuestEntry::class.java.classLoader)
            // The only reflective operation is instantiating the caller-registered cooperative entry by class name.
            val entryClass = Class.forName(entryName, true, loader)
            require(CooperativeGuestEntry::class.java.isAssignableFrom(entryClass)) {
                "Entry does not implement CooperativeGuestEntry"
            }
            val entry = entryClass.getDeclaredConstructor().newInstance() as CooperativeGuestEntry
            val view = entry.createView(this, dataDir)
            setContentView(view)
            contentLoaded = true
        } catch (failure: Exception) {
            showError("GUEST_LOAD_FAILED", failure.message ?: failure.javaClass.simpleName)
        } catch (failure: LinkageError) {
            showError("GUEST_LINK_FAILED", failure.message ?: failure.javaClass.simpleName)
        }
    }

    private var contentLoaded = false
    private var resumed = false
    private var lastDisplay = -1

    override fun onResume() {
        super.onResume()
        resumed = true
        // On the first resume the decor may still be awaiting attachment.
        window.decorView.post {
            val id = registeredAppId ?: return@post
            if (!resumed || isDestroyed || isFinishing) return@post
            val actual = window.decorView.display?.displayId
            val expected = intent.getIntExtra(EXTRA_DISPLAY_ID, -1)
            val epoch = intent.getLongExtra(EXTRA_LEASE_EPOCH, 0)
            val offscreen = intent.hasExtra(EXTRA_DISPLAY_ID) || intent.hasExtra(EXTRA_LEASE_EPOCH)
            if (!contentLoaded || actual == null ||
                (offscreen && (expected <= 0 || actual != expected || epoch <= 0 ||
                    intent.getLongExtra(EXTRA_GENERATION, 0) <= 0))
            ) {
                Log.e("ProxyGuestActivity", "Guest not ready: $id expected=$expected actual=$actual epoch=$epoch")
                finish()
                return@post
            }
            lastDisplay = actual
            synchronized(activeActivities) { activeActivities[id] = WeakReference(this) }
            GuestWindowHooks.onGuestResumed?.invoke(id, this, actual)
        }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        registeredAppId?.let { appId ->
            GuestWindowHooks.onGuestDestroyed?.invoke(appId, this, lastDisplay)
            synchronized(activeActivities) {
                if (activeActivities[appId]?.get() === this) activeActivities.remove(appId)
            }
        }
        super.onDestroy()
    }

    private fun showError(code: String, detail: String) {
        setContentView(TextView(this).apply {
            text = "[$code] $detail"
            textSize = 18f
            contentDescription = "[$code] $detail"
        })
    }

    companion object {
        internal const val EXTRA_APP_ID = GuestWindowHooks.EXTRA_APP_ID
        internal const val EXTRA_DISPLAY_ID = GuestWindowHooks.EXTRA_DISPLAY_ID
        internal const val EXTRA_LEASE_EPOCH = GuestWindowHooks.EXTRA_LEASE_EPOCH
        internal const val EXTRA_APK_PATH = "dev.agentphone.engine.guest.APK_PATH"
        internal const val EXTRA_ENTRY_CLASS = "dev.agentphone.engine.guest.ENTRY_CLASS"
        internal const val EXTRA_DATA_DIR = "dev.agentphone.engine.guest.DATA_DIR"
        internal const val EXTRA_GENERATION = "dev.agentphone.engine.guest.GENERATION"
        private val mainHandler = Handler(Looper.getMainLooper())
        private val activeActivities = mutableMapOf<AppId, WeakReference<ProxyGuestActivity>>()

        internal fun activityFor(appId: AppId): ProxyGuestActivity? =
            synchronized(activeActivities) { activeActivities[appId]?.get() }

        internal fun finishFor(appId: AppId) {
            val activity = activityFor(appId) ?: return
            mainHandler.post { if (!activity.isFinishing) activity.finish() }
        }

        internal fun activeDisplayIdFor(appId: AppId): Int? = activityFor(appId)?.window?.decorView?.display?.displayId
    }
}
