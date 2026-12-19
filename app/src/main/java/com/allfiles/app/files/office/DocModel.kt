package com.allfiles.app.files.office

import com.allfiles.app.files.HtmlExport
import java.util.Base64

/** A run of text with simple formatting. */
data class DocRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
)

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
)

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
                val indent = if (b.listLevel > 0 || b.listPrefix != null) " style=\"margin-inline-start:${(b.listLevel + 1) * 20}px\"" else ""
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

    fun sheets(title: String, sheets: List<SheetModel>): String = wrap(title, buildString {
        for (s in sheets) {
            append("<h3 dir=\"auto\">").append(HtmlExport.escape(s.name)).append("</h3>")
            if (s.rtl) append("<div dir=\"rtl\">").append(table(s.rows)).append("</div>") else append(table(s.rows))
        }
    })

    private fun wrap(title: String, body: String, css: String = "") = """
        <!DOCTYPE html><html><head><meta charset="utf-8"><title>${HtmlExport.escape(title)}</title>
        <style>body{font-family:sans-serif;font-size:12pt;margin:16px}table{border-collapse:collapse;margin:8px 0}
        td{border:1px solid #888;padding:4px 6px;font-size:10pt;vertical-align:top}img{max-width:100%}$css</style>
        </head><body>$body</body></html>
    """.trimIndent()
}
