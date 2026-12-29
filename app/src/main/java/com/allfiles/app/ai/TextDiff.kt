package com.allfiles.app.ai

/**
 * A simple line-by-line comparison for previewing an AI change: which lines stay, which are removed and which
 * are added. Pure Kotlin, unit-tested.
 */
object TextDiff {
    enum class Kind { SAME, REMOVED, ADDED }
    data class Line(val kind: Kind, val text: String)

    /** Above this many changed lines on each side, a quicker and rougher comparison is used. */
    const val MAX_LINES = 2000
    private const val MAX_LARGE = 300_000

    /** By the lines [ParagraphMatch] finds unchanged. */
    private fun large(old: List<String>, new: List<String>): List<Line>? {
        if (old.size > MAX_LARGE || new.size > MAX_LARGE) return null
        val out = ArrayList<Line>(old.size + new.size)
        var o = 0
        val added = ArrayList<Line>()
        fun upTo(end: Int) { while (o < end) out.add(Line(Kind.REMOVED, old[o++])); out.addAll(added); added.clear() }
        ParagraphMatch.unchanged(old, new).forEachIndexed { n, same ->
            if (same == null) added.add(Line(Kind.ADDED, new[n])) else { upTo(same); out.add(Line(Kind.SAME, new[n])); o = same + 1 }
        }
        upTo(old.size)
        return out
    }

    /** Null when the texts are too long to compare. */
    fun lines(old: List<String>, new: List<String>): List<Line>? {
        // Same start and end don't need the table.
        var start = 0
        while (start < old.size && start < new.size && old[start] == new[start]) start++
        var endOld = old.size
        var endNew = new.size
        while (endOld > start && endNew > start && old[endOld - 1] == new[endNew - 1]) { endOld--; endNew-- }
        val a = old.subList(start, endOld)
        val b = new.subList(start, endNew)
        if (a.size > MAX_LINES || b.size > MAX_LINES || a.size.toLong() * b.size > 4_000_000L) return large(old, new)

        // Longest common subsequence table, filled from the end.
        val n = a.size
        val m = b.size
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        val out = ArrayList<Line>(old.size + new.size)
        for (k in 0 until start) out.add(Line(Kind.SAME, old[k]))
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(Line(Kind.SAME, a[i])); i++; j++ }
                lcs[i + 1][j] >= lcs[i][j + 1] -> { out.add(Line(Kind.REMOVED, a[i])); i++ }
                else -> { out.add(Line(Kind.ADDED, b[j])); j++ }
            }
        }
        while (i < n) out.add(Line(Kind.REMOVED, a[i++]))
        while (j < m) out.add(Line(Kind.ADDED, b[j++]))
        for (k in endOld until old.size) out.add(Line(Kind.SAME, old[k]))
        return out
    }

    /** The lines to compare for a payload: text lines, paragraphs, or table rows. */
    fun linesOf(p: AiPayload): List<String> = when (p.format) {
        AiPayload.FORMAT_TEXT -> p.text.orEmpty().replace("\r\n", "\n").split('\n')
        AiPayload.FORMAT_PARAGRAPHS -> p.paragraphs.orEmpty()
        else -> p.table.orEmpty().map { row -> row.joinToString("  |  ") }
    }

    /** Only the changed lines with [context] unchanged lines around them; long unchanged runs become null (a gap). */
    fun compact(lines: List<Line>, context: Int = 2): List<Line?> {
        val keep = BooleanArray(lines.size)
        lines.forEachIndexed { i, l ->
            if (l.kind != Kind.SAME) for (k in maxOf(0, i - context)..minOf(lines.size - 1, i + context)) keep[k] = true
        }
        val out = ArrayList<Line?>()
        var gap = false
        for (i in lines.indices) {
            if (keep[i]) { out.add(lines[i]); gap = false }
            else if (!gap) { out.add(null); gap = true }
        }
        return out
    }
}
