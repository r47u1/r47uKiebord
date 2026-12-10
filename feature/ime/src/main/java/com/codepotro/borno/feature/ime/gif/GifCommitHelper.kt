package com.codepotro.borno.feature.ime.gif

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads a chosen GIF and hands it to the target app.
 *
 * Primary path: InputConnectionCompat.commitContent with a FileProvider
 * URI (image/gif) — the standard rich-content IME flow used by Gboard.
 * Fallbacks: copy the content URI to the clipboard, or share via intent.
 *
 * NOTE: this intentionally duplicates the image-commit logic being built
 * for clipboard images in a separate change; it is kept self-contained in
 * the gif package to avoid merge conflicts. Consolidate into one shared
 * helper once both land.
 *
 * The downloaded file lives in cacheDir/gif_shared/ (see file_paths.xml)
 * only so the receiving app can read it; old files are pruned on each send.
 * This is a user-initiated send, not a media cache/re-host.
 */
object GifCommitHelper {

    const val MIME_GIF = "image/gif"
    private const val MAX_GIF_BYTES = 10 * 1024 * 1024
    private const val SHARED_DIR = "gif_shared"
    private const val KEEP_FILES = 5

    /** Downloads [item]'s full GIF into the shared cache dir. Null on failure. */
    suspend fun downloadToCache(context: Context, item: GifItem): File? =
        withContext(Dispatchers.IO) {
            val bytes = GifImageLoader.download(item.fullUrl, MAX_GIF_BYTES)
                ?: return@withContext null
            // Sanity check GIF magic so we never commit an error page as image/gif.
            if (bytes.size < 6 ||
                !(bytes.copyOfRange(0, 6).toString(Charsets.US_ASCII).startsWith("GIF8"))
            ) {
                return@withContext null
            }
            val dir = File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
            prune(dir)
            val safeId = item.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
            val file = File(dir, "gif_${safeId}_${System.currentTimeMillis()}.gif")
            try {
                file.writeBytes(bytes)
                file
            } catch (_: Exception) {
                null
            }
        }

    fun uriFor(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    /** True when the current editor advertises image/gif (or an image wildcard) content support. */
    fun editorAcceptsGif(editorInfo: EditorInfo?): Boolean {
        if (editorInfo == null) return false
        val mimeTypes = EditorInfoCompat.getContentMimeTypes(editorInfo)
        return mimeTypes.any { it == MIME_GIF || it == "image/*" || it == "*/*" }
    }

    /**
     * Commits [file] into the editor. Returns false when there is no input
     * connection, the editor does not accept GIFs, or commitContent fails —
     * caller should then fall back to [copyToClipboard] / [share].
     */
    fun commit(
        context: Context,
        inputConnection: InputConnection?,
        editorInfo: EditorInfo?,
        file: File,
        label: String = "GIF"
    ): Boolean {
        val ic = inputConnection ?: return false
        if (!editorAcceptsGif(editorInfo)) return false
        val uri = try {
            uriFor(context, file)
        } catch (_: Exception) {
            return false
        }
        val description = ClipDescription(label, arrayOf(MIME_GIF))
        val info = InputContentInfoCompat(uri, description, null)
        val flags = InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
        return try {
            InputConnectionCompat.commitContent(ic, editorInfo!!, info, flags, null)
        } catch (_: Exception) {
            false
        }
    }

    fun copyToClipboard(context: Context, file: File, label: String = "GIF"): Boolean =
        try {
            val uri = uriFor(context, file)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri))
            true
        } catch (_: Exception) {
            false
        }

    fun share(context: Context, file: File, label: String = "GIF"): Boolean =
        try {
            val uri = uriFor(context, file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = MIME_GIF
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(intent, label)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (_: Exception) {
            false
        }

    private fun prune(dir: File) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(KEEP_FILES).forEach { runCatching { it.delete() } }
    }
}
