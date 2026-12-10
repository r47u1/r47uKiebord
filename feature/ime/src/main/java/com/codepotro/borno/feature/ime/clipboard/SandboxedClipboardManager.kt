package com.codepotro.borno.feature.ime.clipboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

enum class ClipboardEntryKind { TEXT, IMAGE }

enum class ClipboardEntrySource { CLIPBOARD, SCREENSHOT, PICKED }

/**
 * One clipboard history entry. Text entries carry [text]; image entries have
 * empty [text] and reference a private copy of the image bytes at
 * `filesDir/clipboard_images/[imageFileName]` (never a gallery URI, so the
 * entry survives the source app revoking access or the original being
 * deleted). Screenshot rows in the panel are *not* entries — they are
 * referenced live from MediaStore and only become entries when pinned.
 */
data class ClipboardEntry(
    val id: String = java.util.UUID.randomUUID().toString(),
    val text: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val isPinned: Boolean = false,
    val isOtp: Boolean = false,
    val kind: ClipboardEntryKind = ClipboardEntryKind.TEXT,
    val mimeType: String? = null,
    val imageFileName: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0L,
    val source: ClipboardEntrySource = ClipboardEntrySource.CLIPBOARD,
    val contentHash: String? = null
) {
    val isImage: Boolean get() = kind == ClipboardEntryKind.IMAGE
}

