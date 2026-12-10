package com.codepotro.borno.feature.ime.clipboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SandboxedClipboardManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testAddClipAndQuickPaste() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        val entry = manager.addClip("First clip", notifyQuickPaste = true)
        assertNotNull(entry)
        assertEquals(1, manager.clips.size)
        assertEquals("First clip", manager.clips[0].text)
        assertEquals(entry, manager.quickPasteClip)

        // Adding second clip
        val entry2 = manager.addClip("Second clip", notifyQuickPaste = true)
        assertEquals(2, manager.clips.size)
        assertEquals("Second clip", manager.clips[0].text)
        assertEquals("First clip", manager.clips[1].text)
        assertEquals(entry2, manager.quickPasteClip)
    }

    @Test
    fun testDeleteClipRemovesFromClipsAndClearsQuickPaste() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        val entry1 = manager.addClip("Clip 1", notifyQuickPaste = true)!!
        val entry2 = manager.addClip("Clip 2", notifyQuickPaste = true)!!

        assertEquals(2, manager.clips.size)
        assertEquals(entry2, manager.quickPasteClip)

        // Delete the latest copied clip
        manager.deleteClip(entry2)

        assertEquals(1, manager.clips.size)
        assertEquals(entry1.id, manager.clips[0].id)
        assertNull(manager.quickPasteClip)

        // Syncing must NOT resurrect the deleted clip
        manager.syncFromSystemClipboard()
        assertEquals(1, manager.clips.size)
        assertEquals("Clip 1", manager.clips[0].text)
    }

    @Test
    fun testDeleteClipsBatch() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        val entry1 = manager.addClip("Item 1")!!
        val entry2 = manager.addClip("Item 2")!!
        val entry3 = manager.addClip("Item 3")!!

        assertEquals(3, manager.clips.size)

        manager.deleteClips(listOf(entry1.id, entry3.id))
        assertEquals(1, manager.clips.size)
        assertEquals(entry2.id, manager.clips[0].id)
    }

    @Test
    fun testTogglePin() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        val entry = manager.addClip("Pinnable clip")!!
        assertFalse(manager.clips[0].isPinned)

        manager.togglePin(entry)
        assertTrue(manager.clips[0].isPinned)

        manager.togglePin(manager.clips[0])
        assertFalse(manager.clips[0].isPinned)
    }

    @Test
    fun testClearAllUnpinnedKeepsPinned() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        val entry1 = manager.addClip("Unpinned 1")!!
        val entry2 = manager.addClip("Pinned item")!!
        manager.togglePin(entry2)
        val entry3 = manager.addClip("Unpinned 2")!!

        assertEquals(3, manager.clips.size)

        manager.clearAllUnpinned()
        assertEquals(1, manager.clips.size)
        assertEquals("Pinned item", manager.clips[0].text)
        assertTrue(manager.clips[0].isPinned)
    }

    @Test
    fun testClearAll() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        manager.addClip("A")
        val b = manager.addClip("B")!!
        manager.togglePin(b)

        assertEquals(2, manager.clips.size)

        manager.clearAll()
        assertEquals(0, manager.clips.size)
        assertNull(manager.quickPasteClip)
    }

    @Test
    fun testDuplicateClipMovedToTop() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        manager.addClip("Alpha")
        manager.addClip("Beta")
        assertEquals(2, manager.clips.size)
        assertEquals("Beta", manager.clips[0].text)
        assertEquals("Alpha", manager.clips[1].text)

        // Adding "Alpha" again should move it to index 0
        manager.addClip("Alpha")
        assertEquals(2, manager.clips.size)
        assertEquals("Alpha", manager.clips[0].text)
        assertEquals("Beta", manager.clips[1].text)
    }

    @Test
    fun testPersistenceSaveAndReload() {
        val manager1 = SandboxedClipboardManager(filesDir = tempFolder.root)
        val entry1 = manager1.addClip("Saved clip 1")!!
        manager1.togglePin(entry1)
        manager1.addClip("Saved clip 2")

        // Wait/force synchronous write for test
        kotlinx.coroutines.runBlocking {
            manager1.saveClipsToDiskAwait()
        }

        // New instance loaded from same folder
        val manager2 = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertEquals(2, manager2.clips.size)
        val loaded1 = manager2.clips.firstOrNull { it.text == "Saved clip 1" }
        assertNotNull(loaded1)
        assertTrue(loaded1!!.isPinned)

        val loaded2 = manager2.clips.firstOrNull { it.text == "Saved clip 2" }
        assertNotNull(loaded2)
        assertFalse(loaded2!!.isPinned)
    }

    @Test
    fun testUnpinnedClipsLimitIsEnforced() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        for (i in 1..55) {
            manager.addClip("Clip number $i")
        }

        val unpinned = manager.clips.filter { !it.isPinned }
        assertEquals(50, unpinned.size)
        assertEquals("Clip number 55", unpinned[0].text)
        assertEquals("Clip number 6", unpinned.last().text)
    }

    @Test
    fun testPurgeExpiredRecentClips() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val now = System.currentTimeMillis()

        val freshClip = manager.addClip("Fresh clip")!!
        val oldClip = manager.addClip("Old clip")!!
        val pinnedOldClip = manager.addClip("Pinned old clip")!!
        manager.togglePin(pinnedOldClip)

        // Mock timestamps: 5 hours ago for old clips
        val fiveHoursAgo = now - (5 * 3600_000L)
        val idxOld = manager.clips.indexOfFirst { it.id == oldClip.id }
        manager.clips[idxOld] = manager.clips[idxOld].copy(timestamp = fiveHoursAgo)

        val idxPinned = manager.clips.indexOfFirst { it.id == pinnedOldClip.id }
        manager.clips[idxPinned] = manager.clips[idxPinned].copy(timestamp = fiveHoursAgo)

        assertEquals(3, manager.clips.size)

        // Purge clips older than 2 hours
        manager.purgeExpiredRecentClips(durationHours = 2)

        assertEquals(2, manager.clips.size)
        assertTrue(manager.clips.any { it.text == "Fresh clip" })
        assertTrue(manager.clips.any { it.text == "Pinned old clip" })
        assertFalse(manager.clips.any { it.text == "Old clip" })
    }

    @Test
    fun testMultipleRapidClipsAddedAndPreservedOrder() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)

        for (i in 1..10) {
            manager.addClip("Rapid clip $i", notifyQuickPaste = true)
        }

        assertEquals(10, manager.clips.size)
        assertEquals("Rapid clip 10", manager.clips[0].text)
        assertEquals("Rapid clip 1", manager.clips[9].text)
        assertEquals("Rapid clip 10", manager.quickPasteClip?.text)
    }

    @Test
    fun testRapidClipsConcurrentPersistenceSafety() = kotlinx.coroutines.runBlocking {
        val manager1 = SandboxedClipboardManager(filesDir = tempFolder.root)

        for (i in 1..20) {
            manager1.addClip("Item $i")
        }

        manager1.saveClipsToDiskAwait()

        val manager2 = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertEquals(20, manager2.clips.size)
        assertEquals("Item 20", manager2.clips[0].text)
        assertEquals("Item 1", manager2.clips[19].text)
    }

    @Test
    fun testPurgeExpiredRecentClipsClearsExpiredQuickPasteClip() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val threeHoursAgo = System.currentTimeMillis() - (3 * 3600_000L)

        val expired = manager.addClip("Expired quick paste", notifyQuickPaste = true, timestamp = threeHoursAgo)!!
        assertEquals(expired.id, manager.quickPasteClip?.id)

        manager.purgeExpiredRecentClips(durationHours = 1)

        assertTrue(manager.clips.isEmpty())
        assertEquals(null, manager.quickPasteClip)
    }

    @Test
    fun testUpdateAutoDeletePolicyPurgesImmediatelyAndPersistsInMemory() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val now = System.currentTimeMillis()

        manager.addClip("Old unpinned", timestamp = now - (4 * 3600_000L))
        val pinnedOld = manager.addClip("Old pinned", timestamp = now - (4 * 3600_000L))!!
        manager.togglePin(pinnedOld)
        manager.addClip("Recent unpinned", timestamp = now - (30 * 60_000L))

        manager.updateAutoDeletePolicy(enabled = true, durationHours = 2)

        assertEquals(2, manager.clips.size)
        assertFalse(manager.clips.any { it.text == "Old unpinned" })
        assertTrue(manager.clips.any { it.text == "Old pinned" })
        assertTrue(manager.clips.any { it.text == "Recent unpinned" })

        // Subsequent purgeExpiredClips uses the live in-memory policy
        manager.addClip("Another old clip", timestamp = now - (3 * 3600_000L))
        manager.purgeExpiredClips()
        assertFalse(manager.clips.any { it.text == "Another old clip" })
    }

    // ------------------------------------------------------------------
    // Clipboard images
    // ------------------------------------------------------------------

    private fun fakeImageBytes(seed: Int, size: Int = 64): ByteArray =
        ByteArray(size) { index -> (seed * 31 + index).toByte() }

    @Test
    fun testV1TextOnlyJsonLoadsAsTextEntries() {
        val storage = java.io.File(tempFolder.root, "kiebord_clipboard_v1.json")
        storage.writeText(
            """
            [
              {
                "id": "v1-id",
                "text": "legacy clip",
                "timestamp": 1730000000000,
                "isPinned": true,
                "isOtp": false
              }
            ]
            """.trimIndent()
        )

        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertEquals(1, manager.clips.size)
        val entry = manager.clips[0]
        assertEquals("legacy clip", entry.text)
        assertEquals(ClipboardEntryKind.TEXT, entry.kind)
        assertFalse(entry.isImage)
        assertTrue(entry.isPinned)
        assertNull(entry.imageFileName)
    }

    @Test
    fun testImageClipRoundTripPersistence() {
        val manager1 = SandboxedClipboardManager(filesDir = tempFolder.root)
        val bytes = fakeImageBytes(seed = 1)
        val entry = manager1.addImageClipBytes(bytes, "image/png")!!

        assertTrue(entry.isImage)
        assertEquals("", entry.text)
        assertEquals("image/png", entry.mimeType)
        assertEquals(bytes.size.toLong(), entry.sizeBytes)
        assertEquals(ClipboardImageLogic.sha256Hex(bytes), entry.contentHash)
        val storedFile = manager1.imageFile(entry)!!
        assertTrue(storedFile.exists())
        assertTrue(storedFile.readBytes().contentEquals(bytes))
        assertEquals(entry, manager1.quickPasteClip)

        kotlinx.coroutines.runBlocking { manager1.saveClipsToDiskAwait() }

        val manager2 = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertEquals(1, manager2.clips.size)
        val loaded = manager2.clips[0]
        assertTrue(loaded.isImage)
        assertEquals(entry.imageFileName, loaded.imageFileName)
        assertEquals(entry.contentHash, loaded.contentHash)
        assertEquals("image/png", loaded.mimeType)
        assertTrue(manager2.imageFile(loaded)!!.exists())
    }

    @Test
    fun testImageEntryWithMissingFileIsDroppedOnLoad() {
        val manager1 = SandboxedClipboardManager(filesDir = tempFolder.root)
        val entry = manager1.addImageClipBytes(fakeImageBytes(seed = 2), "image/jpeg")!!
        kotlinx.coroutines.runBlocking { manager1.saveClipsToDiskAwait() }
        assertTrue(manager1.imageFile(entry)!!.delete())

        val manager2 = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertTrue(manager2.clips.isEmpty())
    }

    @Test
    fun testOrphanImageFilesCleanedOnLoad() {
        val manager1 = SandboxedClipboardManager(filesDir = tempFolder.root)
        val entry = manager1.addImageClipBytes(fakeImageBytes(seed = 3), "image/png")!!
        kotlinx.coroutines.runBlocking { manager1.saveClipsToDiskAwait() }
        val orphan = java.io.File(manager1.clipboardImagesDir, "orphan.png")
        orphan.writeBytes(fakeImageBytes(seed = 99))
        val staging = java.io.File(manager1.clipboardImagesDir, ".staging-dead.tmp")
        staging.writeBytes(fakeImageBytes(seed = 98))

        val manager2 = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertEquals(1, manager2.clips.size)
        assertTrue(manager2.imageFile(manager2.clips[0])!!.exists())
        assertFalse(orphan.exists())
        assertFalse(staging.exists())
        assertEquals(entry.id, manager2.clips[0].id)
    }

    @Test
    fun testIdenticalImageBytesDedupeAndMoveToTop() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val bytes = fakeImageBytes(seed = 4)
        val first = manager.addImageClipBytes(bytes, "image/png", timestamp = 1_000L)!!
        manager.addClip("some text")
        assertEquals(2, manager.clips.size)
        assertEquals("some text", manager.clips[0].text)

        val again = manager.addImageClipBytes(bytes, "image/png", timestamp = 2_000L)!!
        assertEquals(2, manager.clips.size)
        assertEquals(first.id, again.id)
        assertEquals(again.id, manager.clips[0].id)
        assertEquals(2_000L, manager.clips[0].timestamp)
        // Only one stored file for the deduped image.
        val files = manager.clipboardImagesDir.listFiles()!!.filter { it.isFile }
        assertEquals(1, files.size)
    }

    @Test
    fun testSensitiveImageIsNeverStored() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val entry = manager.addImageClipBytes(
            fakeImageBytes(seed = 5),
            "image/png",
            isSensitive = true
        )
        assertNull(entry)
        assertTrue(manager.clips.isEmpty())
        val files = manager.clipboardImagesDir.listFiles()?.filter { it.isFile }.orEmpty()
        assertTrue(files.isEmpty())
    }

    @Test
    fun testNonImageMimeAndEmptyAndOversizeRejected() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        assertNull(manager.addImageClipBytes(fakeImageBytes(seed = 6), "text/plain"))
        assertNull(manager.addImageClipBytes(ByteArray(0), "image/png"))

        // Streaming generator avoids allocating a >15 MB array in the test.
        val oversize = object : java.io.InputStream() {
            private var remaining = ClipboardImageLogic.MAX_IMAGE_BYTES + 1
            override fun read(): Int = if (remaining-- > 0) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(len.toLong(), remaining).toInt()
                remaining -= count
                return count
            }
        }
        assertNull(manager.addImageClip(oversize, "image/png"))
        assertTrue(manager.clips.isEmpty())
        val files = manager.clipboardImagesDir.listFiles()?.filter { it.isFile }.orEmpty()
        assertTrue(files.isEmpty())
    }

    @Test
    fun testUnpinnedImageCountBudgetEvictsOldestAndDeletesFile() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        var oldestFile: java.io.File? = null
        for (i in 1..(ClipboardImageLogic.MAX_UNPINNED_IMAGES + 1)) {
            val entry = manager.addImageClipBytes(
                fakeImageBytes(seed = 100 + i),
                "image/png",
                timestamp = i.toLong(),
                notifyQuickPaste = false
            )!!
            if (i == 1) oldestFile = manager.imageFile(entry)
        }
        val images = manager.clips.filter { it.isImage }
        assertEquals(ClipboardImageLogic.MAX_UNPINNED_IMAGES, images.size)
        assertFalse(oldestFile!!.exists())
        // Newest survives.
        assertEquals(
            (ClipboardImageLogic.MAX_UNPINNED_IMAGES + 1).toLong(),
            images.maxOf { it.timestamp }
        )
    }

    @Test
    fun testUnpinnedImageByteBudgetEvictsAndPinnedExempt() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val pinned = manager.addImageClipBytes(
            fakeImageBytes(seed = 201), "image/png",
            timestamp = 1L, isPinned = true, notifyQuickPaste = false
        )!!
        val old = manager.addImageClipBytes(
            fakeImageBytes(seed = 202), "image/png",
            timestamp = 2L, notifyQuickPaste = false
        )!!
        // Inflate recorded sizes so the next add must evict by bytes
        // without writing 50 MB in a unit test.
        val huge = ClipboardImageLogic.MAX_UNPINNED_IMAGE_BYTES
        val oldIndex = manager.clips.indexOfFirst { it.id == old.id }
        manager.clips[oldIndex] = manager.clips[oldIndex].copy(sizeBytes = huge)
        val oldFile = manager.imageFile(old)!!

        val newest = manager.addImageClipBytes(
            fakeImageBytes(seed = 203), "image/png",
            timestamp = 3L, notifyQuickPaste = false
        )!!

        assertTrue(manager.clips.any { it.id == pinned.id })
        assertTrue(manager.clips.any { it.id == newest.id })
        assertFalse(manager.clips.any { it.id == old.id })
        assertFalse(oldFile.exists())
        assertTrue(manager.imageFile(pinned)!!.exists())
    }

    @Test
    fun testDeleteAndClearDeleteImageFiles() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val pinned = manager.addImageClipBytes(
            fakeImageBytes(seed = 301), "image/png", isPinned = true, notifyQuickPaste = false
        )!!
        val unpinned = manager.addImageClipBytes(
            fakeImageBytes(seed = 302), "image/png", notifyQuickPaste = false
        )!!
        val pinnedFile = manager.imageFile(pinned)!!
        val unpinnedFile = manager.imageFile(unpinned)!!

        manager.clearAllUnpinned()
        assertEquals(1, manager.clips.size)
        assertTrue(pinnedFile.exists())
        assertFalse(unpinnedFile.exists())

        manager.deleteClip(manager.clips[0])
        assertTrue(manager.clips.isEmpty())
        assertFalse(pinnedFile.exists())
    }

    @Test
    fun testAutoDeletePurgesExpiredImageAndFileButKeepsPinned() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        val now = System.currentTimeMillis()
        val expired = manager.addImageClipBytes(
            fakeImageBytes(seed = 401), "image/png",
            timestamp = now - (5 * 3600_000L), notifyQuickPaste = false
        )!!
        val pinnedExpired = manager.addImageClipBytes(
            fakeImageBytes(seed = 402), "image/png",
            timestamp = now - (5 * 3600_000L), isPinned = true, notifyQuickPaste = false
        )!!
        val expiredFile = manager.imageFile(expired)!!
        val pinnedFile = manager.imageFile(pinnedExpired)!!

        manager.purgeExpiredRecentClips(durationHours = 2)

        assertEquals(1, manager.clips.size)
        assertEquals(pinnedExpired.id, manager.clips[0].id)
        assertFalse(expiredFile.exists())
        assertTrue(pinnedFile.exists())
    }

    @Test
    fun testScreenshotSourceAndPinImport() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        // importImage() is the suspending IO->Main wrapper around this same
        // staging/commit path; it needs a Main dispatcher, so the JVM test
        // exercises the synchronous core with screenshot source + pin.
        val entry = manager.addImageClipBytes(
            fakeImageBytes(seed = 501),
            "image/png",
            source = ClipboardEntrySource.SCREENSHOT,
            isPinned = true,
            notifyQuickPaste = false
        )!!
        assertTrue(entry.isImage)
        assertTrue(entry.isPinned)
        assertEquals(ClipboardEntrySource.SCREENSHOT, entry.source)
        assertTrue(manager.imageFile(entry)!!.exists())
    }

    @Test
    fun testImageAndTextCoexistUnderUnpinnedLimit() {
        val manager = SandboxedClipboardManager(filesDir = tempFolder.root)
        manager.addImageClipBytes(fakeImageBytes(seed = 601), "image/png", notifyQuickPaste = false)
        for (i in 1..55) {
            manager.addClip("Text clip $i", notifyQuickPaste = false)
        }
        assertEquals(50, manager.clips.count { !it.isPinned })
    }
}
