package com.codepotro.borno.feature.ime.clipboard

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A screenshot referenced live from MediaStore. Bytes are not copied until
 * the user pins it (then it becomes a [ClipboardEntry]) or taps it (then a
 * transient share-cache copy is made for commitContent).
 */
data class ScreenshotItem(
    val mediaStoreId: Long,
    val uri: Uri,
    val mimeType: String,
    val dateAddedSeconds: Long,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L,
    val bucketDisplayName: String? = null
)

enum class ScreenshotPermissionState {
    /** Full photo access: all screenshots are visible. */
    GRANTED,

    /** Android 14+ partial access: only user-selected photos are visible. */
    PARTIAL,

    /** No photo access: the panel shows an enable card, never a cold prompt. */
    DENIED
}

/**
 * Queries recent screenshots from MediaStore and reports photo-permission
 * state. Permission is only ever *requested* from the Clipboard settings
 * screen (an Activity), never from the keyboard.
 */
object RecentScreenshotsRepository {

    // MediaStore.MediaColumns.BUCKET_DISPLAY_NAME / RELATIVE_PATH (API 29+).
    private const val COLUMN_BUCKET_DISPLAY_NAME = "bucket_display_name"
    private const val COLUMN_RELATIVE_PATH = "relative_path"

    fun permissionState(context: Context): ScreenshotPermissionState {
        fun granted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED

        return when {
            Build.VERSION.SDK_INT >= 33 -> when {
                granted(Manifest.permission.READ_MEDIA_IMAGES) ->
                    ScreenshotPermissionState.GRANTED
                Build.VERSION.SDK_INT >= 34 &&
                    granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ->
                    ScreenshotPermissionState.PARTIAL
                else -> ScreenshotPermissionState.DENIED
            }
            granted(Manifest.permission.READ_EXTERNAL_STORAGE) ->
                ScreenshotPermissionState.GRANTED
            else -> ScreenshotPermissionState.DENIED
        }
    }

    /**
     * Permissions the settings screen should request for this platform.
     * On Android 14+ both are requested together so the system can offer
     * full or partial ("select photos") access.
     */
    fun permissionsToRequest(): Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    /**
     * Most recent screenshots first, at most [limit]. Returns an empty list
     * when permission is missing or the query fails — callers distinguish
     * "denied" from "none found" via [permissionState].
     */
    suspend fun queryRecentScreenshots(
        context: Context,
        limit: Int = ClipboardImageLogic.RECENT_SCREENSHOTS_LIMIT
    ): List<ScreenshotItem> = withContext(Dispatchers.IO) {
        if (permissionState(context) == ScreenshotPermissionState.DENIED) {
            return@withContext emptyList()
        }
        try {
            queryRecentScreenshotsBlocking(context.applicationContext, limit)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun queryRecentScreenshotsBlocking(context: Context, limit: Int): List<ScreenshotItem> {
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val useBucketColumns = Build.VERSION.SDK_INT >= 29

        val projection = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.SIZE
        )
        if (useBucketColumns) {
            projection.add(COLUMN_BUCKET_DISPLAY_NAME)
            projection.add(COLUMN_RELATIVE_PATH)
        } else {
            @Suppress("DEPRECATION")
            projection.add(MediaStore.Images.Media.DATA)
        }

        // Coarse SQL filter, then exact pure-logic matching on each row.
        val (selection, selectionArgs) = if (useBucketColumns) {
            val bucket = COLUMN_BUCKET_DISPLAY_NAME
            val relativePath = COLUMN_RELATIVE_PATH
            "($bucket LIKE ? OR $relativePath LIKE ? OR $bucket LIKE ? OR $relativePath LIKE ?)" to
                arrayOf("%Screenshot%", "%Screenshot%", "%ScreenCapture%", "%ScreenCapture%")
        } else {
            @Suppress("DEPRECATION")
            val data = MediaStore.Images.Media.DATA
            "($data LIKE ? OR $data LIKE ?)" to
                arrayOf("%Screenshot%", "%ScreenCapture%")
        }
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        val cursor = if (Build.VERSION.SDK_INT >= 26) {
            val queryArgs = Bundle().apply {
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(
                    android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                    selectionArgs
                )
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, limit * 2)
            }
            context.contentResolver.query(collection, projection.toTypedArray(), queryArgs, null)
        } else {
            context.contentResolver.query(
                collection,
                projection.toTypedArray(),
                selection,
                selectionArgs,
                "$sortOrder LIMIT ${limit * 2}"
            )
        } ?: return emptyList()

        val items = mutableListOf<ScreenshotItem>()
        cursor.use { c ->
            val idIndex = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val mimeIndex = c.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val dateIndex = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val widthIndex = c.getColumnIndex(MediaStore.Images.Media.WIDTH)
            val heightIndex = c.getColumnIndex(MediaStore.Images.Media.HEIGHT)
            val sizeIndex = c.getColumnIndex(MediaStore.Images.Media.SIZE)
            val bucketIndex = if (useBucketColumns) {
                c.getColumnIndex(COLUMN_BUCKET_DISPLAY_NAME)
            } else {
                -1
            }
            val relativePathIndex = if (useBucketColumns) {
                c.getColumnIndex(COLUMN_RELATIVE_PATH)
            } else {
                -1
            }
            @Suppress("DEPRECATION")
            val dataIndex = if (useBucketColumns) -1 else c.getColumnIndex(MediaStore.Images.Media.DATA)

            while (c.moveToNext() && items.size < limit) {
                val bucket = if (bucketIndex >= 0) c.getString(bucketIndex) else null
                val relativePath = if (relativePathIndex >= 0) c.getString(relativePathIndex) else null
                val absolutePath = if (dataIndex >= 0) c.getString(dataIndex) else null
                if (!ClipboardImageLogic.isScreenshotLocation(bucket, relativePath, absolutePath)) {
                    continue
                }
                val mimeType = ClipboardImageLogic.normalizeMime(c.getString(mimeIndex))
                if (!ClipboardImageLogic.isImageMime(mimeType)) continue
                val id = c.getLong(idIndex)
                items.add(
                    ScreenshotItem(
                        mediaStoreId = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        mimeType = mimeType,
                        dateAddedSeconds = c.getLong(dateIndex),
                        width = if (widthIndex >= 0) c.getInt(widthIndex) else 0,
                        height = if (heightIndex >= 0) c.getInt(heightIndex) else 0,
                        sizeBytes = if (sizeIndex >= 0) c.getLong(sizeIndex) else 0L,
                        bucketDisplayName = bucket
                    )
                )
            }
        }
        return items
    }
}
