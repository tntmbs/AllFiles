package com.allfiles.app.files.office

import com.allfiles.app.files.HtmlExport
import java.util.Base64

/** A run of text with its formatting. */
data class DocRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    /** Points, or null for the paragraph style's own size. */
    val size: Float? = null,
    /** "RRGGBB", or null for the normal colour. */
    val color: String? = null,
    /** Where a link goes: an address, or "#name" for a place in the document. */
    val link: String? = null,
    /** Which run of the file's paragraph this is; an edit keeps the parts of its look the app doesn't know (the font...). */
    val src: Int? = null,
) {
    val look: DocLook get() = DocLook(bold, italic, underline, strike, size, color, link, src)
}

/** The look of one letter: a [DocRun] without its text. */
data class DocLook(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val size: Float? = null,
    val color: String? = null,
    val link: String? = null,
    val src: Int? = null,
) {
    /** The same without a link and its blue underlined look. */
    fun plain() = if (link == null) this else copy(link = null, underline = false, color = null)
}

/** Alignment by reading direction: START is right in a Hebrew paragraph. */
enum class ParaAlign { START, CENTER, END, JUSTIFY }

enum class ListKind { NONE, BULLET, NUMBER }

/** One block of a readable document (Word, OpenDocument text, RTF...). */
sealed interface DocBlock {
    /**
     * A paragraph. [heading] is 0 for body text, 1..6 for headings. [listPrefix] is "•" or "3." for list items.
     * [editIndex] is the paragraph's index in the editable document (DOCX body paragraphs), or null if it
     * can't be edited (e.g. it contains a picture).
     */
    data class Para(
        val runs: List<DocRun>,
        val heading: Int = 0,
        val listPrefix: String? = null,
        val listLevel: Int = 0,
        val editIndex: Int? = null,
        val align: ParaAlign = ParaAlign.START,
    ) : DocBlock {
        val text: String get() = runs.joinToString("") { it.text }
    }

    /** [editIndex]: the table's index among the DOCX body tables when its cell texts can be edited, else null. */
    data class Table(val rows: List<List<String>>, val editIndex: Int? = null) : DocBlock

    data class Picture(val bytes: ByteArray, val mime: String? = null) : DocBlock {
        override fun equals(other: Any?) = other is Picture && other.bytes.contentEquals(bytes)
        override fun hashCode() = bytes.contentHashCode()
    }
}

/** One slide: its title, text boxes (each a list of paragraphs), pictures and tables. */
data class SlideModel(
    val number: Int,
    val title: String?,
    val boxes: List<TextBoxModel>,
    val pictures: List<DocBlock.Picture>,
    val tables: List<List<List<String>>> = emptyList(),
    /** Speaker notes (null when the slide has none). */
    val notes: String? = null,
    /** For each table: true when its cell texts can be edited (no merged cells). */
    val tableEditable: List<Boolean> = emptyList(),
    /** Everything on the slide with its place, back to front (.pptx only). */
    val shapes: List<SlideShapeModel> = emptyList(),
    /** The slide's size in points. */
    val width: Float = 720f,
    val height: Float = 540f,
)

data class TextBoxModel(val paragraphs: List<String>, val isTitle: Boolean = false, val editable: Boolean = false)

/** One sheet of a spreadsheet: cell texts as displayed (formulas show their cached result). */
data class SheetModel(
    val name: String,
    val rows: List<List<String>>,
    val columnCount: Int,
    /** True when the sheet was larger than we show. */
    val truncated: Boolean = false,
    /** Column A is on the right. */
    val rtl: Boolean = false,
    /** How the cells look, in the shape of [rows]; null = plain. */
    val looks: List<List<CellLook?>> = emptyList(),
    val merged: List<CellRange> = emptyList(),
    /** Rows hidden in the file (by a filter, for example). */
    val hidden: Set<Int> = emptySet(),
) {
    fun look(r: Int, c: Int): CellLook? = looks.getOrNull(r)?.getOrNull(c)
}

/** HTML for printing documents, slides and spreadsheets. Every block gets dir="auto" for Hebrew. */
object OfficeHtml {
    private fun img(p: DocBlock.Picture): String {
        val mime = p.mime ?: "image/png"
        return "<img src=\"data:$mime;base64," + Base64.getEncoder().encodeToString(p.bytes) + "\">"
    }

