package com.allfiles.app.files.scan

import com.allfiles.app.files.convert.Blocks

/** One recognised word and where it is on the picture. */
data class OcrWord(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Float = 100f) {
    val height get() = bottom - top
    val centerY get() = (top + bottom) / 2
}

/**
 * Rebuilds a table from where the words are: words at the same height make a row, close words make a cell, and cells
 * that line up make a column. Hebrew tables start from the right-hand column.
 */
object TableBuilder {
    data class Result(val rows: List<List<String>>, val rtl: Boolean)

    private class Cell(val words: MutableList<OcrWord>) {
        val left get() = words.minOf { it.left }
        val right get() = words.maxOf { it.right }
    }

    private class Col(var left: Int, var right: Int)

    fun build(input: List<OcrWord>): Result {
        // Table borders are often read as "|", "—" or "_".
        val words = input.filter { w -> w.right > w.left && w.height > 0 && w.text.any { it.isLetterOrDigit() || it in "+%₪$€✓" } }
        if (words.isEmpty()) return Result(emptyList(), false)
        val rtl = Blocks.isRtl(words.joinToString(" ") { it.text })
        val h = words.map { it.height }.sorted()[words.size / 2].coerceAtLeast(1)

        // Rows: words whose middles are at about the same height.
        val rows = ArrayList<MutableList<OcrWord>>()
        for (w in words.sortedBy { it.centerY }) {
            val row = rows.lastOrNull()
            if (row != null && w.centerY - row.map { it.centerY }.average() < h * 0.6) row.add(w) else rows.add(mutableListOf(w))
        }

        // Cells: words closer than about one letter height belong together.
        val cellRows = rows.map { row ->
            val cells = ArrayList<Cell>()
            for (w in row.sortedBy { it.left }) {
                val last = cells.lastOrNull()
                if (last != null && w.left - last.right < h * 1.1) last.words.add(w) else cells.add(Cell(mutableListOf(w)))
            }
            cells
        }

        // Columns: the fullest rows decide where they are, so a title across the table doesn't glue them together.
        val cols = ArrayList<Col>()
        for (c in cellRows.sortedByDescending { it.size }.flatten()) {
            val hits = cols.filter { minOf(it.right, c.right) > maxOf(it.left, c.left) }
            if (hits.isEmpty()) cols.add(Col(c.left, c.right))
            else if (hits.size == 1) {
                // Widen, but never into the column next to it.
                val me = hits[0]
                val limitLeft = cols.filter { it !== me && it.right <= me.left }.maxOfOrNull { it.right } ?: Int.MIN_VALUE
                val limitRight = cols.filter { it !== me && it.left >= me.right }.minOfOrNull { it.left } ?: Int.MAX_VALUE
                me.left = minOf(me.left, maxOf(c.left, limitLeft))
                me.right = maxOf(me.right, minOf(c.right, limitRight))
            }
        }
        cols.sortBy { it.left }

        val table = cellRows.map { cells ->
            val texts = Array(cols.size) { "" }
            for (c in cells) {
                val i = cols.indices.maxByOrNull { k -> minOf(cols[k].right, c.right) - maxOf(cols[k].left, c.left) } ?: 0
                val t = cellText(c.words)
                texts[i] = if (texts[i].isEmpty()) t else texts[i] + " " + t
            }
            if (rtl) texts.reversed() else texts.toList()
        }
        return Result(table, rtl)
    }

    /** The words in reading order: right to left for Hebrew cells. */
    private fun cellText(words: List<OcrWord>): String {
        val rtl = Blocks.isRtl(words.joinToString("") { it.text })
        val ordered = if (rtl) words.sortedByDescending { it.right } else words.sortedBy { it.left }
        return ordered.joinToString(" ") { it.text.trim('|', '[', ']', '_') }.trim()
    }
}
