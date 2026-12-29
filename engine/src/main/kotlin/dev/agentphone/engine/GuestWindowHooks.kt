package dev.agentphone.engine

import android.app.Activity
import dev.agentphone.contracts.AppId

/** Process-local only. Guest slots in :guestN need an IPC window/semantic bridge. */
object GuestWindowHooks {
    const val EXTRA_APP_ID = "dev.agentphone.engine.guest.APP_ID"
    const val EXTRA_LEASE_EPOCH = "dev.agentphone.engine.guest.LEASE_EPOCH"
    const val EXTRA_DISPLAY_ID = "dev.agentphone.engine.guest.DISPLAY_ID"

    @Volatile var onGuestResumed: ((AppId, Activity, Int) -> Unit)? = null
    @Volatile var onGuestDestroyed: ((AppId, Activity, Int) -> Unit)? = null
}
