package dev.agentphone.app

import android.app.Application
import android.content.Context
import android.util.Log
import top.niunaijun.blackbox.BcoreRuntime

/** Process entry point. Bcore setup is best effort and must never take down the host app. */
class AgentPhoneApplication : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        try {
            BcoreRuntime.attach(this, base)
        } catch (error: Throwable) {
            Log.e(TAG, "Bcore attach failed, continuing host startup", error)
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            BcoreRuntime.create(this)
        } catch (error: Throwable) {
            Log.e(TAG, "Bcore create failed, continuing host startup", error)
        }
    }

    private companion object {
        const val TAG = "AgentPhoneApplication"
    }
}
