package com.codepotro.borno.feature.ime.clipboard

import java.security.MessageDigest

/**
 * Pure, Android-free decision logic for clipboard images.
 *
 * Everything in here is unit-testable on the JVM: MIME matching against an
 * editor's advertised content types, the paste/transcode/fallback decision,
 * screenshot bucket matching, storage-budget eviction planning and hashing.
 * The Android-facing glue lives in [ImageCommitHelper],
 * [RecentScreenshotsRepository] and [SandboxedClipboardManager].
 */
object ClipboardImageLogic {

    /** Hard cap for a single stored clipboard image (~15 MB). */
    const val MAX_IMAGE_BYTES: Long = 15L * 1024L * 1024L

    /** Budget for unpinned stored images: at most this many … */
    const val MAX_UNPINNED_IMAGES: Int = 20

    /** … and at most this many bytes in total (~50 MB). Pinned images are exempt. */
    const val MAX_UNPINNED_IMAGE_BYTES: Long = 50L * 1024L * 1024L

    /** How many recent screenshots the panel asks MediaStore for. */
    const val RECENT_SCREENSHOTS_LIMIT: Int = 24

    enum class PasteDecision {
        /** Editor accepts the image's own MIME type: commitContent as-is. */
        DIRECT,

        /** Editor rejects the original type but accepts PNG: transcode, then commit. */
        TRANSCODE_PNG,

        /** Editor accepts no usable image type: copy to system clipboard + toast. */
        FALLBACK_COPY
    }

    /** Minimal metadata the eviction planner needs; keeps it free of entry/Android types. */
    data class ImageBudgetEntry(
        val id: String,
        val isPinned: Boolean,
        val sizeBytes: Long,
        val timestamp: Long
    )

    /** Lower-cases and strips parameters such as `; charset=…` / `;q=0.9`. */
    fun normalizeMime(mimeType: String?): String =
        mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    fun isImageMime(mimeType: String?): Boolean =
        normalizeMime(mimeType).startsWith("image/")

    /**
     * True when one advertised [accepted] type matches [mimeType].
     * Handles exact types plus `image/*` and `*/*` wildcards on either side.
     */
    fun mimeMatches(accepted: String?, mimeType: String?): Boolean {
        val pattern = normalizeMime(accepted)
        val mime = normalizeMime(mimeType)
        if (pattern.isEmpty() || mime.isEmpty()) return false
        if (pattern == "*/*" || mime == "*/*") return true
        if (pattern == mime) return true
        if (pattern.endsWith("/*")) {
            return mime.startsWith(pattern.dropLast(1)) // "image/" prefix
        }
        if (mime.endsWith("/*")) {
            return pattern.startsWith(mime.dropLast(1))
        }
        return false
    }

    fun editorAcceptsMime(acceptedMimeTypes: Collection<String>, mimeType: String?): Boolean =
        acceptedMimeTypes.any { mimeMatches(it, mimeType) }

    /** True when the editor advertises any image type at all (drives card greying). */
    fun editorAcceptsAnyImage(acceptedMimeTypes: Collection<String>): Boolean =
        acceptedMimeTypes.any { accepted ->
            val pattern = normalizeMime(accepted)
            pattern == "*/*" || pattern.startsWith("image/")
        }

    /**
     * Decides how an image of [mimeType] should be delivered to an editor that
     * advertises [acceptedMimeTypes] (EditorInfoCompat.getContentMimeTypes).
     *
     * GIFs are never transcoded: a PNG transcode would silently drop the
     * animation, so a GIF the editor cannot take directly falls back to
     * copy-to-clipboard, where the original bytes survive.
     */
    fun decidePaste(acceptedMimeTypes: Collection<String>, mimeType: String?): PasteDecision {
        val mime = normalizeMime(mimeType)
        if (!isImageMime(mime)) return PasteDecision.FALLBACK_COPY
        if (editorAcceptsMime(acceptedMimeTypes, mime)) return PasteDecision.DIRECT
        if (mime != "image/gif" && mime != "image/png" &&
            editorAcceptsMime(acceptedMimeTypes, "image/png")
        ) {
            return PasteDecision.TRANSCODE_PNG
        }
        return PasteDecision.FALLBACK_COPY
    }

    fun extensionForMime(mimeType: String?): String = when (normalizeMime(mimeType)) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        "image/avif" -> "avif"
        "image/svg+xml" -> "svg"
        else -> "img"
    }

    fun mimeForExtension(extension: String?): String? =
        when (extension?.trim()?.lowercase()?.removePrefix(".")) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "svg" -> "image/svg+xml"
            else -> null
        }

    /**
     * True when a MediaStore row looks like a screenshot, based on its bucket
     * display name and/or relative (or legacy absolute) path. Covers the
     * usual `Pictures/Screenshots`, `DCIM/Screenshots`, `Screenshots` bucket
     * and spelling variants such as `ScreenShots`, `screen_shots` and
     * `ScreenCapture`, without matching unrelated folders like `Shot`.
     */
    fun isScreenshotLocation(
        bucketDisplayName: String?,
        relativePath: String?,
        absolutePath: String? = null
    ): Boolean {
        val candidates = listOfNotNull(bucketDisplayName, relativePath, absolutePath)
        return candidates.any { candidate ->
            candidate.split('/', '\\').any { segment ->
                val normalized = segment.lowercase()
                    .replace(" ", "")
                    .replace("_", "")
                    .replace("-", "")
                normalized.contains("screenshot") || normalized.contains("screencapture")
            }
        }
    }

    /**
     * Plans which unpinned images to evict so the unpinned set fits
     * [maxCount] / [maxBytes]. Oldest (by timestamp) go first; pinned images
     * never count against the budget and are never evicted; [protectId]
     * (typically the just-added image) is kept even if it is the oldest.
     *
     * Returns entry ids in eviction order.
     */
    fun planImageEviction(
        images: List<ImageBudgetEntry>,
        maxCount: Int = MAX_UNPINNED_IMAGES,
        maxBytes: Long = MAX_UNPINNED_IMAGE_BYTES,
        protectId: String? = null
    ): List<String> {
        val unpinned = images.filter { !it.isPinned }
        var remainingCount = unpinned.size
        var remainingBytes = unpinned.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        if (remainingCount <= maxCount && remainingBytes <= maxBytes) return emptyList()

        val evict = mutableListOf<String>()
        // Oldest first; id tie-break keeps the plan deterministic in tests.
        val oldestFirst = unpinned.sortedWith(compareBy({ it.timestamp }, { it.id }))
        for (candidate in oldestFirst) {
            if (remainingCount <= maxCount && remainingBytes <= maxBytes) break
            if (candidate.id == protectId) continue
            evict.add(candidate.id)
            remainingCount--
            remainingBytes -= candidate.sizeBytes.coerceAtLeast(0L)
        }
        return evict
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_DIGITS[v shr 4])
            sb.append(HEX_DIGITS[v and 0x0F])
        }
        return sb.toString()
    }

    /**
     * Validates a persisted image file name: it must be a bare file name
     * inside the clipboard images directory, never a path. Returns the safe
     * name or null when the persisted value cannot be trusted.
     */
    fun sanitizeImageFileName(fileName: String?): String? {
        val name = fileName?.trim().orEmpty()
        if (name.isEmpty() || name == "." || name == "..") return null
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return null
        return name
    }

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()
}
