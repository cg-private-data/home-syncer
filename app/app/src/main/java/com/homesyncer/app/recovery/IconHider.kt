package com.homesyncer.app.recovery

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * Hides and restores the launcher icon by toggling the [com.homesyncer.app.MainActivity]
 * activity-alias. The preference is the source of truth so receivers running in a fresh
 * process still know whether the icon was hidden.
 */
object IconHider {
    const val RECOVERY_CODE = "*#*#4357#*#*"
    const val SECRET_HOST = "4357"

    private const val PREFS = "home_syncer_prefs"
    private const val KEY_HIDDEN = "icon_hidden"
    private const val ALIAS_CLASS = "com.homesyncer.app.LauncherAlias"
    private const val TAG = "HomeSyncerRecovery"

    fun isHidden(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDDEN, false)

    /** Returns true when the launcher alias was changed to [hidden]. */
    fun setHidden(context: Context, hidden: Boolean): Boolean {
        val app = context.applicationContext
        if (!applyAliasState(app, hidden)) return false
        prefs(app).edit().putBoolean(KEY_HIDDEN, hidden).apply()
        return true
    }

    fun restore(context: Context): Boolean = setHidden(context, false)

    /** Re-applies the stored preference to the package manager (e.g. after reinstall). */
    fun sync(context: Context) {
        applyAliasState(context.applicationContext, isHidden(context))
    }

    private fun applyAliasState(context: Context, hidden: Boolean): Boolean {
        val component = ComponentName(context.packageName, ALIAS_CLASS)
        val pm = context.packageManager
        val newState = if (hidden) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        return try {
            pm.setComponentEnabledSetting(
                component,
                newState,
                PackageManager.DONT_KILL_APP
            )
            true
        } catch (e: Exception) {
            // Some managed profiles can reject component changes. Keep the preference
            // untouched so the UI shows the real icon state.
            Log.w(TAG, "icon_toggle_failed hidden=$hidden message=${e.message}")
            false
        }
    }

    fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
