package com.homesyncer.app.sync

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import com.homesyncer.app.network.RemoteActionDto
import com.homesyncer.app.ui.RemoteActionActivity
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object RemoteActionNotifications {
    private const val CHANNEL_ID = "remote-actions"
    private const val EXTRA_SERVER_URL = "com.homesyncer.app.remote_action.SERVER_URL"
    private const val EXTRA_DEVICE_ID = "com.homesyncer.app.remote_action.DEVICE_ID"
    private const val EXTRA_ACTION = "com.homesyncer.app.remote_action.ACTION"
    private val actionJson = Json { ignoreUnknownKeys = true }

    fun hasPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(CHANNEL_ID)
        return manager.areNotificationsEnabled() &&
            (channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE)
    }

    fun post(context: Context, serverUrl: String, deviceId: Long, action: RemoteActionDto) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Remote actions",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Review actions requested from the Home Syncer PC"
                }
            )
        }

        val requestCode = (serverUrl + "#" + action.id).hashCode()
        val notificationId = requestCode and Int.MAX_VALUE
        val tapIntent = Intent(context, RemoteActionActivity::class.java).apply {
            data = Uri.Builder()
                .scheme("homesyncer")
                .authority("remote-action")
                .appendPath(serverUrl)
                .appendPath(action.id.toString())
                .build()
            putExtra(EXTRA_SERVER_URL, serverUrl)
            putExtra(EXTRA_DEVICE_ID, deviceId)
            putExtra(EXTRA_ACTION, actionJson.encodeToString(action))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            requestCode,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Home Syncer action")
            .setContentText("Tap to review on this phone")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId, notification)
    }

    internal fun readNotificationIntent(intent: Intent): NotificationAction? {
        val serverUrl = intent.getStringExtra(EXTRA_SERVER_URL) ?: return null
        val deviceId = intent.getLongExtra(EXTRA_DEVICE_ID, -1)
        if (deviceId <= 0) return null
        val rawAction = intent.getStringExtra(EXTRA_ACTION) ?: return null
        val action = runCatching { actionJson.decodeFromString<RemoteActionDto>(rawAction) }
            .getOrNull() ?: return null
        if (action.deviceId != deviceId || action.status != "pending") return null
        if (action.type !in setOf("open_url", "launch_app", "share_text", "compose_message", "open_file")) {
            return null
        }
        return NotificationAction(serverUrl, deviceId, action)
    }
}

data class NotificationAction(
    val serverUrl: String,
    val deviceId: Long,
    val action: RemoteActionDto
)
