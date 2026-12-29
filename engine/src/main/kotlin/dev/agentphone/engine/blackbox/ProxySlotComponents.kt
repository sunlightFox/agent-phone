package dev.agentphone.engine.blackbox

import android.app.Activity
import android.app.Service
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/** Static slot declarations remain inert until an audited backend is connected. */
open class GuestSlotActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}

class GuestSlotActivity0 : GuestSlotActivity()
class GuestSlotActivity1 : GuestSlotActivity()

open class GuestSlotService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
class GuestSlotService0 : GuestSlotService()
class GuestSlotService1 : GuestSlotService()

open class GuestSlotProvider : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
class GuestSlotProvider0 : GuestSlotProvider()
class GuestSlotProvider1 : GuestSlotProvider()

open class GuestSlotReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: android.content.Context?, intent: Intent?) = Unit
}
class GuestSlotReceiver0 : GuestSlotReceiver()
class GuestSlotReceiver1 : GuestSlotReceiver()
