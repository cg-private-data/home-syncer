package com.homesyncer.app.recovery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.homesyncer.app.sync.SyncScheduler

/**
 * Restores the hidden launcher icon when the user dials `*#*#4357#*#*` in the
 * phone app. Android broadcasts this as a secret code intent (host "4357").
 */
class SecretCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val data = intent.data
        val host = data?.host ?: data?.schemeSpecificPart
        Log.i(TAG, "secret_code_received action=$action host=$host")
        val matches = action == SECRET_CODE_ACTION &&
            (host == IconHider.SECRET_HOST || host?.endsWith("4357") == true)
        if (!matches) return
        val restored = IconHider.restore(context)
        SyncScheduler.enqueueImmediate(context)
        Toast.makeText(
            context,
            if (restored) {
                "Home Syncer icon restored"
            } else {
                "Couldn't restore Home Syncer icon"
            },
            Toast.LENGTH_LONG
        ).show()
        Log.i(TAG, "secret_code_restore restored=$restored")
    }

    companion object {
        private const val TAG = "HomeSyncerRecovery"
        private const val SECRET_CODE_ACTION = "android.provider.Telephony.SECRET_CODE"
    }
}
