package com.codepotro.borno.feature.ime.ui.clipboard

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * Sampled thumbnail decoding for clipboard image cards and previews, with a
 * small in-memory LRU. There is no Coil/Glide in the project; this follows
 * the existing manual BitmapFactory pattern and never decodes full-size
 * images into the keyboard process.
 */
object ClipboardThumbnailCache {
    private const val MAX_ENTRIES = 64

    // Access-ordered map used as a simple LRU; eviction is done manually
    // in put() to avoid depending on LinkedHashMap override signatures.
    private val cache = LinkedHashMap<String, ImageBitmap>(MAX_ENTRIES, 0.75f, true)

    @Synchronized
    fun get(key: String): ImageBitmap? = cache[key]

    @Synchronized
    fun put(key: String, bitmap: ImageBitmap) {
        cache[key] = bitmap
        while (cache.size > MAX_ENTRIES) {
            cache.remove(cache.keys.first())
        }
    }
}

private fun calculateSampleSize(width: Int, height: Int, targetPx: Int): Int {
    if (width <= 0 || height <= 0 || targetPx <= 0) return 1
    var sampleSize = 1
    while (width / (sampleSize * 2) >= targetPx && height / (sampleSize * 2) >= targetPx) {
        sampleSize *= 2
    }
    // Very wide/tall images: keep sampling until the long edge is bounded.
    while (maxOf(width, height) / (sampleSize * 2) >= targetPx * 4) {
        sampleSize *= 2
    }
    return sampleSize
}

private fun decodeSampled(openStream: () -> InputStream?, targetPx: Int): ImageBitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, targetPx)
        }
        openStream()?.use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

suspend fun loadFileThumbnail(file: File, targetPx: Int = 360): ImageBitmap? {
    val key = "file:${file.absolutePath}:${file.lastModified()}:$targetPx"
    ClipboardThumbnailCache.get(key)?.let { return it }
    val bitmap = withContext(Dispatchers.IO) {
        decodeSampled({ if (file.exists()) file.inputStream() else null }, targetPx)
    }
    if (bitmap != null) ClipboardThumbnailCache.put(key, bitmap)
    return bitmap
}

suspend fun loadUriThumbnail(context: Context, uri: Uri, targetPx: Int = 360): ImageBitmap? {
    val key = "uri:$uri:$targetPx"
    ClipboardThumbnailCache.get(key)?.let { return it }
    val appContext = context.applicationContext
    val bitmap = withContext(Dispatchers.IO) {
        decodeSampled({ appContext.contentResolver.openInputStream(uri) }, targetPx)
    }
    if (bitmap != null) ClipboardThumbnailCache.put(key, bitmap)
    return bitmap
}

@Composable
fun rememberFileThumbnail(file: File?, targetPx: Int = 360): State<ImageBitmap?> {
    return produceState<ImageBitmap?>(initialValue = null, file?.absolutePath, targetPx) {
        value = if (file == null) null else loadFileThumbnail(file, targetPx)
    }
}

@Composable
fun rememberUriThumbnail(uri: Uri?, targetPx: Int = 360): State<ImageBitmap?> {
    val context = androidx.compose.ui.platform.LocalContext.current
    return produceState<ImageBitmap?>(initialValue = null, uri, targetPx) {
        value = if (uri == null) null else loadUriThumbnail(context, uri, targetPx)
    }
}
