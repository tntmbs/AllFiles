package com.allfiles.app.files.convert

import com.allfiles.app.files.TextExtractor
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocRun
import com.allfiles.app.files.office.SheetModel
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.TextBoxModel

/** Turning file content into paragraphs and tables, and back, for conversions. Pure Kotlin. */
object Blocks {

    private fun isRtlLetter(c: Char) = c in '\u0590'..'\u06FF' || c in '\uFB1D'..'\uFDFF'

    /** True when the text reads right to left (more Hebrew / Arabic letters than others). */
    fun isRtl(text: CharSequence): Boolean {
        var rtl = 0
        var ltr = 0
        for (c in text) if (isRtlLetter(c)) rtl++ else if (c.isLetter()) ltr++
        return rtl > ltr
    }

    fun para(text: String, heading: Int = 0) = DocBlock.Para(listOf(DocRun(text)), heading)

    /** One paragraph per line. */
    fun fromText(text: String): List<DocBlock> = text.trimEnd('\n').split('\n').map { para(it.replace("\u000C", "")) }

    private val BULLET = Regex("^([•●▪◦\\-–*]|\\d{1,3}[.)]|[א-ת][.)])\\s")

    /**
     * Joins the lines of a printed page back into paragraphs: a line continues the one before it when that one was
     * nearly full width and didn't end a sentence. Empty lines always separate paragraphs.
     */
    fun joinLines(text: String): List<String> {
        val lines = text.replace("\r", "").replace('\u000C', '\n').split('\n').map { it.trim() }
        val full = lines.maxOfOrNull { it.length } ?: 0
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var prev = ""
        fun flush() {
            if (cur.isNotEmpty()) out.add(cur.toString())
            cur.setLength(0)
        }
        for (line in lines) {
            if (line.isEmpty()) { flush(); prev = ""; continue }
            val continues = prev.isNotEmpty() && full >= 25 && prev.length >= full * 0.7 && prev.last() !in ".:!?;" && !BULLET.containsMatchIn(line)
            if (continues) {
                val splitWord = prev.length > 1 && prev.last() == '-' && prev[prev.length - 2] in 'a'..'z' && line[0] in 'a'..'z'
                // "דו-" + "חמצני" is one hyphenated word in Hebrew, which doesn't split words at the end of a line.
                val hyphen = prev.length > 1 && prev.last() == '-' && prev[prev.length - 2] in 'א'..'ת' && line[0] in 'א'..'ת'
                if (splitWord) cur.setLength(cur.length - 1) else if (!hyphen) cur.append(' ')
            } else flush()
            cur.append(line)
            prev = line
        }
        flush()
        return out
    }

    // ---------------------------------------------------------------- HTML

