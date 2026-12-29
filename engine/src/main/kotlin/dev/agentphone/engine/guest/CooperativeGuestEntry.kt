package dev.agentphone.engine.guest

import android.app.Activity
import android.view.View
import java.io.File

/** Entry point implemented by a cooperative probe APK. This is not a general Android app ABI. */
interface CooperativeGuestEntry {
    fun createView(activity: Activity, dataDir: File): View
}
