package com.codepotro.borno.feature.ime.gif

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer

/**
 * Minimal GIF preview loader — deliberately no Coil/Glide.
 *
 * Justification: the app has no image-loading library today (theme code
 * decodes manually with sampled BitmapFactory), previews are small
 * (KLIPY xs / GIPHY fixed_height_small), and animation is available from
 * the platform: ImageDecoder + AnimatedImageDrawable on API 28+, first
 * frame via BitmapFactory below that. Adding Coil (~1 MB + OkHttp) for
 * one panel is not justified; revisit if image features grow.
 *
 * Bytes are kept only in a small in-memory LRU (provider terms prohibit
 * storing/mirroring media; nothing is written to disk for previews).
 */
object GifImageLoader {

    private const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024

    private val cache = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {}
    private var cacheBytes = 0

    suspend fun loadPreviewBytes(url: String): ByteArray? {
        synchronized(cache) { cache[url]?.let { return it } }
        val bytes = withContext(Dispatchers.IO) { download(url, MAX_PREVIEW_BYTES) }
            ?: return null
        synchronized(cache) {
            cache[url]?.let { return it }
            cache[url] = bytes
            cacheBytes += bytes.size
            val iterator = cache.entries.iterator()
            while (cacheBytes > MAX_CACHE_BYTES && iterator.hasNext()) {
                val eldest = iterator.next()
                cacheBytes -= eldest.value.size
                iterator.remove()
            }
        }
        return bytes
    }

    /** Animated drawable on API 28+, static first frame otherwise. Call on main thread. */
    fun decodeDrawable(bytes: ByteArray): Drawable? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                val drawable = ImageDecoder.decodeDrawable(source)
                (drawable as? AnimatedImageDrawable)?.repeatCount =
                    AnimatedImageDrawable.REPEAT_INFINITE
                return drawable
            } catch (_: Exception) {
                // Fall through to static decode.
            }
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return BitmapDrawable(null, bitmap)
    }

    internal fun download(url: String, maxBytes: Int): ByteArray? {
        if (!url.startsWith("https://")) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Kiebord-Android")
            }
            if (connection.responseCode !in 200..299) return null
            if (connection.contentLengthLong > maxBytes) return null
            connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val out = ByteArrayOutputStream()
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: IOException) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