    private fun runs(runs: List<DocRun>): String = buildString {
        for (r in runs) {
            var t = HtmlExport.escape(r.text).replace("\n", "<br>")
            if (r.bold) t = "<b>$t</b>"
            if (r.italic) t = "<i>$t</i>"
            if (r.underline) t = "<u>$t</u>"
            if (r.strike) t = "<s>$t</s>"
            val css = listOfNotNull(r.size?.let { "font-size:${it}pt" }, r.color?.let { "color:#$it" })
            if (css.isNotEmpty()) t = "<span style=\"${css.joinToString(";")}\">$t</span>"
            if (r.link != null && !r.link.startsWith("#")) t = "<a href=\"${HtmlExport.escape(r.link)}\">$t</a>"
            append(t)
        }
    }

    private fun table(rows: List<List<String>>): String = buildString {
        append("<table>")
        for (row in rows) {
            append("<tr>")
            for (c in row) append("<td dir=\"auto\">").append(HtmlExport.escape(c)).append("</td>")
            append("</tr>")
        }
        append("</table>")
    }

    fun document(title: String, blocks: List<DocBlock>): String = wrap(title, buildString {
        for (b in blocks) when (b) {
            is DocBlock.Para -> {
                val tag = if (b.heading in 1..6) "h${b.heading}" else "p"
                val prefix = b.listPrefix?.let { HtmlExport.escape(it) + " " } ?: ""
                val css = listOfNotNull(
                    if (b.listLevel > 0 || b.listPrefix != null) "margin-inline-start:${(b.listLevel + 1) * 20}px" else null,
                    when (b.align) { ParaAlign.CENTER -> "text-align:center"; ParaAlign.END -> "text-align:end"; ParaAlign.JUSTIFY -> "text-align:justify"; ParaAlign.START -> null },
                )
                val indent = if (css.isEmpty()) "" else " style=\"${css.joinToString(";")}\""
                append("<$tag dir=\"auto\"$indent>").append(prefix).append(runs(b.runs)).append("</$tag>\n")
            }
            is DocBlock.Table -> append(table(b.rows))
            is DocBlock.Picture -> append("<p>").append(img(b)).append("</p>")
        }
    })

    fun slides(title: String, slides: List<SlideModel>): String = wrap(title, buildString {
        for (s in slides) {
            append("<div class=\"slide\">")
            s.title?.let { append("<h2 dir=\"auto\">").append(HtmlExport.escape(it)).append("</h2>") }
            for (box in s.boxes) {
                if (box.isTitle) continue
                for (p in box.paragraphs) append("<p dir=\"auto\">").append(HtmlExport.escape(p)).append("</p>")
            }
            s.tables.forEach { append(table(it)) }
            s.pictures.forEach { append("<p>").append(img(it)).append("</p>") }
            append("</div>")
        }
    }, ".slide { border: 1px solid #999; padding: 12px; margin-bottom: 16px; page-break-inside: avoid; }")

    /** A sheet with its cells' looks and merged cells, without the hidden rows. */
    private fun sheet(s: SheetModel): String = buildString {
        append("<table>")
        s.rows.forEachIndexed { r, row ->
            if (r in s.hidden) return@forEachIndexed
            append("<tr>")
            row.forEachIndexed cells@{ c, text ->
                val m = s.merged.firstOrNull { (r to c) in it }
                if (m != null && (m.row1 != r || m.col1 != c)) return@cells
                val l = s.look(r, c)
                val css = listOfNotNull(
                    l?.fill?.let { "background:#$it" }, l?.color?.let { "color:#$it" }, if (l?.bold == true) "font-weight:bold" else null,
                    if (l?.italic == true) "font-style:italic" else null, if (l?.underline == true) "text-decoration:underline" else null,
                    l?.size?.let { "font-size:${it}pt" }, l?.align?.let { "text-align:${it.name.lowercase()}" },
                )
                append("<td dir=\"auto\"")
                if (m != null) append(" colspan=\"${m.cols.count()}\" rowspan=\"${m.rows.count { it !in s.hidden }}\"")
                if (css.isNotEmpty()) append(" style=\"${css.joinToString(";")}\"")
                append(">").append(HtmlExport.escape(text)).append("</td>")
            }
            append("</tr>")
        }
        append("</table>")
    }

    fun sheets(title: String, sheets: List<SheetModel>): String = wrap(title, buildString {
        for (s in sheets) {
            append("<h3 dir=\"auto\">").append(HtmlExport.escape(s.name)).append("</h3>")
            if (s.rtl) append("<div dir=\"rtl\">").append(sheet(s)).append("</div>") else append(sheet(s))
        }
    })

    private fun wrap(title: String, body: String, css: String = "") = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><title>${HtmlExport.escape(title)}</title>
        <style>body{font-family:sans-serif;font-size:12pt;margin:16px}table{border-collapse:collapse;margin:8px 0}
        td{border:1px solid #888;padding:4px 6px;font-size:10pt;vertical-align:top}img{max-width:100%}$css</style>
        </head><body>$body</body></html>
    """.trimIndent()
}
