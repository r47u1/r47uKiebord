package com.codepotro.borno.feature.ime.action

/**
 * Pure, JVM-testable undo/redo stack for text deleted through Kiebord itself.
 *
 * Why Kiebord needs its own stack: the previous "Undo" pill for batch deletes
 * either re-pasted the deleted text (swipe/fast delete) or delegated to
 * `InputConnection.performContextMenuAction(android.R.id.undo)`, which many
 * editors ignore, and single-character / long-press / selection / cut
 * deletions were not captured at all.
 *
 * Each [Entry] records the deleted text plus the short context that surrounded
 * the deletion point *after* the deletion ([Entry.beforeContext] immediately
 * before the cursor, [Entry.afterContext] immediately after it). Undo only
 * restores when the editor still shows that context at the cursor
 * ([matchesContext]); otherwise the entry is stale (the user typed, moved the
 * cursor, or the app edited the text) and must be discarded rather than
 * inserting text at a guessed position.
 *
 * Coalescing: rapid consecutive backward deletions (tapping backspace, or one
 * long-press hold) merge into a single undo unit, so one undo restores the
 * whole run instead of one character. [sealTop] breaks coalescing when
 * anything other than a deletion happens in between (typing, paste, candidate
 * selection, end of a long-press hold, ...). Sealing does not discard the
 * entry; context validation at undo time decides whether it is still valid.
 */
