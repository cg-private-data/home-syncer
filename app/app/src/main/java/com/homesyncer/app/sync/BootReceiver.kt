package com.homesyncer.app.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Restores background sync scheduling after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                val app = context.applicationContext
                Log.i(TAG, "reschedule action=${intent.action}")
                SyncScheduler.schedulePeriodic(app)
                SyncScheduler.enqueueImmediate(app, replace = false)
            }
        }
    }

    companion object {
        private const val TAG = "HomeSyncerBoot"
    }
}
