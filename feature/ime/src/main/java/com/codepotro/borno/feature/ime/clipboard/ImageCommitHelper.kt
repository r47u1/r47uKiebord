package com.codepotro.borno.feature.ime.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Delivers a clipboard/screenshot image into the current editor.
 *
 * Preferred path is the IME rich-content API: when the editor advertises a
 * matching type via [EditorInfoCompat.getContentMimeTypes], the image is
 * committed with [InputConnectionCompat.commitContent] and a read grant for
 * our FileProvider URI. When the editor only accepts PNG, non-GIF images are
 * transcoded to PNG first (GIFs keep their original bytes so animation is
 * not lost). When the editor accepts no image at all — or commitContent
 * returns false — the image is copied to the system clipboard and the user
 * is told to long-press → Paste, or use Share from the preview instead.
 * Nothing is ever committed as a `content://` text string.
 */
object ImageCommitHelper {

    enum class CommitResult {
        COMMITTED,
        COMMITTED_TRANSCODED_PNG,
        FALLBACK_COPIED_TO_CLIPBOARD,
        FAILED
    }

    const val SHARE_CACHE_DIR_NAME = "clipboard_share"

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    fun fileProviderUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, fileProviderAuthority(context), file)

    fun acceptedMimeTypes(editorInfo: EditorInfo?): List<String> {
        if (editorInfo == null) return emptyList()
        return try {
            EditorInfoCompat.getContentMimeTypes(editorInfo).toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * True/false when the editor's advertised types settle whether it can
     * take an image; null when there is no editor info to judge from.
     */
    fun canEditorAcceptAnyImage(editorInfo: EditorInfo?): Boolean? {
        if (editorInfo == null) return null
        return ClipboardImageLogic.editorAcceptsAnyImage(acceptedMimeTypes(editorInfo))
    }

    /**
     * Commits [file] (an image of [mimeType]) into the editor supplied by
     * [inputConnectionProvider] / [editorInfoProvider]. Providers are
     * re-read at commit time because transcoding happens on IO first and the
     * focused editor may have changed meanwhile.
     *
     * [markSelfCopied] is invoked with the FileProvider URI right before a
     * fallback copy so clipboard sync does not re-ingest our own image.
     */
    suspend fun commitImageFile(
        context: Context,
        inputConnectionProvider: () -> InputConnection?,
        editorInfoProvider: () -> EditorInfo?,
        file: File,
        mimeType: String,
        label: String = "Image",
        markSelfCopied: (Uri) -> Unit = {}
    ): CommitResult {
        val appContext = context.applicationContext
        if (!file.exists() || file.length() == 0L) {
            toast(appContext, "That image is no longer available")
            return CommitResult.FAILED
        }
        val mime = ClipboardImageLogic.normalizeMime(mimeType)
        val decision = ClipboardImageLogic.decidePaste(
            acceptedMimeTypes(editorInfoProvider()),
            mime
        )

        var preparedFile = file
        var preparedMime = mime
        var transcoded = false
        if (decision == ClipboardImageLogic.PasteDecision.TRANSCODE_PNG) {
            val pngFile = withContext(Dispatchers.IO) { transcodeToPng(appContext, file) }
            if (pngFile != null) {
                preparedFile = pngFile
                preparedMime = "image/png"
                transcoded = true
            }
            // If transcoding fails we fall through to the fallback copy of
            // the original below rather than committing a type the editor
            // already said it cannot take.
        }

        if (decision == ClipboardImageLogic.PasteDecision.DIRECT || transcoded) {
            val uri = try {
                fileProviderUri(appContext, preparedFile)
            } catch (_: Exception) {
                null
            }
            val committed = if (uri == null) {
                false
            } else {
                withContext(Dispatchers.Main) {
                    val inputConnection = inputConnectionProvider()
                    val editorInfo = editorInfoProvider()
                    if (inputConnection == null || editorInfo == null) {
                        false
                    } else {
                        try {
                            val contentInfo = InputContentInfoCompat(
                                uri,
                                ClipDescription(label, arrayOf(preparedMime)),
                                null
                            )
                            InputConnectionCompat.commitContent(
                                inputConnection,
                                editorInfo,
                                contentInfo,
                                InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                                null
                            )
                        } catch (_: Exception) {
                            false
                        }
                    }
                }
            }
            if (committed) {
                return if (transcoded) {
                    CommitResult.COMMITTED_TRANSCODED_PNG
                } else {
                    CommitResult.COMMITTED
                }
            }
        }

        // Fallback: copy the *original* bytes to the system clipboard.
        return if (copyImageFileToSystemClipboard(appContext, file, label, markSelfCopied)) {
            toast(
                appContext,
                "This app can't paste images here. Image copied — long-press and tap Paste, or use Share."
            )
            CommitResult.FALLBACK_COPIED_TO_CLIPBOARD
        } else {
            toast(appContext, "Couldn't paste that image here")
            CommitResult.FAILED
        }
    }

    /**
     * Commits an image referenced by [uri] (a MediaStore screenshot). The
     * bytes are first copied transiently into the share cache so the editor
     * receives a FileProvider URI we can grant, instead of a gallery URI
     * whose access depends on our photo permission.
     */
    suspend fun commitImageUri(
        context: Context,
        inputConnectionProvider: () -> InputConnection?,
        editorInfoProvider: () -> EditorInfo?,
        uri: Uri,
        mimeType: String,
        label: String = "Screenshot",
        nameHint: String = "screenshot",
        markSelfCopied: (Uri) -> Unit = {}
    ): CommitResult {
        val appContext = context.applicationContext
        val file = withContext(Dispatchers.IO) {
            materializeUriToShareCache(appContext, uri, mimeType, nameHint)
        }
        if (file == null) {
            toast(appContext, "Couldn't read that screenshot")
            return CommitResult.FAILED
        }
        return commitImageFile(
            context = appContext,
            inputConnectionProvider = inputConnectionProvider,
            editorInfoProvider = editorInfoProvider,
            file = file,
            mimeType = mimeType,
            label = label,
            markSelfCopied = markSelfCopied
        )
    }

    fun copyImageFileToSystemClipboard(
        context: Context,
        file: File,
        label: String = "Image",
        markSelfCopied: (Uri) -> Unit = {}
    ): Boolean {
        return try {
            val uri = fileProviderUri(context, file)
            markSelfCopied(uri)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Shares a stored image file via the system chooser. */
    fun shareImageFile(context: Context, file: File, mimeType: String, label: String = "Image"): Boolean {
        val uri = try {
            fileProviderUri(context, file)
        } catch (_: Exception) {
            return false
        }
        return shareImageUri(context, uri, mimeType, label)
    }

    /** Shares an image URI (stored file or MediaStore screenshot) via the chooser. */
    fun shareImageUri(context: Context, uri: Uri, mimeType: String, label: String = "Image"): Boolean {
        return try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = ClipboardImageLogic.normalizeMime(mimeType).ifEmpty { "image/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, label, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, label).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun shareCacheDir(context: Context): File = File(context.cacheDir, SHARE_CACHE_DIR_NAME)

    /**
     * Copies [uri]'s bytes into the share cache (size-capped like stored
     * clipboard images) and returns the file, or null when unreadable.
     * Call off the main thread.
     */
    fun materializeUriToShareCache(
        context: Context,
        uri: Uri,
        mimeType: String,
        nameHint: String
    ): File? {
        val dir = shareCacheDir(context)
        try {
            if (!dir.exists()) dir.mkdirs()
        } catch (_: Exception) {
            return null
        }
        cleanupShareCache(context)
        val safeHint = nameHint.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
            .ifEmpty { "image" }
        val extension = ClipboardImageLogic.extensionForMime(mimeType)
        val destination = File(
            dir,
            "$safeHint-${System.currentTimeMillis()}.$extension"
        )
        var total = 0L
        try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { stream ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > ClipboardImageLogic.MAX_IMAGE_BYTES) {
                            output.close()
                            destination.delete()
                            return null
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (_: Exception) {
            destination.delete()
            return null
        }
        if (total == 0L) {
            destination.delete()
            return null
        }
        return destination
    }

    /**
     * Decodes [file] (sampled to a sane maximum edge) and re-encodes as PNG
     * in the share cache. Returns null when the image cannot be decoded
     * (e.g. HEIC on an old device, SVG). Call off the main thread.
     */
    fun transcodeToPng(context: Context, file: File): File? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (bounds.outWidth / (sampleSize * 2) >= MAX_TRANSCODE_EDGE ||
                bounds.outHeight / (sampleSize * 2) >= MAX_TRANSCODE_EDGE
            ) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null

            val dir = shareCacheDir(context)
            if (!dir.exists()) dir.mkdirs()
            cleanupShareCache(context)
            val destination = File(
                dir,
                "transcoded-${file.nameWithoutExtension}-${file.lastModified()}.png"
            )
            if (destination.exists() && destination.length() > 0L) {
                bitmap.recycle()
                return destination
            }
            val written = destination.outputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
            bitmap.recycle()
            if (written && destination.length() > 0L) destination else {
                destination.delete()
                null
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Keeps the share cache bounded: drops files older than a day / beyond the newest few. */
    fun cleanupShareCache(context: Context) {
        try {
            val dir = shareCacheDir(context)
            val files = dir.listFiles()?.filter { it.isFile } ?: return
            val cutoff = System.currentTimeMillis() - SHARE_CACHE_MAX_AGE_MS
            val newestFirst = files.sortedByDescending { it.lastModified() }
            newestFirst.forEachIndexed { index, file ->
                if (index >= SHARE_CACHE_MAX_FILES || file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        } catch (_: Exception) {}
    }

    private suspend fun toast(context: Context, message: String) {
        withContext(Dispatchers.Main) {
            try {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {}
        }
    }

    private const val MAX_TRANSCODE_EDGE = 4096
    private const val SHARE_CACHE_MAX_FILES = 8
    private const val SHARE_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
}
