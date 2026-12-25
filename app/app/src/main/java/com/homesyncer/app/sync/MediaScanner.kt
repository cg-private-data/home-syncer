package com.homesyncer.app.sync

import android.content.Context
import android.net.Uri
import android.provider.MediaStore

data class MediaItem(
    val mediaStoreId: Long,
    val path: String,
    val displayName: String,
    val mimeType: String?,
    val size: Long,
    val dateModified: Long
)

object MediaScanner {
    fun collectionUri(mediaType: String): Uri = when (mediaType) {
        "photo" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> throw IllegalArgumentException("unknown media type: $mediaType")
    }

    fun scan(context: Context, mediaType: String): List<MediaItem> {
        val collection = collectionUri(mediaType)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATA
        )
        val items = ArrayList<MediaItem>()
        // Query/read errors are propagated so SyncEngine can log and surface them.
        val cursor = context.contentResolver.query(
            collection,
            projection,
            "${MediaStore.MediaColumns.SIZE} > 0",
            null,
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        )

        cursor?.use { c ->
            val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
            val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
            val dateCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            val mimeCol = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
            val dataCol = c.getColumnIndex(MediaStore.MediaColumns.DATA)
            if (idCol < 0 || sizeCol < 0 || dateCol < 0) return items
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val size = c.getLong(sizeCol)
                if (size <= 0) continue
                val displayName = (if (nameCol >= 0) c.getString(nameCol) else null)
                    ?: "media-$id"
                val data = if (dataCol >= 0) c.getString(dataCol) else null
                val path = if (!data.isNullOrBlank()) data else displayName
                val mimeType = if (mimeCol >= 0) c.getString(mimeCol) else null
                items.add(
                    MediaItem(
                        mediaStoreId = id,
                        path = path,
                        displayName = displayName,
                        mimeType = mimeType,
                        size = size,
                        dateModified = c.getLong(dateCol)
                    )
                )
            }
        }
        return items
    }
}
