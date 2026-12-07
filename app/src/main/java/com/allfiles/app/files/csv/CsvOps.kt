package com.allfiles.app.files.csv

import java.text.Collator
import java.util.Locale

/** Table operations for the CSV editor. Pure functions on row lists, unit-tested. */
object CsvOps {

    /**
     * Sorts the rows by column [col]. Numbers sort as numbers, text alphabetically (Hebrew and English aware),
     * empty cells last. The first row stays in place when [keepHeader].
     */
    fun sort(rows: List<List<String>>, col: Int, ascending: Boolean, keepHeader: Boolean, locale: Locale = Locale.getDefault()): List<List<String>> {
        if (rows.size < 2) return rows
        val head = if (keepHeader) rows.take(1) else emptyList()
        val body = if (keepHeader) rows.drop(1) else rows
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        val cmp = Comparator<List<String>> { a, b ->
            val x = a.getOrNull(col)?.trim().orEmpty()
            val y = b.getOrNull(col)?.trim().orEmpty()
            when {
                x.isEmpty() && y.isEmpty() -> 0
                x.isEmpty() -> 1 // empty cells always last
                y.isEmpty() -> -1
                else -> {
                    val nx = number(x)
                    val ny = number(y)
                    val r = when {
                        nx != null && ny != null -> nx.compareTo(ny)
                        nx != null -> -1
                        ny != null -> 1
                        else -> collator.compare(x, y)
                    }
                    if (ascending) r else -r
                }
            }
        }
        // sortedWith is stable: equal rows keep their order.
        return head + body.sortedWith(cmp)
    }

    /** Reads "1,234.5", "-3", "12%", "₪40" style numbers; null when the cell isn't a number. */
    fun number(s: String): Double? {
        val t = s.trim().removeSuffix("%").trim().trimStart('₪', '$', '€', '£').trim().replace(",", "")
        if (t.isEmpty() || t == "-" || t == ".") return null
        return t.toDoubleOrNull()?.takeIf { !it.isNaN() }
    }

    fun moveRow(rows: List<List<String>>, from: Int, to: Int): List<List<String>> {
        if (from !in rows.indices || to !in rows.indices || from == to) return rows
        val m = rows.toMutableList()
        val r = m.removeAt(from)
        m.add(to, r)
        return m
    }

    fun moveColumn(rows: List<List<String>>, from: Int, to: Int, columnCount: Int): List<List<String>> {
        if (from !in 0 until columnCount || to !in 0 until columnCount || from == to) return rows
        return rows.map { row ->
            val r = row.toMutableList()
            while (r.size < columnCount) r.add("")
            val v = r.removeAt(from)
            r.add(to, v)
            // Don't leave new trailing empty cells on rows that were shorter.
            var end = r.size
            while (end > row.size && r[end - 1].isEmpty()) end--
            r.subList(0, end).toList()
        }
    }

    /** Indexes of the rows containing [query] in any cell (row 0 included only when it isn't the header). */
    fun filter(rows: List<List<String>>, query: String, skipHeader: Boolean): List<Int> {
        val q = query.trim()
        val start = if (skipHeader) 1 else 0
        if (q.isEmpty()) return (start until rows.size).toList()
        return (start until rows.size).filter { i -> rows[i].any { it.contains(q, ignoreCase = true) } }
    }

    /** Replaces [find] with [replacement] inside every cell. Returns the new rows and how many were replaced. */
    fun replaceAll(rows: List<List<String>>, find: String, replacement: String, matchCase: Boolean): Pair<List<List<String>>, Int> {
        if (find.isEmpty()) return rows to 0
        var count = 0
        val out = rows.map { row ->
            if (row.none { it.contains(find, ignoreCase = !matchCase) }) row
            else row.map { cell ->
                if (!cell.contains(find, ignoreCase = !matchCase)) cell
                else {
                    val sb = StringBuilder()
                    var last = 0
                    var i = cell.indexOf(find, 0, ignoreCase = !matchCase)
                    while (i >= 0) {
                        sb.append(cell, last, i).append(replacement)
                        last = i + find.length
                        count++
                        i = cell.indexOf(find, last, ignoreCase = !matchCase)
                    }
                    sb.append(cell, last, cell.length).toString()
                }
            }
        }
        return out to count
    }

    /** Column letters: 0 -> A, 25 -> Z, 26 -> AA. */
    fun columnName(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.append('A' + r)
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }
}
