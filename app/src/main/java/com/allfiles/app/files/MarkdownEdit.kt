package com.allfiles.app.files

/**
 * The Markdown toolbar's actions. Each takes the text and the selection (start..end) and returns the new text and
 * selection, so the editor keeps one undo step per button press. Pure Kotlin, unit-tested.
 */
object MarkdownEdit {

    data class Edit(val text: String, val start: Int, val end: Int)

    enum class Line(val prefix: String) { HEADING1("# "), HEADING2("## "), HEADING3("### "), BULLET("- "), NUMBERED("1. "), QUOTE("> "), TASK("- [ ] ") }

    /** Wraps the selection in [mark] (e.g. "**"), or removes it when it is already wrapped. */
    fun wrap(text: String, start: Int, end: Int, mark: String, placeholder: String = ""): Edit {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        // Already wrapped just outside the selection: unwrap.
        if (s >= mark.length && e + mark.length <= text.length &&
            text.regionMatches(s - mark.length, mark, 0, mark.length) && text.regionMatches(e, mark, 0, mark.length)
        ) {
            val t = text.substring(0, s - mark.length) + text.substring(s, e) + text.substring(e + mark.length)
            return Edit(t, s - mark.length, e - mark.length)
        }
        // The selection itself includes the marks: unwrap.
        val selected = text.substring(s, e)
        if (selected.length >= 2 * mark.length && selected.startsWith(mark) && selected.endsWith(mark)) {
            val inner = selected.substring(mark.length, selected.length - mark.length)
            return Edit(text.substring(0, s) + inner + text.substring(e), s, s + inner.length)
        }
        val inner = selected.ifEmpty { placeholder }
        val t = text.substring(0, s) + mark + inner + mark + text.substring(e)
        return Edit(t, s + mark.length, s + mark.length + inner.length)
    }

    /**
     * Turns every line touched by the selection into [kind] (heading, list item, quote), or back into plain text
     * when they all already are. Numbered lists are numbered 1, 2, 3...
     */
    fun line(text: String, start: Int, end: Int, kind: Line): Edit {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val first = text.lastIndexOf('\n', s - 1) + 1
        val lastNl = text.indexOf('\n', if (e > s && e > 0 && text[e - 1] == '\n') e - 1 else e)
        val last = if (lastNl < 0) text.length else lastNl
        val lines = text.substring(first, last).split('\n')
        val allAlready = lines.all { strip(it).second == kind }
        val out = lines.mapIndexed { index, l ->
            val (body, _) = strip(l)
            when {
                allAlready -> body
                kind == Line.NUMBERED -> "${index + 1}. $body"
                else -> kind.prefix + body
            }
        }.joinToString("\n")
        val t = text.substring(0, first) + out + text.substring(last)
        return Edit(t, first, first + out.length)
    }

    private val NUMBER = Regex("^\\d+[.)] ")

    /** The line without its Markdown line prefix, and which prefix it had. */
    private fun strip(l: String): Pair<String, Line?> {
        for (k in listOf(Line.HEADING3, Line.HEADING2, Line.HEADING1, Line.TASK, Line.BULLET, Line.QUOTE)) {
            if (l.startsWith(k.prefix)) return l.substring(k.prefix.length) to k
        }
        if (l.startsWith("* ")) return l.substring(2) to Line.BULLET
        if (l.startsWith("- [x] ", ignoreCase = true)) return l.substring(6) to Line.TASK
        NUMBER.find(l)?.let { return l.substring(it.value.length) to Line.NUMBERED }
        return l to null
    }

    /** Makes the selection a link: [text](url). With no selection, inserts [placeholder] as the link text. */
    fun link(text: String, start: Int, end: Int, url: String, placeholder: String): Edit {
        val s = minOf(start, end).coerceIn(0, text.length)
        val e = maxOf(start, end).coerceIn(0, text.length)
        val label = text.substring(s, e).ifEmpty { placeholder }
        val insert = "[$label](${url.trim().ifEmpty { "https://" }})"
        return Edit(text.substring(0, s) + insert + text.substring(e), s + 1, s + 1 + label.length)
    }

    /** Inserts a table with [cols] columns and [rows] body rows at the start of the current line. */
    fun table(text: String, at: Int, cols: Int, rows: Int, header: String): Edit {
        val c = cols.coerceIn(1, 20)
        val r = rows.coerceIn(1, 100)
        val lineStart = text.lastIndexOf('\n', at.coerceIn(0, text.length) - 1) + 1
        val head = "| " + (1..c).joinToString(" | ") { "$header $it" } + " |"
        val sep = "|" + (1..c).joinToString("|") { " --- " } + "|"
        val body = (1..r).joinToString("\n") { "|" + (1..c).joinToString("|") { "  " } + "|" }
        val block = "$head\n$sep\n$body\n"
        val before = if (lineStart > 0 && text.getOrNull(lineStart - 2) != '\n') "\n" else ""
        val t = text.substring(0, lineStart) + before + block + text.substring(lineStart)
        val cursor = lineStart + before.length + 2
        return Edit(t, cursor, cursor + "$header 1".length)
    }
}
