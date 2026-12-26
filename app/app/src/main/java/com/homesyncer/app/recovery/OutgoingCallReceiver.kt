package com.homesyncer.app.recovery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.homesyncer.app.MainActivity
import com.homesyncer.app.sync.SyncScheduler

/**
 * Secondary recovery path for dialers that broadcast NEW_OUTGOING_CALL instead
 * of (or in addition to) Telephony.SECRET_CODE. On modern Android this broadcast
 * is restricted to the system dialer, so [SecretCodeReceiver] is the primary path.
 */
class OutgoingCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_NEW_OUTGOING_CALL) return
        val raw = intent.getStringExtra(Intent.EXTRA_PHONE_NUMBER)
        Log.i(TAG, "outgoing_call_seen")
        if (!isRecoveryCode(raw)) return
        // Swallow the code so the dialer does not try to place a real call.
        resultData = null
        val restored = IconHider.restore(context)
        SyncScheduler.enqueueImmediate(context)
        if (restored) {
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            try {
                context.startActivity(launch)
            } catch (e: Exception) {
                Log.w(TAG, "outgoing_call_launch_failed message=${e.message}")
            }
        }
        Log.i(TAG, "outgoing_call_restore restored=$restored")
    }

    companion object {
        private const val TAG = "HomeSyncerRecovery"

        /** Matches the code with stray spaces/hyphens, or dialers that strip its `*#*#` prefix. */
        fun isRecoveryCode(raw: String?): Boolean {
            val cleaned = raw.orEmpty().replace(" ", "").replace("-", "")
            return cleaned == IconHider.RECOVERY_CODE ||
                cleaned == "4357#*#*" ||
                cleaned.endsWith("#4357#*#*")
        }
    }
}
