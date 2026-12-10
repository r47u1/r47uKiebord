package com.codepotro.borno.feature.ime.clipboard

import com.codepotro.borno.feature.ime.clipboard.ClipboardImageLogic.ImageBudgetEntry
import com.codepotro.borno.feature.ime.clipboard.ClipboardImageLogic.PasteDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardImageLogicTest {

    // --- MIME matching -------------------------------------------------

    @Test
    fun mimeMatchesExactWildcardAndParameters() {
        assertTrue(ClipboardImageLogic.mimeMatches("image/png", "image/png"))
        assertTrue(ClipboardImageLogic.mimeMatches("image/*", "image/jpeg"))
        assertTrue(ClipboardImageLogic.mimeMatches("*/*", "image/gif"))
        assertTrue(ClipboardImageLogic.mimeMatches("IMAGE/PNG", "image/png"))
        assertTrue(ClipboardImageLogic.mimeMatches("image/png; charset=binary", "image/png"))
        assertFalse(ClipboardImageLogic.mimeMatches("image/png", "image/jpeg"))
        assertFalse(ClipboardImageLogic.mimeMatches("text/plain", "image/png"))
        assertFalse(ClipboardImageLogic.mimeMatches("", "image/png"))
        assertFalse(ClipboardImageLogic.mimeMatches("image/png", null))
        assertFalse(ClipboardImageLogic.mimeMatches(null, null))
    }

    @Test
    fun editorAcceptsAnyImageDetectsImageAdvertisement() {
        assertTrue(ClipboardImageLogic.editorAcceptsAnyImage(listOf("image/png")))
        assertTrue(ClipboardImageLogic.editorAcceptsAnyImage(listOf("image/*")))
        assertTrue(ClipboardImageLogic.editorAcceptsAnyImage(listOf("*/*")))
        assertTrue(
            ClipboardImageLogic.editorAcceptsAnyImage(listOf("text/plain", "image/jpeg"))
        )
        assertFalse(ClipboardImageLogic.editorAcceptsAnyImage(emptyList()))
        assertFalse(ClipboardImageLogic.editorAcceptsAnyImage(listOf("text/plain")))
    }

    // --- Paste decision ------------------------------------------------

    @Test
    fun decidePasteDirectWhenEditorAcceptsOwnType() {
        assertEquals(
            PasteDecision.DIRECT,
            ClipboardImageLogic.decidePaste(listOf("image/png"), "image/png")
        )
        assertEquals(
            PasteDecision.DIRECT,
            ClipboardImageLogic.decidePaste(listOf("image/*"), "image/webp")
        )
        assertEquals(
            PasteDecision.DIRECT,
            ClipboardImageLogic.decidePaste(listOf("*/*"), "image/gif")
        )
    }

    @Test
    fun decidePasteTranscodesToPngOnMismatch() {
        assertEquals(
            PasteDecision.TRANSCODE_PNG,
            ClipboardImageLogic.decidePaste(listOf("image/png"), "image/jpeg")
        )
        assertEquals(
            PasteDecision.TRANSCODE_PNG,
            ClipboardImageLogic.decidePaste(listOf("image/png", "text/plain"), "image/heic")
        )
    }

    @Test
    fun decidePasteNeverTranscodesGif() {
        // Transcoding would drop the animation; fall back to clipboard copy.
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(listOf("image/png"), "image/gif")
        )
    }

    @Test
    fun decidePasteFallsBackWhenEditorAcceptsNoImage() {
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(emptyList(), "image/png")
        )
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(listOf("text/plain"), "image/png")
        )
        // PNG that is not accepted has nothing better to transcode to.
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(listOf("image/jpeg"), "image/png")
        )
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(listOf("image/png"), "text/plain")
        )
        assertEquals(
            PasteDecision.FALLBACK_COPY,
            ClipboardImageLogic.decidePaste(listOf("image/png"), null)
        )
    }

    // --- Screenshot bucket matching ------------------------------------

    @Test
    fun screenshotLocationMatchesCommonBucketsAndPaths() {
        assertTrue(ClipboardImageLogic.isScreenshotLocation("Screenshots", "Pictures/Screenshots/"))
        assertTrue(ClipboardImageLogic.isScreenshotLocation("Screenshots", "DCIM/Screenshots/"))
        assertTrue(ClipboardImageLogic.isScreenshotLocation(null, "Pictures/ScreenShots/"))
        assertTrue(ClipboardImageLogic.isScreenshotLocation("screen_shots", null))
        assertTrue(ClipboardImageLogic.isScreenshotLocation(null, "Pictures/ScreenCapture/"))
        assertTrue(
            ClipboardImageLogic.isScreenshotLocation(
                null,
                null,
                "/storage/emulated/0/Pictures/Screenshots/IMG_1.png"
            )
        )
    }

    @Test
    fun screenshotLocationRejectsUnrelatedFolders() {
        assertFalse(ClipboardImageLogic.isScreenshotLocation("Camera", "DCIM/Camera/"))
        assertFalse(ClipboardImageLogic.isScreenshotLocation("WhatsApp Images", "Pictures/WhatsApp/"))
        assertFalse(ClipboardImageLogic.isScreenshotLocation("Shot", "Pictures/Shot/"))
        assertFalse(ClipboardImageLogic.isScreenshotLocation(null, null))
        assertFalse(ClipboardImageLogic.isScreenshotLocation("", ""))
    }

    // --- Eviction planning ---------------------------------------------

    private fun budgetEntry(
        id: String,
        pinned: Boolean = false,
        size: Long = 1024L,
        timestamp: Long
    ) = ImageBudgetEntry(id = id, isPinned = pinned, sizeBytes = size, timestamp = timestamp)

    @Test
    fun evictionByCountRemovesOldestFirst() {
        val images = (1..25).map { budgetEntry("img$it", timestamp = it.toLong()) }
        val evict = ClipboardImageLogic.planImageEviction(images, maxCount = 20, maxBytes = Long.MAX_VALUE)
        assertEquals(listOf("img1", "img2", "img3", "img4", "img5"), evict)
    }

    @Test
    fun evictionByBytesRemovesOldestUntilUnderBudget() {
        val images = listOf(
            budgetEntry("old", size = 30L, timestamp = 1L),
            budgetEntry("mid", size = 30L, timestamp = 2L),
            budgetEntry("new", size = 30L, timestamp = 3L)
        )
        val evict = ClipboardImageLogic.planImageEviction(images, maxCount = 20, maxBytes = 50L)
        assertEquals(listOf("old", "mid"), evict)
    }

    @Test
    fun evictionExemptsPinnedAndProtected() {
        val images = listOf(
            budgetEntry("pinned-old", pinned = true, size = 100L, timestamp = 1L),
            budgetEntry("protected", size = 100L, timestamp = 2L),
            budgetEntry("victim", size = 100L, timestamp = 3L)
        )
        val evict = ClipboardImageLogic.planImageEviction(
            images,
            maxCount = 20,
            maxBytes = 100L,
            protectId = "protected"
        )
        assertEquals(listOf("victim"), evict)
    }

    @Test
    fun evictionEmptyWhenWithinBudget() {
        val images = listOf(budgetEntry("a", timestamp = 1L), budgetEntry("b", timestamp = 2L))
        assertTrue(ClipboardImageLogic.planImageEviction(images).isEmpty())
        assertTrue(ClipboardImageLogic.planImageEviction(emptyList()).isEmpty())
    }

    // --- Misc pure helpers ---------------------------------------------

    @Test
    fun extensionAndMimeRoundTrip() {
        assertEquals("jpg", ClipboardImageLogic.extensionForMime("image/jpeg"))
        assertEquals("png", ClipboardImageLogic.extensionForMime("image/png"))
        assertEquals("img", ClipboardImageLogic.extensionForMime("image/unknown"))
        assertEquals("image/jpeg", ClipboardImageLogic.mimeForExtension("jpeg"))
        assertEquals("image/png", ClipboardImageLogic.mimeForExtension(".PNG"))
        assertNull(ClipboardImageLogic.mimeForExtension("txt"))
        assertNull(ClipboardImageLogic.mimeForExtension(null))
    }

    @Test
    fun sanitizeImageFileNameRejectsPaths() {
        assertEquals("abc.png", ClipboardImageLogic.sanitizeImageFileName("abc.png"))
        assertNull(ClipboardImageLogic.sanitizeImageFileName("../secret.png"))
        assertNull(ClipboardImageLogic.sanitizeImageFileName("sub/dir.png"))
        assertNull(ClipboardImageLogic.sanitizeImageFileName("sub\\dir.png"))
        assertNull(ClipboardImageLogic.sanitizeImageFileName(""))
        assertNull(ClipboardImageLogic.sanitizeImageFileName(null))
        assertNull(ClipboardImageLogic.sanitizeImageFileName(".."))
    }

    @Test
    fun sha256HexMatchesKnownVector() {
        // SHA-256("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ClipboardImageLogic.sha256Hex("abc".toByteArray(Charsets.UTF_8))
        )
    }
}
