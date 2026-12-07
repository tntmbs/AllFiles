package com.allfiles.app.files

/**
 * The bytes of a file being edited in the hex editor: change, insert and delete bytes, with undo/redo and search.
 * Keeps track of which bytes were changed so the editor can highlight them. Pure Kotlin, unit-tested.
 */
class HexBuffer(initial: ByteArray) {
    private var data: ByteArray = initial.copyOf(maxOf(initial.size, 16))
    var size: Int = initial.size
        private set

    /** Offsets of bytes changed or inserted since loading (shifted along with inserts and deletes). */
    private var marks = java.util.BitSet()

    private sealed interface Op {
        data class Set(val at: Int, val before: ByteArray, val after: ByteArray) : Op
        data class Insert(val at: Int, val bytes: ByteArray) : Op
        data class Delete(val at: Int, val bytes: ByteArray) : Op
    }

    private val undoStack = ArrayDeque<Op>()
    private val redoStack = ArrayDeque<Op>()
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    operator fun get(i: Int): Byte = data[i]

    fun isChanged(i: Int): Boolean = marks.get(i)

    fun slice(from: Int, count: Int): ByteArray {
        val f = from.coerceIn(0, size)
        val t = (from + count).coerceIn(f, size)
        return data.copyOfRange(f, t)
    }

    fun toByteArray(): ByteArray = data.copyOf(size)

    /** Writes [bytes] over the bytes starting at [at]; bytes beyond the end are added. */
    fun overwrite(at: Int, bytes: ByteArray) {
        if (bytes.isEmpty() || at !in 0..size) return
        val inside = minOf(bytes.size, size - at)
        if (inside > 0) apply(Op.Set(at, slice(at, inside), bytes.copyOf(inside)), record = true)
        if (inside < bytes.size) apply(Op.Insert(size, bytes.copyOfRange(inside, bytes.size)), record = true, mergeWithLast = inside > 0)
    }

    fun insert(at: Int, bytes: ByteArray) {
        if (bytes.isEmpty() || at !in 0..size) return
        apply(Op.Insert(at, bytes.copyOf()), record = true)
    }

    fun delete(at: Int, count: Int) {
        if (at !in 0 until size || count <= 0) return
        val n = minOf(count, size - at)
        apply(Op.Delete(at, slice(at, n)), record = true)
    }

    /** Undo groups: an overwrite that also extends the file is undone in one step. */
    private val groupWithPrevious = ArrayDeque<Boolean>()

    private fun apply(op: Op, record: Boolean, mergeWithLast: Boolean = false) {
        when (op) {
            is Op.Set -> {
                System.arraycopy(op.after, 0, data, op.at, op.after.size)
                for (i in op.at until op.at + op.after.size) marks.set(i)
            }
            is Op.Insert -> {
                ensure(size + op.bytes.size)
                System.arraycopy(data, op.at, data, op.at + op.bytes.size, size - op.at)
                System.arraycopy(op.bytes, 0, data, op.at, op.bytes.size)
                size += op.bytes.size
                shiftMarks(op.at, op.bytes.size)
                for (i in op.at until op.at + op.bytes.size) marks.set(i)
            }
            is Op.Delete -> {
                System.arraycopy(data, op.at + op.bytes.size, data, op.at, size - op.at - op.bytes.size)
                size -= op.bytes.size
                shiftMarks(op.at, -op.bytes.size)
            }
        }
        if (record) {
            undoStack.addLast(op)
            groupWithPrevious.addLast(mergeWithLast)
            while (undoStack.size > MAX_UNDO) { undoStack.removeFirst(); groupWithPrevious.removeFirst() }
            redoStack.clear()
            redoGroups.clear()
        }
    }

    private val redoGroups = ArrayDeque<Boolean>()

    private fun inverse(op: Op): Op = when (op) {
        is Op.Set -> Op.Set(op.at, op.after, op.before)
        is Op.Insert -> Op.Delete(op.at, op.bytes)
        is Op.Delete -> Op.Insert(op.at, op.bytes)
    }

    fun undo(): Boolean {
        if (undoStack.isEmpty()) return false
        do {
            val op = undoStack.removeLast()
            val grouped = groupWithPrevious.removeLast()
            apply(inverse(op), record = false)
            redoStack.addLast(op)
            redoGroups.addLast(grouped)
        } while (grouped && undoStack.isNotEmpty())
        return true
    }

    fun redo(): Boolean {
        if (redoStack.isEmpty()) return false
        do {
            val op = redoStack.removeLast()
            val grouped = redoGroups.removeLast()
            apply(op, record = false)
            undoStack.addLast(op)
            groupWithPrevious.addLast(grouped)
        } while (redoStack.isNotEmpty() && redoGroups.last())
        return true
    }

    /** First offset at or after [from] where [pattern] starts, or -1. */
    fun find(pattern: ByteArray, from: Int): Int {
        if (pattern.isEmpty()) return -1
        var i = from.coerceAtLeast(0)
        val last = size - pattern.size
        while (i <= last) {
            if (data[i] == pattern[0]) {
                var k = 1
                while (k < pattern.size && data[i + k] == pattern[k]) k++
                if (k == pattern.size) return i
            }
            i++
        }
        return -1
    }

    private fun ensure(capacity: Int) {
        if (capacity <= data.size) return
        data = data.copyOf(maxOf(capacity, data.size + data.size / 2))
    }

    private fun shiftMarks(at: Int, by: Int) {
        val next = java.util.BitSet()
        var i = marks.nextSetBit(0)
        while (i >= 0) {
            when {
                i < at -> next.set(i)
                by > 0 -> next.set(i + by)
                i >= at - by -> next.set(i + by) // after the deleted range
            }
            i = marks.nextSetBit(i + 1)
        }
        marks = next
    }

    companion object {
        const val MAX_UNDO = 1000

        /** Reads "41 42 0a" / "41420A" as bytes; null when it isn't hex. */
        fun parseHex(s: String): ByteArray? {
            val clean = s.filterNot { it.isWhitespace() || it == ',' }.removePrefix("0x")
            if (clean.isEmpty() || clean.length % 2 != 0) return null
            return ByteArray(clean.length / 2) { i ->
                (clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null).toByte()
            }
        }
    }
}