    private val TOKEN = Regex("<!--.*?-->|<[^>]+>|[^<]+", RegexOption.DOT_MATCHES_ALL)
    private val DROP = Regex("<(script|style|head|title)\\b[^>]*>.*?</\\1\\s*>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SRC = Regex("(?:src|href)\\s*=\\s*[\"']([^\"']+)")
    private val SPACE = Regex("\\s+")

    /** The readable content of an HTML page: headings, paragraphs, lists, tables, bold / italic / underline. */
    fun fromHtml(html: String, picture: (String) -> DocBlock.Picture? = { null }): List<DocBlock> {
        val out = ArrayList<DocBlock>()
        var runs = ArrayList<DocRun>()
        var bold = 0
        var italic = 0
        var underline = 0
        var heading = 0
        var pre = 0
        val lists = ArrayList<Int>() // -1 = bullets, otherwise the last number used
        var prefix: String? = null
        var rows: ArrayList<ArrayList<String>>? = null
        var cell: StringBuilder? = null

        fun flush() {
            if (runs.any { it.text.isNotBlank() }) {
                out.add(DocBlock.Para(runs, heading, prefix, (lists.size - 1).coerceAtLeast(0)))
                prefix = null
            }
            runs = ArrayList()
        }
        fun text(t: String) {
            cell?.let { it.append(t); return }
            val before = runs.lastOrNull()?.text
            val shown = if (pre == 0 && (before == null || before.last().isWhitespace())) t.trimStart() else t
            if (shown.isNotEmpty()) runs.add(DocRun(shown, bold > 0 && heading == 0, italic > 0, underline > 0))
        }
        for (m in TOKEN.findAll(DROP.replace(html, " "))) {
            val t = m.value
            if (t.startsWith("<!") || t.startsWith("<?")) continue
            if (!t.startsWith("<")) {
                val plain = TextExtractor.xmlText(t) // turns &amp; and friends into characters
                text(if (pre > 0) plain else SPACE.replace(plain, " "))
                continue
            }
            val close = t.startsWith("</")
            val tag = t.trimStart('<', '/').takeWhile { it.isLetterOrDigit() }.lowercase()
            val step = if (close) -1 else 1
            when (tag) {
                "b", "strong" -> bold = (bold + step).coerceAtLeast(0)
                "i", "em" -> italic = (italic + step).coerceAtLeast(0)
                "u", "ins" -> underline = (underline + step).coerceAtLeast(0)
                "br" -> { val c = cell; if (c != null) c.append('\n') else runs.add(DocRun("\n")) }
                "h1", "h2", "h3", "h4", "h5", "h6" -> { flush(); heading = if (close) 0 else tag[1] - '0' }
                "pre" -> { flush(); pre = (pre + step).coerceAtLeast(0) }
                "ul", "ol" -> { flush(); if (close) lists.removeLastOrNull() else lists.add(if (tag == "ul") -1 else 0) }
                "li" -> {
                    flush()
                    prefix = null
                    if (!close) {
                        val last = lists.lastOrNull() ?: -1
                        if (last >= 0) lists[lists.size - 1] = last + 1
                        prefix = if (last < 0) "•" else "${last + 1}."
                    }
                }
                "table" -> {
                    flush()
                    if (!close) rows = ArrayList()
                    else {
                        rows?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.let { out.add(DocBlock.Table(it)) }
                        rows = null
                        cell = null
                    }
                }
                "tr" -> if (!close) rows?.add(ArrayList())
                "td", "th" -> rows?.let { r ->
                    if (!close) cell = StringBuilder()
                    else {
                        if (r.isEmpty()) r.add(ArrayList())
                        cell?.let { r.last().add(it.toString().trim()) }
                        cell = null
                    }
                }
                "img", "image" -> if (cell == null) {
                    SRC.find(t)?.let { picture(it.groupValues[1]) }?.let { flush(); out.add(it) }
                }
                "p", "div", "section", "article", "blockquote", "header", "footer", "hr", "dt", "dd", "body", "figure", "figcaption" ->
                    if (cell == null) flush()
            }
        }
        flush()
        return out
    }

    // ---------------------------------------------------------------- text and Markdown

    fun toText(blocks: List<DocBlock>): String = buildString {
        for (b in blocks) when (b) {
            is DocBlock.Para -> {
                append("  ".repeat(b.listLevel))
                b.listPrefix?.let { append(it).append(' ') }
                append(b.text).append('\n')
            }
            is DocBlock.Table -> {
                b.rows.forEach { r -> append(r.joinToString("\t") { it.replace('\n', ' ') }).append('\n') }
                append('\n')
            }
            is DocBlock.Picture -> Unit
        }
    }

    private val MD_SPECIAL = Regex("([\\\\`*_\\[\\]<>])")
    private fun mdEscape(t: String) = MD_SPECIAL.replace(t) { "\\" + it.value }

    fun toMarkdown(blocks: List<DocBlock>): String = buildString {
        for (b in blocks) when (b) {
            is DocBlock.Para -> {
                if (b.text.isBlank()) continue
                val prefix = b.listPrefix
                if (b.heading in 1..6) append("#".repeat(b.heading)).append(' ')
                else if (prefix != null) append("    ".repeat(b.listLevel)).append(if (prefix.first().isDigit()) prefix.trimEnd('.', ')') + "." else "-").append(' ')
                for (r in b.runs) {
                    val core = r.text.trim()
                    if (core.isEmpty()) { append(' '); continue }
                    val mark = (if (r.bold && b.heading == 0) "**" else "") + (if (r.italic) "*" else "")
                    if (r.text.first().isWhitespace()) append(' ')
                    append(mark).append(mdEscape(core).replace("\n", "  \n")).append(mark)
                    if (r.text.last().isWhitespace()) append(' ')
                }
                append(if (prefix != null) "\n" else "\n\n")
            }
            is DocBlock.Table -> {
                val cols = b.rows.maxOfOrNull { it.size } ?: 0
                if (cols == 0) continue
                append('\n')
                b.rows.forEachIndexed { i, row ->
                    append("| ")
                    append((0 until cols).joinToString(" | ") { c -> mdEscape(row.getOrElse(c) { "" }).replace("|", "\\|").replace('\n', ' ') })
                    append(" |\n")
                    if (i == 0) append("|").append(" --- |".repeat(cols)).append('\n')
                }
                append('\n')
            }
            is DocBlock.Picture -> Unit
        }
    }

    // ---------------------------------------------------------------- sheets and slides

    /** Drops empty rows at the end and empty columns on the far side. */
    fun trim(rows: List<List<String>>): List<List<String>> {
        val last = rows.indexOfLast { r -> r.any { it.isNotBlank() } }
        val cols = rows.maxOfOrNull { r -> r.indexOfLast { it.isNotBlank() } + 1 } ?: 0
        return rows.take(last + 1).map { r -> List(cols) { r.getOrElse(it) { "" } } }
    }

    fun fromSheets(sheets: List<SheetModel>): List<DocBlock> = sheets.flatMap { s ->
        val rows = trim(s.rows)
        if (rows.isEmpty()) emptyList()
        else (if (sheets.size > 1) listOf(para(s.name, 2)) else emptyList()) + DocBlock.Table(rows)
    }

    fun fromSlides(slides: List<SlideModel>): List<DocBlock> = slides.flatMap { s ->
        val out = ArrayList<DocBlock>()
        out.add(para(s.title?.takeIf { it.isNotBlank() } ?: "${s.number}", 2))
        s.boxes.filter { !it.isTitle }.flatMap { it.paragraphs }.filter { it.isNotBlank() }.forEach { out.add(para(it)) }
        s.tables.forEach { out.add(DocBlock.Table(it)) }
        out.addAll(s.pictures)
        s.notes?.takeIf { it.isNotBlank() }?.let { out.add(DocBlock.Para(listOf(DocRun(it, italic = true)))) }
        out
    }

    /** A document as slides: every heading starts one, and long parts continue on another slide. */
    fun toSlides(blocks: List<DocBlock>, untitled: String): List<SlideModel> {
        val out = ArrayList<SlideModel>()
        var title = ""
        var lines = ArrayList<String>()
        var tables = ArrayList<List<List<String>>>()
        var pics = ArrayList<DocBlock.Picture>()
        fun flush() {
            if (title.isBlank() && lines.isEmpty() && tables.isEmpty() && pics.isEmpty()) return
            out.add(SlideModel(out.size + 1, title.ifBlank { untitled }, listOf(TextBoxModel(lines)), pics, tables))
            lines = ArrayList()
            tables = ArrayList()
            pics = ArrayList()
        }
        for (b in blocks) when (b) {
            is DocBlock.Para -> when {
                b.heading > 0 -> { flush(); title = b.text.trim() }
                b.text.isNotBlank() -> {
                    if (lines.size >= 7 || (lines.isNotEmpty() && lines.sumOf { it.length } + b.text.length > 520)) flush()
                    lines.add((b.listPrefix?.takeIf { it != "•" }?.let { "$it " } ?: "") + b.text.trim())
                }
            }
            is DocBlock.Table -> b.rows.chunked(12).forEach { part -> if (tables.isNotEmpty()) flush(); tables.add(part) }
            is DocBlock.Picture -> { if (pics.isNotEmpty()) flush(); pics.add(b) }
        }
        flush()
        return out.ifEmpty { listOf(SlideModel(1, untitled, emptyList(), emptyList())) }
    }

    private val RANGE = Regex("(\\d{1,6})(?:\\s*[-–]\\s*(\\d{1,6}))?")

    /** Page ranges as typed: "1-3, 5, 8-10" (counted from 1). Null when something is wrong or out of range. */
    fun parseRanges(input: String, pages: Int): List<IntRange>? {
        val parts = input.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        return parts.map { part ->
            val m = RANGE.matchEntire(part) ?: return null
            val a = m.groupValues[1].toInt()
            val b = m.groupValues[2].ifEmpty { m.groupValues[1] }.toInt()
            if (a < 1 || b < a || b > pages) return null
            (a - 1)..(b - 1)
        }
    }
}
