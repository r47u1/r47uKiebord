package com.codepotro.borno.feature.ime.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionUndoStackTest {

    private fun backward(
        text: String,
        before: String,
        after: String = "",
        cursorAfter: Int = -1,
        atMs: Long = 0L,
        isSealed: Boolean = false
    ) = DeletionUndoStack.Entry(
        text = text,
        kind = DeletionUndoStack.Kind.BACKWARD,
        beforeContext = before,
        afterContext = after,
        cursorAfterDeletion = cursorAfter,
        createdAtMs = atMs,
        updatedAtMs = atMs,
        isSealed = isSealed
    )

    private fun forward(
        text: String,
        before: String = "",
        after: String,
        cursorAfter: Int = -1,
        atMs: Long = 0L
    ) = DeletionUndoStack.Entry(
        text = text,
        kind = DeletionUndoStack.Kind.FORWARD,
        beforeContext = before,
        afterContext = after,
        cursorAfterDeletion = cursorAfter,
        createdAtMs = atMs,
        updatedAtMs = atMs
    )

    private fun selection(text: String, before: String, after: String, atMs: Long = 0L) =
        DeletionUndoStack.Entry(
            text = text,
            kind = DeletionUndoStack.Kind.SELECTION,
            beforeContext = before,
            afterContext = after,
            cursorAfterDeletion = before.length,
            restoreSelection = true,
            createdAtMs = atMs,
            updatedAtMs = atMs,
            isSealed = true
        )

    @Test
    fun rapidBackwardTapsCoalesceIntoOneUndoUnit() {
        val stack = DeletionUndoStack()
        // "hello|" -> delete o, l, l in quick succession.
        assertTrue(stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0)))
        assertTrue(stack.record(backward("l", before = "hel", cursorAfter = 3, atMs = 200)))
        assertTrue(stack.record(backward("l", before = "he", cursorAfter = 2, atMs = 400)))

        assertEquals(1, stack.undoDepth)
        val entry = stack.peekUndo()!!
        assertEquals("llo", entry.text)
        assertEquals("he", entry.beforeContext)
        assertEquals(2, entry.cursorAfterDeletion)
    }

    @Test
    fun coalescingUsesContextChainingWhenCursorUnknown() {
        val stack = DeletionUndoStack()
        // Composing-word deletions have no reliable absolute cursor.
        stack.record(backward("o", before = "hell", atMs = 0))
        stack.record(backward("l", before = "hel", atMs = 100))
        assertEquals(1, stack.undoDepth)
        assertEquals("lo", stack.peekUndo()!!.text)
    }

    @Test
    fun slowBackwardTapsDoNotCoalesce() {
        val stack = DeletionUndoStack(coalesceWindowMs = 1_500)
        stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0))
        stack.record(backward("l", before = "hel", cursorAfter = 3, atMs = 5_000))
        assertEquals(2, stack.undoDepth)
        assertEquals("l", stack.popUndo()!!.text)
        assertEquals("o", stack.popUndo()!!.text)
    }

    @Test
    fun forceCoalesceMergesLongPressHoldRegardlessOfDuration() {
        val stack = DeletionUndoStack(coalesceWindowMs = 1_500)
        stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0), forceCoalesce = true)
        stack.record(backward("l", before = "hel", cursorAfter = 3, atMs = 60_000), forceCoalesce = true)
        assertEquals(1, stack.undoDepth)
        assertEquals("lo", stack.peekUndo()!!.text)
    }

    @Test
    fun sealTopBreaksCoalescing() {
        val stack = DeletionUndoStack()
        stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0))
        stack.sealTop() // user typed / hold ended
        stack.record(backward("l", before = "hel", cursorAfter = 3, atMs = 100), forceCoalesce = true)
        assertEquals(2, stack.undoDepth)
    }

    @Test
    fun nonContiguousDeletionsDoNotCoalesce() {
        val stack = DeletionUndoStack()
        stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0))
        // Cursor moved elsewhere before this deletion.
        stack.record(backward("x", before = "abc", cursorAfter = 3, atMs = 100))
        assertEquals(2, stack.undoDepth)
    }

    @Test
    fun differentAfterContextDoesNotCoalesce() {
        val stack = DeletionUndoStack()
        stack.record(backward("o", before = "hell", after = " world", cursorAfter = 4, atMs = 0))
        stack.record(backward("l", before = "hel", after = " there", cursorAfter = 3, atMs = 100))
        assertEquals(2, stack.undoDepth)
    }

    @Test
    fun forwardDeletionsCoalesceByAppending() {
        val stack = DeletionUndoStack()
        // "|hello" -> forward-delete h, then e.
        stack.record(forward("h", after = "ello", cursorAfter = 0, atMs = 0))
        stack.record(forward("e", after = "llo", cursorAfter = 0, atMs = 100))
        assertEquals(1, stack.undoDepth)
        val entry = stack.peekUndo()!!
        assertEquals("he", entry.text)
        assertEquals("llo", entry.afterContext)
    }

    @Test
    fun selectionDeletionsNeverCoalesce() {
        val stack = DeletionUndoStack()
        stack.record(selection("hello", before = "say ", after = " now", atMs = 0))
        stack.record(backward(" ", before = "say", cursorAfter = 3, atMs = 100))
        assertEquals(2, stack.undoDepth)
        assertTrue(stack.peekUndo()!!.text == " ")
    }

    @Test
    fun undoRedoRoundTrip() {
        val stack = DeletionUndoStack()
        stack.record(selection("hello", before = "say ", after = " now"))
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)

        val undone = stack.popUndo()!!
        assertEquals("hello", undone.text)
        assertFalse(stack.canUndo)
        assertTrue(stack.canRedo)
        assertEquals("hello", stack.peekRedo()!!.text)

        val redone = stack.popRedo()!!
        assertEquals("hello", redone.text)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)
    }

    @Test
    fun newDeletionClearsRedoHistory() {
        val stack = DeletionUndoStack()
        stack.record(backward("o", before = "hell", cursorAfter = 4, atMs = 0))
        stack.popUndo()
        assertTrue(stack.canRedo)
        stack.record(backward("x", before = "abc", cursorAfter = 3, atMs = 100))
        assertFalse(stack.canRedo)
        assertNull(stack.peekRedo())
    }

    @Test
    fun clearDiscardsEverything() {
        val stack = DeletionUndoStack()
        stack.record(backward("o", before = "hell", cursorAfter = 4))
        stack.popUndo()
        stack.record(backward("x", before = "abc", cursorAfter = 3, atMs = 10))
        stack.clear()
        assertFalse(stack.canUndo)
        assertFalse(stack.canRedo)
        assertNull(stack.popUndo())
        assertNull(stack.popRedo())
    }

    @Test
    fun entryCapEvictsOldest() {
        val stack = DeletionUndoStack(maxEntries = 3)
        for (i in 0 until 5) {
            stack.record(selection("word$i", before = "b$i", after = "a$i", atMs = i.toLong()))
        }
        assertEquals(3, stack.undoDepth)
        assertEquals("word4", stack.popUndo()!!.text)
        assertEquals("word3", stack.popUndo()!!.text)
        assertEquals("word2", stack.popUndo()!!.text)
        assertNull(stack.popUndo())
    }

    @Test
    fun totalCharCapEvictsOldestButKeepsNewest() {
        val stack = DeletionUndoStack(maxEntries = 20, maxTotalChars = 10, maxEntryChars = 10)
        stack.record(selection("123456", before = "", after = "", atMs = 0))
        stack.record(selection("abcdef", before = "", after = "", atMs = 1))
        assertEquals(1, stack.undoDepth)
        assertEquals("abcdef", stack.peekUndo()!!.text)
    }

    @Test
    fun emptyAndOversizeDeletionsAreNotRecorded() {
        val stack = DeletionUndoStack(maxEntryChars = 4)
        assertFalse(stack.record(backward("", before = "hell")))
        assertFalse(stack.record(backward("hello", before = "")))
        assertFalse(stack.canUndo)
    }

    @Test
    fun matchesContextRequiresBothSides() {
        val entry = selection("hello", before = "say ", after = " now")
        assertTrue(DeletionUndoStack.matchesContext(entry, "well say ", " now please"))
        assertFalse(DeletionUndoStack.matchesContext(entry, "well say x", " now please"))
        assertFalse(DeletionUndoStack.matchesContext(entry, "well say ", " later"))
        // Typed text at the deletion point invalidates the entry.
        assertFalse(DeletionUndoStack.matchesContext(entry, "say hi", " now"))
    }

    @Test
    fun matchesContextAtDocumentEdges() {
        val entry = backward("hello", before = "", after = "")
        assertTrue(DeletionUndoStack.matchesContext(entry, "", ""))
        assertTrue(DeletionUndoStack.matchesContext(entry, "anything", "else"))
    }

    @Test
    fun truncatedToDeletedCountAdjustsTextAndContext() {
        // Expected to delete a 2-char grapheme, editor only deleted 1 char.
        val entry = backward("ab", before = "xy", cursorAfter = 2)
        val truncated = entry.truncatedToDeletedCount(1)!!
        assertEquals("b", truncated.text)
        assertEquals("xya", truncated.beforeContext)
        assertEquals(3, truncated.cursorAfterDeletion)
        assertNull(entry.truncatedToDeletedCount(0))
        assertEquals(entry, entry.truncatedToDeletedCount(2))
        assertEquals(entry, entry.truncatedToDeletedCount(5))
    }

    @Test
    fun bengaliTextCoalescesAndMatches() {
        val stack = DeletionUndoStack()
        // "আমি|" deleting ি then ম (code-point chunks as captured by the IME).
        stack.record(backward("ি", before = "আম", atMs = 0))
        stack.record(backward("ম", before = "আ", atMs = 100))
        assertEquals(1, stack.undoDepth)
        val entry = stack.peekUndo()!!
        assertEquals("মি", entry.text)
        assertTrue(DeletionUndoStack.matchesContext(entry, "আ", ""))
        assertFalse(DeletionUndoStack.matchesContext(entry, "আমি", ""))
    }
}
