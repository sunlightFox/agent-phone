package dev.agentphone.engine.guest

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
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
        synchronized(activeActivities) { activeActivities[appId] = WeakReference(this) }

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
        } catch (failure: Exception) {
            showError("GUEST_LOAD_FAILED", failure.message ?: failure.javaClass.simpleName)
        } catch (failure: LinkageError) {
            showError("GUEST_LINK_FAILED", failure.message ?: failure.javaClass.simpleName)
        }
    }

    override fun onDestroy() {
        registeredAppId?.let { appId ->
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
        internal const val EXTRA_APP_ID = "dev.agentphone.engine.guest.APP_ID"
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