class SandboxedClipboardManager internal constructor(
    private val filesDir: File,
    private val systemClipboard: ClipboardManager? = null,
    context: Context? = null
) {
    private val appContext = context?.applicationContext

    constructor(context: Context) : this(
        filesDir = context.applicationContext.filesDir,
        systemClipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager,
        context = context
    )

    val clips = mutableStateListOf<ClipboardEntry>()

    var quickPasteClip by mutableStateOf<ClipboardEntry?>(null)

    /** Whether copied images are saved into history (Settings toggle, default on). */
    var saveCopiedImagesEnabled by mutableStateOf(true)
        private set

    /** Whether the panel shows recent screenshots (opt-in, default off). */
    var showRecentScreenshotsEnabled by mutableStateOf(false)
        private set

    private val otpPattern = Regex("^\\b\\d{4,8}\\b$")
    private val storageFile by lazy { File(filesDir, "kiebord_clipboard_v1.json") }
    private val ioScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val fileWriteMutex = Mutex()

    private var lastSyncedText: String? = null
    private var lastSyncedTimestamp: Long = 0L
    private var lastSyncedImageKey: String? = null

    /** Image URIs we placed on the system clipboard ourselves (paste fallback). */
    private val selfCopiedImageUris = mutableSetOf<String>()

    @Volatile
    private var autoDeleteRecentClipsEnabled: Boolean = false
    @Volatile
    private var autoDeleteRecentClipsDurationHours: Int = 24

    /** Private directory holding copied/pinned image bytes. Excluded from backup. */
    val clipboardImagesDir: File get() = File(filesDir, CLIPBOARD_IMAGES_DIR_NAME)

    init {
        loadAutoDeletePolicyFromPrefs()
        loadImagePolicyFromPrefs()
        loadClipsFromDiskSync()
        cleanupOrphanImageFiles()
        purgeExpiredRecentClipsFromPrefs()
        if (appContext != null) {
            ioScope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    syncFromSystemClipboard()
                }
            }
        }
    }

    /** The stored image file for [entry], or null for text entries / unsafe names. */
    fun imageFile(entry: ClipboardEntry): File? {
        if (!entry.isImage) return null
        val safeName = ClipboardImageLogic.sanitizeImageFileName(entry.imageFileName) ?: return null
        return File(clipboardImagesDir, safeName)
    }

    fun updateImagePolicy(saveCopiedImages: Boolean, showRecentScreenshots: Boolean) {
        saveCopiedImagesEnabled = saveCopiedImages
        showRecentScreenshotsEnabled = showRecentScreenshots
        val ctx = appContext ?: return
        try {
            ctx.getSharedPreferences("kiebord_fast_cache", Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_SAVE_COPIED_IMAGES, saveCopiedImages)
                .putBoolean(PREF_SHOW_RECENT_SCREENSHOTS, showRecentScreenshots)
                .apply()
        } catch (_: Exception) {}
    }

    private fun loadImagePolicyFromPrefs() {
        val ctx = appContext ?: return
        try {
            val prefs = ctx.getSharedPreferences("kiebord_fast_cache", Context.MODE_PRIVATE)
            saveCopiedImagesEnabled = prefs.getBoolean(PREF_SAVE_COPIED_IMAGES, true)
            showRecentScreenshotsEnabled = prefs.getBoolean(PREF_SHOW_RECENT_SCREENSHOTS, false)
        } catch (_: Exception) {}
    }

    /**
     * Records that [uri] is about to be placed on the system clipboard by us
     * (image paste fallback), so the resulting clip-changed sync does not
     * re-ingest our own image as a fresh copy.
     */
    fun markSelfCopiedImageUri(uri: Uri) {
        synchronized(selfCopiedImageUris) {
            selfCopiedImageUris.add(uri.toString())
            // Keep the set tiny; entries are consumed on the next sync.
            while (selfCopiedImageUris.size > 8) {
                selfCopiedImageUris.remove(selfCopiedImageUris.first())
            }
        }
    }

    private fun consumeSelfCopiedImageUri(uri: Uri): Boolean {
        val uriString = uri.toString()
        synchronized(selfCopiedImageUris) {
            if (selfCopiedImageUris.remove(uriString)) return true
        }
        // Our own FileProvider URIs are never fresh copies from another app.
        val ctx = appContext ?: return false
        return uri.authority == "${ctx.packageName}.fileprovider"
    }

    private fun isSensitiveClip(description: ClipDescription?): Boolean {
        // ClipDescription.EXTRA_IS_SENSITIVE (API 33); the literal keeps this
        // working when the copying app set it on an older platform version.
        return try {
            description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        } catch (_: Throwable) {
            // Throwable, not Exception: getExtras() may not exist on the
            // oldest supported platform versions (NoSuchMethodError).
            false
        }
    }

    private fun extractPrimaryClipText(cm: ClipboardManager, callingContext: Context? = null): String? {
        if (!cm.hasPrimaryClip()) return null
        val clipData = cm.primaryClip ?: return null
        val targetContext = callingContext ?: appContext
        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i) ?: continue
            val text = item.text?.toString()
                // Never coerce a URI item to text: for an image clip that
                // yields the content:// URI string, which used to be stored
                // as a bogus text clip. URI items are handled as images.
                ?: if (item.uri == null) {
                    runCatching { item.coerceToText(targetContext)?.toString() }.getOrNull()
                } else {
                    null
                }
                ?: item.htmlText?.let {
                    runCatching {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                            android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_COMPACT).toString()
                        } else {
                            @Suppress("DEPRECATION")
                            android.text.Html.fromHtml(it).toString()
                        }
                    }.getOrNull()
                }
                ?: item.htmlText

            if (!text.isNullOrBlank()) {
                return text
            }
        }
        return null
    }

    private fun clearSystemClipboardIfMatching(predicate: (String) -> Boolean) {
        try {
            val cm = (appContext?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?: systemClipboard
                ?: return
            val currentText = extractPrimaryClipText(cm)?.trim() ?: return
            if (predicate(currentText)) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
                lastSyncedText = null
                lastSyncedTimestamp = 0L
            }
        } catch (_: Exception) {}
    }

    /** Clears the system clip when it points at one of our deleted image files. */
    private fun clearSystemClipboardIfImageFiles(fileNames: Collection<String>) {
        if (fileNames.isEmpty()) return
        try {
            val cm = (appContext?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?: systemClipboard
                ?: return
            val clipData = cm.primaryClip ?: return
            for (i in 0 until clipData.itemCount) {
                val uri = clipData.getItemAt(i)?.uri ?: continue
                val lastSegment = uri.lastPathSegment ?: continue
                if (lastSegment in fileNames &&
                    uri.authority == appContext?.let { "${it.packageName}.fileprovider" }
                ) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip()
                    } else {
                        cm.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                    lastSyncedImageKey = null
                    return
                }
            }
        } catch (_: Exception) {}
    }

    fun syncFromSystemClipboard(callingContext: Context? = null, forceNotify: Boolean = false) {
        try {
            purgeExpiredOtps()
            purgeExpiredRecentClipsFromPrefs()
            val cm = (callingContext?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?: (appContext?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?: systemClipboard
                ?: return

            if (!cm.hasPrimaryClip()) return
            val clipData = cm.primaryClip ?: return
            val description = try {
                cm.primaryClipDescription
            } catch (_: Exception) {
                null
            }

            // Sensitive clips (passwords, OTPs, … flagged by the copying app)
            // are never persisted — neither as text nor as images.
            if (isSensitiveClip(description)) return

            val clipTimestamp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                try {
                    description?.timestamp ?: 0L
                } catch (_: Exception) { 0L }
            } else {
                0L
            }
            val now = System.currentTimeMillis()
            val effectiveTimestamp = if (clipTimestamp in 1L..now) clipTimestamp else now

            // 1) Image clip? Check MIME types *before* any text coercion.
            val imageItem = findImageItem(clipData, description, callingContext)
            if (imageItem != null && saveCopiedImagesEnabled) {
                handleImageClipSync(imageItem, clipTimestamp, effectiveTimestamp, forceNotify)
                return
            }
            // With image saving off, fall through to the text path: a clip
            // carrying both an image and real text still saves the text,
            // while a pure image clip yields no text (URI items are never
            // coerced), so nothing bogus is stored.

            // 2) Text clip (existing behaviour).
            val foundText = extractPrimaryClipText(cm, callingContext) ?: return
            val trimmed = foundText.trim()
            if (trimmed.isEmpty()) return

            if (autoDeleteRecentClipsEnabled && clipTimestamp > 0L) {
                val cutoff = now - (autoDeleteRecentClipsDurationHours.coerceIn(1, 48) * 3600_000L)
                val isPinnedMatch = clips.any { it.isPinned && !it.isImage && it.text == trimmed }
                if (!isPinnedMatch && clipTimestamp < cutoff) {
                    clearSystemClipboardIfMatching { it == trimmed }
                    return
                }
            }

            val isNewCopy = forceNotify || (trimmed != lastSyncedText) || (clipTimestamp > 0L && clipTimestamp != lastSyncedTimestamp)

            if (clipTimestamp > 0L) {
                lastSyncedTimestamp = clipTimestamp
            }
            lastSyncedText = trimmed
            lastSyncedImageKey = null

            if (isNewCopy) {
                addClip(trimmed, notifyQuickPaste = true, timestamp = effectiveTimestamp)
            }
        } catch (_: Exception) {}
    }

    private data class ImageClipItem(val uri: Uri, val mimeType: String)

    private fun findImageItem(
        clipData: ClipData,
        description: ClipDescription?,
        callingContext: Context?
    ): ImageClipItem? {
        val resolver = (callingContext ?: appContext)?.contentResolver
        val advertisedImageMimes = try {
            description?.filterMimeTypes("image/*")?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        for (i in 0 until clipData.itemCount) {
            val item = clipData.getItemAt(i) ?: continue
            val uri = item.uri ?: continue
            val mime = advertisedImageMimes.firstOrNull { ClipboardImageLogic.isImageMime(it) }
                ?: resolver?.let { runCatching { it.getType(uri) }.getOrNull() }
                    ?.takeIf { ClipboardImageLogic.isImageMime(it) }
                ?: ClipboardImageLogic.mimeForExtension(uri.lastPathSegment?.substringAfterLast('.', ""))
            if (mime != null && ClipboardImageLogic.isImageMime(mime)) {
                return ImageClipItem(uri, ClipboardImageLogic.normalizeMime(mime))
            }
        }
        return null
    }

    private fun handleImageClipSync(
        imageItem: ImageClipItem,
        clipTimestamp: Long,
        effectiveTimestamp: Long,
        forceNotify: Boolean
    ) {
        val uri = imageItem.uri
        if (consumeSelfCopiedImageUri(uri)) {
            lastSyncedImageKey = "$uri|$clipTimestamp"
            return
        }
        // Saving copied images is off: store nothing (and in particular do
        // not fall back to storing the URI as text).
        if (!saveCopiedImagesEnabled) return

        // Honour auto-delete: an already-expired system clip is not resurrected.
        if (autoDeleteRecentClipsEnabled && clipTimestamp > 0L) {
            val cutoff = System.currentTimeMillis() -
                (autoDeleteRecentClipsDurationHours.coerceIn(1, 48) * 3600_000L)
            if (clipTimestamp < cutoff) return
        }

        val syncKey = "$uri|$clipTimestamp"
        if (syncKey == lastSyncedImageKey && !forceNotify) return
        if (syncKey == lastSyncedImageKey && clipTimestamp > 0L) {
            // Same clip re-reported by the listener; already ingested.
            return
        }
        lastSyncedImageKey = syncKey
        lastSyncedText = null
        if (clipTimestamp > 0L) lastSyncedTimestamp = clipTimestamp

        val ctx = appContext ?: return
        ioScope.launch {
            val staged = try {
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    stageImageStream(input, imageItem.mimeType)
                }
            } catch (_: Exception) {
                null
            } ?: return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                commitStagedImage(
                    staged = staged,
                    source = ClipboardEntrySource.CLIPBOARD,
                    timestamp = effectiveTimestamp,
                    isPinned = false,
                    notifyQuickPaste = true
                )
            }
        }
    }

    fun addClip(
        text: String,
        notifyQuickPaste: Boolean = true,
        timestamp: Long = System.currentTimeMillis()
    ): ClipboardEntry? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null

        val existingIndex = clips.indexOfFirst { !it.isImage && it.text == trimmed }
        val entry = if (existingIndex >= 0) {
            val existing = clips[existingIndex]
            clips.removeAt(existingIndex)
            val updated = existing.copy(id = java.util.UUID.randomUUID().toString(), timestamp = timestamp)
            clips.add(0, updated)
            updated
        } else {
            val isOtp = isPotentialOtp(trimmed)
            val newEntry = ClipboardEntry(
                id = java.util.UUID.randomUUID().toString(),
                text = trimmed,
                timestamp = timestamp,
                isOtp = isOtp
            )
            clips.add(0, newEntry)
            newEntry
        }

        enforceUnpinnedLimit(protectId = entry.id)

        if (notifyQuickPaste) {
            quickPasteClip = entry
        }

        saveClipsToDisk()
        return entry
    }

    // ------------------------------------------------------------------
    // Image ingestion
    // ------------------------------------------------------------------

    private class StagedImage(
        val tempFile: File,
        val mimeType: String,
        val sizeBytes: Long,
        val contentHash: String,
        val width: Int,
        val height: Int
    )

    /**
     * Streams [input] into a staging file, computing SHA-256 as it goes and
     * aborting (deleting the partial file) past the per-image size cap.
     * Call off the main thread. Does not close [input].
     */
    private fun stageImageStream(input: InputStream, mimeType: String): StagedImage? {
        val normalizedMime = ClipboardImageLogic.normalizeMime(mimeType)
        if (!ClipboardImageLogic.isImageMime(normalizedMime)) return null
        val dir = clipboardImagesDir
        try {
            if (!dir.exists()) dir.mkdirs()
        } catch (_: Exception) {
            return null
        }
        val tempFile = File(dir, ".staging-${java.util.UUID.randomUUID()}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            tempFile.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > ClipboardImageLogic.MAX_IMAGE_BYTES) {
                        output.close()
                        tempFile.delete()
                        return null
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        } catch (_: Exception) {
            tempFile.delete()
            return null
        }
        if (total == 0L) {
            tempFile.delete()
            return null
        }
        val (width, height) = decodeImageBounds(tempFile)
        return StagedImage(
            tempFile = tempFile,
            mimeType = normalizedMime,
            sizeBytes = total,
            contentHash = with(ClipboardImageLogic) { digest.digest().toHex() },
            width = width,
            height = height
        )
    }

    private fun decodeImageBounds(file: File): Pair<Int, Int> {
        return try {
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
            val width = if (options.outWidth > 0) options.outWidth else 0
            val height = if (options.outHeight > 0) options.outHeight else 0
            width to height
        } catch (_: Exception) {
            // Also covers JVM unit tests, where BitmapFactory is a stub.
            0 to 0
        }
    }

    /**
     * Turns a staged image into a history entry on the caller's thread
     * (main thread in the app). Identical bytes (same SHA-256) dedupe onto
     * the existing entry, which moves to the top keeping its pin state.
     */
    private fun commitStagedImage(
        staged: StagedImage,
        source: ClipboardEntrySource,
        timestamp: Long,
        isPinned: Boolean,
        notifyQuickPaste: Boolean
    ): ClipboardEntry? {
        val existingIndex = clips.indexOfFirst { it.isImage && it.contentHash == staged.contentHash }
        if (existingIndex >= 0) {
            // Restore the stored bytes if the existing entry's file vanished.
            val existingFile = imageFile(clips[existingIndex])
            if (existingFile != null && !existingFile.exists()) {
                try {
                    if (!staged.tempFile.renameTo(existingFile)) {
                        staged.tempFile.copyTo(existingFile, overwrite = false)
                    }
                } catch (_: Exception) {}
            }
            staged.tempFile.delete()
            val existing = clips.removeAt(existingIndex)
            val updated = existing.copy(
                timestamp = timestamp,
                isPinned = existing.isPinned || isPinned
            )
            clips.add(0, updated)
            enforceImageBudget(protectId = updated.id)
            enforceUnpinnedLimit(protectId = updated.id)
            if (notifyQuickPaste) quickPasteClip = updated
            saveClipsToDisk()
            return updated
        }

        val extension = ClipboardImageLogic.extensionForMime(staged.mimeType)
        val fileName = "${staged.contentHash}.$extension"
        val destination = File(clipboardImagesDir, fileName)
        try {
            if (destination.exists()) {
                staged.tempFile.delete()
            } else if (!staged.tempFile.renameTo(destination)) {
                staged.tempFile.copyTo(destination, overwrite = false)
                staged.tempFile.delete()
            }
        } catch (_: Exception) {
            staged.tempFile.delete()
            return null
        }

        val entry = ClipboardEntry(
            id = java.util.UUID.randomUUID().toString(),
            text = "",
            timestamp = timestamp,
            isPinned = isPinned,
            kind = ClipboardEntryKind.IMAGE,
            mimeType = staged.mimeType,
            imageFileName = fileName,
            width = staged.width,
            height = staged.height,
            sizeBytes = staged.sizeBytes,
            source = source,
            contentHash = staged.contentHash
        )
        clips.add(0, entry)
        enforceImageBudget(protectId = entry.id)
        enforceUnpinnedLimit(protectId = entry.id)
        if (notifyQuickPaste) quickPasteClip = entry
        saveClipsToDisk()
        return entry
    }

    /**
     * Synchronously stores an image from [input] as a history entry.
     * Call off the main thread (it streams bytes); the entry list mutation
     * happens on the calling thread, so app code should prefer
     * [importImage] which hops threads correctly. Sensitive images are
     * refused without being read.
     */
    fun addImageClip(
        input: InputStream,
        mimeType: String,
        source: ClipboardEntrySource = ClipboardEntrySource.CLIPBOARD,
        timestamp: Long = System.currentTimeMillis(),
        isPinned: Boolean = false,
        notifyQuickPaste: Boolean = true,
        isSensitive: Boolean = false
    ): ClipboardEntry? {
        if (isSensitive) return null
        val staged = stageImageStream(input, mimeType) ?: return null
        return commitStagedImage(staged, source, timestamp, isPinned, notifyQuickPaste)
    }

    fun addImageClipBytes(
        bytes: ByteArray,
        mimeType: String,
        source: ClipboardEntrySource = ClipboardEntrySource.CLIPBOARD,
        timestamp: Long = System.currentTimeMillis(),
        isPinned: Boolean = false,
        notifyQuickPaste: Boolean = true,
        isSensitive: Boolean = false
    ): ClipboardEntry? = addImageClip(
        input = java.io.ByteArrayInputStream(bytes),
        mimeType = mimeType,
        source = source,
        timestamp = timestamp,
        isPinned = isPinned,
        notifyQuickPaste = notifyQuickPaste,
        isSensitive = isSensitive
    )

    /**
     * Copies image bytes from [openStream] (e.g. a MediaStore screenshot
     * being pinned) into private storage as a history entry. Staging runs
     * on IO; the entry is committed on the main thread.
     */
    suspend fun importImage(
        openStream: () -> InputStream?,
        mimeType: String,
        source: ClipboardEntrySource,
        isPinned: Boolean,
        notifyQuickPaste: Boolean = false
    ): ClipboardEntry? {
        val staged = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                openStream()?.use { input -> stageImageStream(input, mimeType) }
            } catch (_: Exception) {
                null
            }
        } ?: return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            commitStagedImage(
                staged = staged,
                source = source,
                timestamp = System.currentTimeMillis(),
                isPinned = isPinned,
                notifyQuickPaste = notifyQuickPaste
            )
        }
    }

    /** Evicts oldest unpinned images until the count/byte budget fits. */
    private fun enforceImageBudget(protectId: String? = null) {
        val images = clips.filter { it.isImage }.map { entry ->
            ClipboardImageLogic.ImageBudgetEntry(
                id = entry.id,
                isPinned = entry.isPinned,
                sizeBytes = entry.sizeBytes,
                timestamp = entry.timestamp
            )
        }
        val evictIds = ClipboardImageLogic.planImageEviction(images, protectId = protectId)
        if (evictIds.isNotEmpty()) {
            removeEntries(clips.filter { it.id in evictIds.toSet() })
        }
    }

    /** Keeps at most 50 unpinned entries (text + image), deleting evicted files. */
    private fun enforceUnpinnedLimit(protectId: String? = null) {
        while (true) {
            val unpinned = clips.filter { !it.isPinned }
            if (unpinned.size <= MAX_UNPINNED_CLIPS) return
            val victim = unpinned.lastOrNull { it.id != protectId } ?: return
            removeEntries(listOf(victim))
        }
    }

    /**
     * Removes [entries] from history and deletes any image files they own.
     * Does not persist; callers save afterwards.
     */
    private fun removeEntries(entries: Collection<ClipboardEntry>) {
        if (entries.isEmpty()) return
        val ids = entries.map { it.id }.toSet()
        val imageFileNames = entries.mapNotNull { entry ->
            if (entry.isImage) ClipboardImageLogic.sanitizeImageFileName(entry.imageFileName) else null
        }
        clips.removeAll { it.id in ids }
        if (quickPasteClip?.id in ids) {
            quickPasteClip = null
        }
        // A file may be shared if two entries somehow reference it; only
        // delete names no remaining entry uses.
        val stillReferenced = clips.mapNotNull { it.imageFileName }.toSet()
        for (fileName in imageFileNames) {
            if (fileName !in stillReferenced) {
                try {
                    File(clipboardImagesDir, fileName).delete()
                } catch (_: Exception) {}
            }
        }
        if (imageFileNames.isNotEmpty()) {
            clearSystemClipboardIfImageFiles(imageFileNames)
        }
    }

    private fun cleanupOrphanImageFiles() {
        try {
            val dir = clipboardImagesDir
            if (!dir.exists()) return
            val referenced = clips.mapNotNull {
                ClipboardImageLogic.sanitizeImageFileName(it.imageFileName)
            }.toSet()
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name !in referenced) {
                    file.delete()
                }
            }
        } catch (_: Exception) {}
    }

    fun clearQuickPaste() {
        quickPasteClip = null
    }

    fun togglePin(entry: ClipboardEntry) {
        val index = clips.indexOfFirst { it.id == entry.id }
        if (index >= 0) {
            val updated = clips[index].copy(isPinned = !clips[index].isPinned)
            clips[index] = updated
            if (!updated.isPinned) {
                // Unpinning can push the unpinned image budget over its cap.
                enforceImageBudget()
                enforceUnpinnedLimit()
            }
            saveClipsToDisk()
        }
    }

    fun deleteClip(entry: ClipboardEntry) {
        val stored = clips.firstOrNull { it.id == entry.id } ?: entry
        removeEntries(listOf(stored))
        if (!stored.isImage && stored.text.isNotBlank()) {
            clearSystemClipboardIfMatching { it == stored.text.trim() }
        }
        saveClipsToDisk()
    }

    fun deleteClips(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        val deleted = clips.filter { it.id in idSet }
        val deletedTexts = deleted.filter { !it.isImage }
            .map { it.text.trim() }.filter { it.isNotEmpty() }.toSet()
        removeEntries(deleted)
        if (deletedTexts.isNotEmpty()) {
            clearSystemClipboardIfMatching { it in deletedTexts }
        }
        saveClipsToDisk()
    }

    fun clearAllUnpinned() {
        val unpinned = clips.filter { !it.isPinned }
        val unpinnedTexts = unpinned.filter { !it.isImage }
            .map { it.text.trim() }.filter { it.isNotEmpty() }.toSet()
        removeEntries(unpinned)
        if (unpinnedTexts.isNotEmpty()) {
            clearSystemClipboardIfMatching { it in unpinnedTexts }
        }
        saveClipsToDisk()
    }

    fun clearAll() {
        removeEntries(clips.toList())
        quickPasteClip = null
        clearSystemClipboardIfMatching { true }
        saveClipsToDisk()
    }

    suspend fun importParsedClips(
        items: List<BornoImportItem>,
        replaceExisting: Boolean
    ): BornoImportResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        if (replaceExisting) {
            // Replacing history also deletes stored image files.
            removeEntries(clips.toList())
            quickPasteClip = null
            var pinnedCount = 0
            val deduplicated = mutableListOf<ClipboardEntry>()
            val seenTexts = mutableSetOf<String>()

            for (item in items) {
                val trimmed = item.text.trim()
                if (trimmed.isEmpty()) continue
                if (seenTexts.add(trimmed)) {
                    if (item.isPinned) pinnedCount++
                    deduplicated.add(
                        ClipboardEntry(
                            text = trimmed,
                            timestamp = if (item.timestamp > 0) item.timestamp else System.currentTimeMillis(),
                            isPinned = item.isPinned,
                            isOtp = false
                        )
                    )
                } else if (item.isPinned) {
                    val idx = deduplicated.indexOfFirst { it.text == trimmed }
                    if (idx >= 0 && !deduplicated[idx].isPinned) {
                        deduplicated[idx] = deduplicated[idx].copy(isPinned = true)
                        pinnedCount++
                    }
                }
            }
            clips.addAll(deduplicated)
            saveClipsToDiskAwait()
            BornoImportResult(
                totalFound = items.size,
                importedCount = deduplicated.size,
                updatedPinnedCount = 0,
                skippedDuplicates = items.size - deduplicated.size
            )
        } else {
            var importedCount = 0
            var updatedPinnedCount = 0
            var skippedDuplicates = 0
            val toAdd = mutableListOf<ClipboardEntry>()

            for (item in items) {
                val trimmed = item.text.trim()
                if (trimmed.isEmpty()) continue

                val existingIndex = clips.indexOfFirst { !it.isImage && it.text == trimmed }
                if (existingIndex >= 0) {
                    val existing = clips[existingIndex]
                    if (item.isPinned && !existing.isPinned) {
                        clips[existingIndex] = existing.copy(isPinned = true)
                        updatedPinnedCount++
                    } else {
                        skippedDuplicates++
                    }
                } else {
                    toAdd.add(
                        ClipboardEntry(
                            text = trimmed,
                            timestamp = if (item.timestamp > 0) item.timestamp else System.currentTimeMillis(),
                            isPinned = item.isPinned,
                            isOtp = false
                        )
                    )
                    importedCount++
                }
            }
            clips.addAll(0, toAdd)
            saveClipsToDiskAwait()
            BornoImportResult(
                totalFound = items.size,
                importedCount = importedCount,
                updatedPinnedCount = updatedPinnedCount,
                skippedDuplicates = skippedDuplicates
            )
        }
    }

    suspend fun importBornoClipboardBackup(
        inputStream: java.io.InputStream,
        replaceExisting: Boolean = false
    ): Result<BornoImportResult> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val items = BornoClipboardBackupHelper.parseBornoBackup(inputStream)
            if (items.isEmpty()) {
                throw IllegalArgumentException("No valid clipboard items found in backup file.")
            }
            importParsedClips(items, replaceExisting)
        }
    }

    suspend fun exportClipboardBackup(
        outputStream: java.io.OutputStream
    ): Result<Int> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            // Image entries are not part of the Borno text backup format.
            val snapshot = clips.filter { !it.isImage }
            val success = BornoClipboardBackupHelper.writeBornoBackup(snapshot, outputStream)
            if (!success) {
                throw java.io.IOException("Failed to write clipboard backup to output stream.")
            }
            snapshot.size
        }
    }

    fun purgeOldClips() {
        val pinned = clips.filter { it.isPinned }
        val recentUnpinned = clips.filter { !it.isPinned }.take(5)
        val keepIds = (pinned + recentUnpinned).map { it.id }.toSet()
        removeEntries(clips.filter { it.id !in keepIds })
        saveClipsToDisk()
    }

    private fun purgeExpiredOtps() {
        val now = System.currentTimeMillis()
        val fiveMinutes = 5 * 60 * 1000L
        val expiredOtps = clips.filter { it.isOtp && !it.isPinned && (now - it.timestamp > fiveMinutes) }
        if (expiredOtps.isNotEmpty()) {
            val expiredTexts = expiredOtps.map { it.text.trim() }.filter { it.isNotEmpty() }.toSet()
            removeEntries(expiredOtps)
            if (expiredTexts.isNotEmpty()) {
                clearSystemClipboardIfMatching { it in expiredTexts }
            }
            saveClipsToDisk()
        }
    }

    fun updateAutoDeletePolicy(enabled: Boolean, durationHours: Int) {
        val clamped = durationHours.coerceIn(1, 48)
        autoDeleteRecentClipsEnabled = enabled
        autoDeleteRecentClipsDurationHours = clamped
        val ctx = appContext
        if (ctx != null) {
            try {
                ctx.getSharedPreferences("kiebord_fast_cache", Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean("auto_delete_recent_clips", enabled)
                    .putInt("auto_delete_recent_clips_duration_hours", clamped)
                    .apply()
            } catch (_: Exception) {}
        }
        if (enabled) {
            purgeExpiredRecentClips(clamped)
        }
    }

    fun purgeExpiredClips() {
        purgeExpiredOtps()
        purgeExpiredRecentClipsFromPrefs()
    }

    fun purgeExpiredRecentClips(durationHours: Int) {
        val now = System.currentTimeMillis()
        val cutoff = now - (durationHours.coerceIn(1, 48) * 3600_000L)
        val expired = clips.filter { !it.isPinned && it.timestamp < cutoff }
        if (expired.isNotEmpty()) {
            val expiredTexts = expired.filter { !it.isImage }
                .map { it.text.trim() }.filter { it.isNotEmpty() }.toSet()
            // Deletes image files of expired image entries too.
            removeEntries(expired)
            if (expiredTexts.isNotEmpty()) {
                clearSystemClipboardIfMatching { it in expiredTexts }
            }
            saveClipsToDisk()
        }
    }

    private fun loadAutoDeletePolicyFromPrefs() {
        val ctx = appContext ?: return
        try {
            val prefs = ctx.getSharedPreferences("kiebord_fast_cache", Context.MODE_PRIVATE)
            autoDeleteRecentClipsEnabled = prefs.getBoolean("auto_delete_recent_clips", autoDeleteRecentClipsEnabled)
            autoDeleteRecentClipsDurationHours = prefs.getInt("auto_delete_recent_clips_duration_hours", autoDeleteRecentClipsDurationHours).coerceIn(1, 48)
        } catch (_: Exception) {}
    }

    private fun purgeExpiredRecentClipsFromPrefs() {
        loadAutoDeletePolicyFromPrefs()
        if (autoDeleteRecentClipsEnabled) {
            purgeExpiredRecentClips(autoDeleteRecentClipsDurationHours)
        }
    }

    private fun isPotentialOtp(text: String): Boolean {
        return otpPattern.matches(text) || (text.length in 4..8 && text.all { it.isDigit() })
    }

    private fun writeClipsToFileDirect(snapshot: List<ClipboardEntry>) {
        try {
            val sb = StringBuilder()
            sb.append("[\n")
            for (i in snapshot.indices) {
                val entry = snapshot[i]
                sb.append("  {\n")
                sb.append("    \"id\": \"").append(BornoClipboardBackupHelper.escapeJson(entry.id)).append("\",\n")
                sb.append("    \"text\": \"").append(BornoClipboardBackupHelper.escapeJson(entry.text)).append("\",\n")
                sb.append("    \"timestamp\": ").append(entry.timestamp).append(",\n")
                sb.append("    \"isPinned\": ").append(entry.isPinned).append(",\n")
                sb.append("    \"isOtp\": ").append(entry.isOtp).append(",\n")
                sb.append("    \"kind\": \"").append(entry.kind.name).append("\",\n")
                appendNullableJsonString(sb, "mimeType", entry.mimeType, comma = true)
                appendNullableJsonString(sb, "imageFileName", entry.imageFileName, comma = true)
                sb.append("    \"width\": ").append(entry.width).append(",\n")
                sb.append("    \"height\": ").append(entry.height).append(",\n")
                sb.append("    \"sizeBytes\": ").append(entry.sizeBytes).append(",\n")
                sb.append("    \"source\": \"").append(entry.source.name).append("\",\n")
                appendNullableJsonString(sb, "contentHash", entry.contentHash, comma = false)
                sb.append("  }")
                if (i < snapshot.size - 1) sb.append(",")
                sb.append("\n")
            }
            sb.append("]\n")

            val parent = storageFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tempFile = File(filesDir, "kiebord_clipboard_v1.tmp")
            tempFile.writeText(sb.toString())
            if (tempFile.exists()) {
                if (storageFile.exists()) {
                    storageFile.delete()
                }
                tempFile.renameTo(storageFile)
            }
        } catch (_: Exception) {}
    }

    private fun appendNullableJsonString(
        sb: StringBuilder,
        key: String,
        value: String?,
        comma: Boolean
    ) {
        sb.append("    \"").append(key).append("\": ")
        if (value == null) {
            sb.append("null")
        } else {
            sb.append('"').append(BornoClipboardBackupHelper.escapeJson(value)).append('"')
        }
        if (comma) sb.append(",")
        sb.append("\n")
    }

    private fun saveClipsToDisk() {
        val snapshot = clips.toList()
        ioScope.launch {
            fileWriteMutex.withLock {
                writeClipsToFileDirect(snapshot)
            }
        }
    }

    suspend fun saveClipsToDiskAwait() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val snapshot = clips.toList()
        fileWriteMutex.withLock {
            writeClipsToFileDirect(snapshot)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadClipsFromDiskSync() {
        try {
            if (!storageFile.exists()) return
            val jsonStr = storageFile.readText()
            if (jsonStr.isBlank()) return
            val parsed = BornoClipboardBackupHelper.MiniJson.parse(jsonStr) as? List<Map<String, Any?>> ?: return
            val loaded = mutableListOf<ClipboardEntry>()
            for (map in parsed) {
                val id = (map["id"] as? String)?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
                val text = map["text"] as? String ?: ""
                val timestamp = when (val t = map["timestamp"]) {
                    is Number -> t.toLong()
                    is String -> t.toLongOrNull() ?: System.currentTimeMillis()
                    else -> System.currentTimeMillis()
                }
                val isPinned = map["isPinned"] as? Boolean ?: (map["isPinned"] == 1 || map["isPinned"] == "1")
                val isOtp = map["isOtp"] as? Boolean ?: (map["isOtp"] == 1 || map["isOtp"] == "1")
                // v1 entries have no kind and load as TEXT (backward compatible).
                val kind = (map["kind"] as? String)
                    ?.let { runCatching { ClipboardEntryKind.valueOf(it) }.getOrNull() }
                    ?: ClipboardEntryKind.TEXT
                val source = (map["source"] as? String)
                    ?.let { runCatching { ClipboardEntrySource.valueOf(it) }.getOrNull() }
                    ?: ClipboardEntrySource.CLIPBOARD

                if (kind == ClipboardEntryKind.IMAGE) {
                    val imageFileName = ClipboardImageLogic.sanitizeImageFileName(
                        map["imageFileName"] as? String
                    ) ?: continue
                    val imageFile = File(clipboardImagesDir, imageFileName)
                    // An image entry whose bytes are gone is useless; drop it.
                    if (!imageFile.exists() || imageFile.length() == 0L) continue
                    loaded.add(
                        ClipboardEntry(
                            id = id,
                            text = "",
                            timestamp = timestamp,
                            isPinned = isPinned,
                            isOtp = false,
                            kind = ClipboardEntryKind.IMAGE,
                            mimeType = (map["mimeType"] as? String)
                                ?.let { ClipboardImageLogic.normalizeMime(it) }
                                ?.takeIf { ClipboardImageLogic.isImageMime(it) }
                                ?: ClipboardImageLogic.mimeForExtension(
                                    imageFileName.substringAfterLast('.', "")
                                )
                                ?: "image/png",
                            imageFileName = imageFileName,
                            width = (map["width"] as? Number)?.toInt() ?: 0,
                            height = (map["height"] as? Number)?.toInt() ?: 0,
                            sizeBytes = (map["sizeBytes"] as? Number)?.toLong()
                                ?: imageFile.length(),
                            source = source,
                            contentHash = map["contentHash"] as? String
                        )
                    )
                } else if (text.isNotBlank()) {
                    loaded.add(
                        ClipboardEntry(
                            id = id,
                            text = text,
                            timestamp = timestamp,
                            isPinned = isPinned,
                            isOtp = isOtp,
                            kind = ClipboardEntryKind.TEXT,
                            source = source
                        )
                    )
                }
            }
            clips.clear()
            clips.addAll(loaded)
        } catch (_: Exception) {}
    }

    companion object {
        const val CLIPBOARD_IMAGES_DIR_NAME = "clipboard_images"
        const val MAX_UNPINNED_CLIPS = 50

        // Mirrored in KiebordPreferencesRepository's fast cache; keep in sync.
        const val PREF_SAVE_COPIED_IMAGES = "save_copied_images"
        const val PREF_SHOW_RECENT_SCREENSHOTS = "show_recent_screenshots"

        private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

        @Volatile
        private var instance: SandboxedClipboardManager? = null

        fun getInstance(context: Context): SandboxedClipboardManager {
            return instance ?: synchronized(this) {
                instance ?: SandboxedClipboardManager(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }
}