class DeletionUndoStack(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalChars: Int = DEFAULT_MAX_TOTAL_CHARS,
    private val maxEntryChars: Int = DEFAULT_MAX_ENTRY_CHARS,
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS
) {

    enum class Kind {
        /** Text deleted immediately before the cursor (backspace, swipe/fast delete). */
        BACKWARD,

        /** Text deleted immediately after the cursor (forward delete). */
        FORWARD,

        /** A highlighted selection was deleted or cut. Restoring re-selects it when possible. */
        SELECTION
    }

    data class Entry(
        val text: String,
        val kind: Kind,
        /** Up to [CONTEXT_CHARS] chars immediately before the deletion point, after deletion. */
        val beforeContext: String,
        /** Up to [CONTEXT_CHARS] chars immediately after the deletion point, after deletion. */
        val afterContext: String,
        /** Absolute cursor offset after the deletion, or -1 when the editor did not report one. */
        val cursorAfterDeletion: Int = -1,
        /** True when the deleted text was a selection and undo should re-select it. */
        val restoreSelection: Boolean = false,
        val createdAtMs: Long = 0L,
        val updatedAtMs: Long = createdAtMs,
        /** Sealed entries never coalesce with later deletions. */
        val isSealed: Boolean = false
    ) {
        /**
         * Adjusts a prepared backward-deletion entry when the editor only
         * deleted [deletedCount] of the expected trailing characters (for
         * example a fallback DEL key event deleted one char of a grapheme).
         * Returns null when nothing was actually deleted.
         */
        fun truncatedToDeletedCount(deletedCount: Int): Entry? {
            if (deletedCount <= 0) return null
            if (deletedCount >= text.length) return this
            val undeletedPrefix = text.dropLast(deletedCount)
            return copy(
                text = text.takeLast(deletedCount),
                beforeContext = (beforeContext + undeletedPrefix).takeLast(CONTEXT_CHARS),
                cursorAfterDeletion = if (cursorAfterDeletion >= 0) {
                    cursorAfterDeletion + undeletedPrefix.length
                } else {
                    -1
                }
            )
        }
    }

    private val undoEntries = ArrayDeque<Entry>()
    private val redoEntries = ArrayDeque<Entry>()

    val canUndo: Boolean get() = undoEntries.isNotEmpty()
    val canRedo: Boolean get() = redoEntries.isNotEmpty()
    val undoDepth: Int get() = undoEntries.size
    val redoDepth: Int get() = redoEntries.size

    fun peekUndo(): Entry? = undoEntries.lastOrNull()
    fun peekRedo(): Entry? = redoEntries.lastOrNull()

    /**
     * Records a deletion that has already happened in the editor.
     *
     * @param forceCoalesce merge with the top entry even outside the time
     * window (used for the repeats of a single long-press hold, which are
     * one user action however long the hold lasts). Contiguity and kind are
     * still required, and a sealed top entry is never merged into.
     * @return true when the deletion was recorded (or merged).
     */
    fun record(entry: Entry, forceCoalesce: Boolean = false): Boolean {
        if (entry.text.isEmpty() || entry.text.length > maxEntryChars) return false
        // A fresh deletion invalidates any redo history, like every editor.
        redoEntries.clear()

        val top = undoEntries.lastOrNull()
        if (top != null && canCoalesce(top, entry, forceCoalesce)) {
            undoEntries.removeLast()
            undoEntries.addLast(merge(top, entry))
        } else {
            undoEntries.addLast(entry)
        }
        trimToCaps()
        return true
    }

    /** Prevents the top entry from coalescing with subsequent deletions. */
    fun sealTop() {
        val top = undoEntries.lastOrNull() ?: return
        if (!top.isSealed) {
            undoEntries.removeLast()
            undoEntries.addLast(top.copy(isSealed = true))
        }
    }

    /** Pops the top undo entry and moves it to the redo stack. */
    fun popUndo(): Entry? {
        val entry = undoEntries.removeLastOrNull() ?: return null
        redoEntries.addLast(entry.copy(isSealed = true))
        return entry
    }

    /** Pops the top redo entry and moves it back to the undo stack. */
    fun popRedo(): Entry? {
        val entry = redoEntries.removeLastOrNull() ?: return null
        undoEntries.addLast(entry.copy(isSealed = true))
        trimToCaps()
        return entry
    }

    /** Discards all history (new input session, password field, feature off, stale context). */
    fun clear() {
        undoEntries.clear()
        redoEntries.clear()
    }

    private fun canCoalesce(top: Entry, next: Entry, forceCoalesce: Boolean): Boolean {
        if (top.isSealed || next.isSealed) return false
        if (top.kind != next.kind) return false
        // Selections and batch deletes are already single undo units.
        if (top.kind == Kind.SELECTION) return false
        if (!forceCoalesce && next.createdAtMs - top.updatedAtMs > coalesceWindowMs) return false
        if (top.text.length + next.text.length > maxEntryChars) return false
        return when (top.kind) {
            Kind.BACKWARD -> isContiguousBackward(top, next)
            Kind.FORWARD -> isContiguousForward(top, next)
            Kind.SELECTION -> false
        }
    }

    /**
     * Backward deletions walk left: the next chunk must end exactly where the
     * previous chunk started, verified by context chaining (the text before
     * the cursor after this deletion, plus the chunk just deleted, must end
     * with the context recorded for the previous deletion) and, when known,
     * by cursor offsets.
     */
    private fun isContiguousBackward(top: Entry, next: Entry): Boolean {
        if (next.afterContext != top.afterContext) return false
        // Cursor arithmetic alone is not enough: deleting at a different
        // location can coincidentally land on the expected offset, so the
        // recorded contexts must chain as well.
        if (top.cursorAfterDeletion >= 0 && next.cursorAfterDeletion >= 0 &&
            next.cursorAfterDeletion != top.cursorAfterDeletion - next.text.length
        ) {
            return false
        }
        val reconstructed = next.beforeContext + next.text
        return reconstructed.endsWith(top.beforeContext) ||
            top.beforeContext.endsWith(reconstructed.takeLast(CONTEXT_CHARS))
    }

    private fun isContiguousForward(top: Entry, next: Entry): Boolean {
        if (next.beforeContext != top.beforeContext) return false
        if (top.cursorAfterDeletion >= 0 && next.cursorAfterDeletion >= 0 &&
            next.cursorAfterDeletion != top.cursorAfterDeletion
        ) {
            return false
        }
        val reconstructed = next.text + next.afterContext
        return reconstructed.startsWith(top.afterContext) ||
            top.afterContext.startsWith(reconstructed.take(CONTEXT_CHARS))
    }

    private fun merge(top: Entry, next: Entry): Entry = when (top.kind) {
        // Deleted later = further left, so it goes in front.
        Kind.BACKWARD -> top.copy(
            text = next.text + top.text,
            beforeContext = next.beforeContext,
            cursorAfterDeletion = next.cursorAfterDeletion,
            updatedAtMs = next.createdAtMs
        )
        Kind.FORWARD -> top.copy(
            text = top.text + next.text,
            afterContext = next.afterContext,
            cursorAfterDeletion = next.cursorAfterDeletion,
            updatedAtMs = next.createdAtMs
        )
        Kind.SELECTION -> next
    }

    private fun trimToCaps() {
        while (undoEntries.size > maxEntries) {
            undoEntries.removeFirst()
        }
        var total = undoEntries.sumOf { it.text.length }
        while (total > maxTotalChars && undoEntries.size > 1) {
            total -= undoEntries.removeFirst().text.length
        }
    }

    companion object {
        const val CONTEXT_CHARS = 16
        const val DEFAULT_MAX_ENTRIES = 20
        const val DEFAULT_MAX_TOTAL_CHARS = 16_384
        const val DEFAULT_MAX_ENTRY_CHARS = 8_192
        const val DEFAULT_COALESCE_WINDOW_MS = 1_500L

        /**
         * True when [textBeforeCursor]/[textAfterCursor] still show the
         * context recorded for [entry], i.e. restoring at the cursor puts
         * the text back where it was deleted from.
         */
        fun matchesContext(entry: Entry, textBeforeCursor: String, textAfterCursor: String): Boolean {
            return textBeforeCursor.endsWith(entry.beforeContext) &&
                textAfterCursor.startsWith(entry.afterContext)
        }
    }
}

/**
 * Snapshot handed to the keyboard UI so it can show the transient Undo/Redo
 * pill. [revision] increases on every change so the pill re-appears even when
 * the same text is deleted twice in a row.
 */
data class DeletionUndoAvailability(
    val text: String,
    val canRedo: Boolean,
    val revision: Int
)
