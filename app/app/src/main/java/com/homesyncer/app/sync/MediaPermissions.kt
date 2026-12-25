package com.homesyncer.app.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object MediaPermissions {
    fun requiredPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasFullAccess(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 33 -> {
            granted(context, Manifest.permission.READ_MEDIA_IMAGES) &&
                granted(context, Manifest.permission.READ_MEDIA_VIDEO) &&
                granted(context, Manifest.permission.READ_MEDIA_AUDIO)
        }
        else -> granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasAnyAccess(context: Context): Boolean =
        canRead(context, "photo") || canRead(context, "video") || canRead(context, "audio")

    fun canRead(context: Context, mediaType: String): Boolean = when {
        Build.VERSION.SDK_INT >= 33 -> when (mediaType) {
            "photo" -> granted(context, Manifest.permission.READ_MEDIA_IMAGES) ||
                (Build.VERSION.SDK_INT >= 34 &&
                    granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
            "video" -> granted(context, Manifest.permission.READ_MEDIA_VIDEO) ||
                (Build.VERSION.SDK_INT >= 34 &&
                    granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
            "audio" -> granted(context, Manifest.permission.READ_MEDIA_AUDIO)
            else -> false
        }
        else -> granted(context, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
