package com.allfiles.app.files

/**
 * Undo/redo for a text editor. Stores only the changed part of each edit (not whole copies of the text),
 * so it stays small even for multi-megabyte files. Typing within [mergeWindowMs] is merged into one step.
 */
class EditHistory(private val maxSteps: Int = 500, private val mergeWindowMs: Long = 800) {

    /** One change: at [start], [removed] was replaced by [inserted]. Cursor positions are restored on undo/redo. */
    data class Change(
        val start: Int,
        val removed: String,
        val inserted: String,
        val cursorBefore: Int,
        val cursorAfter: Int,
        val time: Long,
    )

    data class Result(val text: String, val cursor: Int)

    private val undoStack = ArrayDeque<Change>()
    private val redoStack = ArrayDeque<Change>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** Records the edit from [old] to [new]. Call it on every text change. */
    fun record(old: String, new: String, cursorBefore: Int, cursorAfter: Int, now: Long = System.currentTimeMillis()) {
        if (old == new) return
        var prefix = 0
        val minLen = minOf(old.length, new.length)
        while (prefix < minLen && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < minLen - prefix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        val removed = old.substring(prefix, old.length - suffix)
        val inserted = new.substring(prefix, new.length - suffix)
        val change = Change(prefix, removed, inserted, cursorBefore, cursorAfter, now)

        redoStack.clear()
        val last = undoStack.lastOrNull()
        val merged = last?.let { tryMerge(it, change) }
        if (merged != null) {
            undoStack.removeLast()
            undoStack.addLast(merged)
        } else {
            undoStack.addLast(change)
            while (undoStack.size > maxSteps) undoStack.removeFirst()
        }
    }

    /** Merges plain typing (or plain backspacing) that happens quickly and in the same place. */
    private fun tryMerge(last: Change, next: Change): Change? {
        if (next.time - last.time > mergeWindowMs) return null
        // Typing: both are insertions, the next one starts right after the previous one, no whitespace break.
        if (last.removed.isEmpty() && next.removed.isEmpty() &&
            next.start == last.start + last.inserted.length &&
            next.inserted.none { it == '\n' } && !(next.inserted.isNotEmpty() && next.inserted[0].isWhitespace() && !last.inserted.last().isWhitespace())
        ) {
            return last.copy(inserted = last.inserted + next.inserted, cursorAfter = next.cursorAfter, time = next.time)
        }
        // Backspacing: both are deletions, the next one ends where the previous one started.
        if (last.inserted.isEmpty() && next.inserted.isEmpty() && next.start + next.removed.length == last.start) {
            return last.copy(start = next.start, removed = next.removed + last.removed, cursorAfter = next.cursorAfter, time = next.time)
        }
        return null
    }

    fun undo(current: String): Result? {
        val change = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(change)
        val text = current.substring(0, change.start) + change.removed +
            current.substring(change.start + change.inserted.length)
        return Result(text, change.cursorBefore.coerceIn(0, text.length))
    }

    fun redo(current: String): Result? {
        val change = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(change)
        val text = current.substring(0, change.start) + change.inserted +
            current.substring(change.start + change.removed.length)
        return Result(text, change.cursorAfter.coerceIn(0, text.length))
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
