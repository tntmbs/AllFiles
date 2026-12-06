package com.allfiles.app.files.office

import org.apache.poi.xwpf.usermodel.UnderlinePatterns
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFTable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.IdentityHashMap

/**
 * Reads .docx files into [DocBlock]s and writes simple edits back.
 *
 * Editing is deliberately careful: only paragraphs the user changed are rewritten, everything else
 * (tables, pictures, headers, styles, comments...) is left exactly as it was. A changed paragraph keeps the
 * formatting of its first run (font, size, colour) plus bold / italic / underline per character.
 */
object DocxIO {

    fun read(bytes: ByteArray): List<DocBlock> = XWPFDocument(ByteArrayInputStream(bytes)).use { doc -> blocks(doc) }

    private fun blocks(doc: XWPFDocument): List<DocBlock> {
        val index = IdentityHashMap<XWPFParagraph, Int>()
        doc.paragraphs.forEachIndexed { i, p -> index[p] = i }
        val counters = HashMap<String, IntArray>()
        val out = ArrayList<DocBlock>()
        for (element in doc.bodyElements) {
            when (element) {
                is XWPFParagraph -> {
                    val pictures = element.runs.flatMap { r -> r.embeddedPictures.mapNotNull { it.pictureData } }
                    val runs = element.runs.map { r ->
                        DocRun(
                            text = r.toString(),
                            bold = r.isBold,
                            italic = r.isItalic,
                            underline = r.underline != UnderlinePatterns.NONE,
                        )
                    }
                    val text = runs.joinToString("") { it.text }
                    val editable = isEditable(element)
                    if (text.isNotEmpty() || pictures.isEmpty()) {
                        out.add(
                            DocBlock.Para(
                                runs = RtfParser.mergeRuns(runs.ifEmpty { listOf(DocRun(element.text)) }),
                                heading = headingLevel(doc, element),
                                listPrefix = listPrefix(element, counters),
                                listLevel = element.numIlvl?.toInt() ?: 0,
                                editIndex = if (editable) index[element] else null,
                            ),
                        )
                    }
                    pictures.forEach { out.add(DocBlock.Picture(it.data, it.packagePart?.contentType)) }
                }
                is XWPFTable -> out.add(DocBlock.Table(element.rows.map { row -> row.tableCells.map { it.text } }))
                else -> {}
            }
        }
        return out
    }

    /** A paragraph can be edited when it only holds plain runs of text (no links, fields, pictures...). */
    fun isEditable(p: XWPFParagraph): Boolean {
        val ctp = p.ctp
        if (ctp.sizeOfHyperlinkArray() > 0 || ctp.sizeOfFldSimpleArray() > 0 || ctp.sizeOfSdtArray() > 0 ||
            ctp.sizeOfSmartTagArray() > 0 || ctp.sizeOfCustomXmlArray() > 0 || ctp.sizeOfOMathArray() > 0 ||
            ctp.sizeOfOMathParaArray() > 0 || ctp.sizeOfInsArray() > 0 || ctp.sizeOfDelArray() > 0
        ) return false
        return ctp.rList.all { r ->
            r.sizeOfDrawingArray() == 0 && r.sizeOfPictArray() == 0 && r.sizeOfObjectArray() == 0 &&
                r.sizeOfFldCharArray() == 0 && r.sizeOfInstrTextArray() == 0 && r.sizeOfFootnoteReferenceArray() == 0 &&
                r.sizeOfEndnoteReferenceArray() == 0 && r.sizeOfCommentReferenceArray() == 0
        }
    }

    private val HEADING = Regex("(?i)heading\\s*(\\d)")

    private fun headingLevel(doc: XWPFDocument, p: XWPFParagraph): Int {
        val id = p.styleID ?: return 0
        val name = runCatching { doc.styles?.getStyle(id)?.name }.getOrNull() ?: id
        if (name.equals("Title", ignoreCase = true)) return 1
        return (HEADING.find(name) ?: HEADING.find(id))?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 6) ?: 0
    }

    private fun listPrefix(p: XWPFParagraph, counters: HashMap<String, IntArray>): String? {
        val numId = p.numID ?: return null
        val level = (p.numIlvl?.toInt() ?: 0).coerceIn(0, 8)
        val fmt = runCatching { p.numFmt }.getOrNull() ?: return "•"
        if (fmt == "bullet" || fmt == "none") return if (fmt == "none") null else "•"
        val c = counters.getOrPut(numId.toString()) { IntArray(9) }
        c[level]++
        for (deeper in level + 1 until 9) c[deeper] = 0
        val n = c[level]
        return when (fmt) {
            "lowerLetter" -> ('a' + (n - 1) % 26) + "."
            "upperLetter" -> ('A' + (n - 1) % 26) + "."
            "lowerRoman" -> roman(n).lowercase() + "."
            "upperRoman" -> roman(n) + "."
            else -> "$n."
        }
    }

    private fun roman(n: Int): String {
        var x = n
        val sb = StringBuilder()
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        for (i in v.indices) while (x >= v[i]) { x -= v[i]; sb.append(s[i]) }
        return sb.toString()
    }

    // ------------------------------------------------------------------------------------------ writing

    /**
     * One paragraph in the editor. [origIndex] is its index in the original document's paragraph list, or
     * null for a new paragraph. [changed] tells the writer to rewrite it.
     */
    data class EditPara(
        val origIndex: Int?,
        val text: String,
        val bold: BooleanArray,
        val italic: BooleanArray,
        val underline: BooleanArray,
        val changed: Boolean,
    )

    /**
     * Applies the editor's paragraphs to the original document and returns the new file.
     * [edits] lists the editable paragraphs in order; original editable paragraphs that are missing were deleted.
     * [editableOriginals] are the indexes of all paragraphs the editor showed as editable.
     */
    fun write(original: ByteArray, edits: List<EditPara>, editableOriginals: Set<Int>): ByteArray {
        XWPFDocument(ByteArrayInputStream(original)).use { doc ->
            val paras = doc.paragraphs.toList()
            // 1. Rewrite changed paragraphs and insert new ones after their anchor.
            var anchor: XWPFParagraph? = null
            for (e in edits) {
                if (e.origIndex != null) {
                    val p = paras.getOrNull(e.origIndex) ?: continue
                    if (e.changed) rewrite(p, e)
                    anchor = p
                } else {
                    val p = insertAfter(doc, anchor, paras.firstOrNull()) ?: continue
                    anchor?.let { copyParagraphLook(it, p) }
                    rewrite(p, e)
                    anchor = p
                }
            }
            // 2. Delete removed paragraphs.
            val kept = edits.mapNotNull { it.origIndex }.toSet()
            for (i in editableOriginals) {
                if (i in kept) continue
                val p = paras.getOrNull(i) ?: continue
                val pos = doc.getPosOfParagraph(p)
                if (pos >= 0) doc.removeBodyElement(pos)
            }
            val out = ByteArrayOutputStream()
            doc.write(out)
            return out.toByteArray()
        }
    }

    private fun insertAfter(doc: XWPFDocument, anchor: XWPFParagraph?, first: XWPFParagraph?): XWPFParagraph? {
        if (anchor == null) {
            if (first == null) return doc.createParagraph()
            val cursor = first.ctp.newCursor()
            return try { doc.insertNewParagraph(cursor) } finally { cursor.dispose() }
        }
        val cursor = anchor.ctp.newCursor()
        try {
            if (cursor.toNextSibling()) return doc.insertNewParagraph(cursor) ?: doc.createParagraph()
        } finally {
            cursor.dispose()
        }
        return doc.createParagraph()
    }

    private fun copyParagraphLook(from: XWPFParagraph, to: XWPFParagraph) {
        val ppr = from.ctp.pPr ?: return
        // Don't copy heading styles to the new paragraph: users expect "new paragraph" to be body text.
        val style = ppr.pStyle?.getVal()
        if (style != null && HEADING.containsMatchIn(style)) return
        to.ctp.pPr = ppr.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr
    }

    private fun rewrite(p: XWPFParagraph, e: EditPara) {
        val first = p.runs.firstOrNull()
        val baseRpr = first?.ctr?.rPr?.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr?
        val baseBold = first?.isBold ?: false
        val baseItalic = first?.isItalic ?: false
        val baseUnderline = (first?.underline ?: UnderlinePatterns.NONE) != UnderlinePatterns.NONE
        for (i in p.runs.size - 1 downTo 0) p.removeRun(i)
        // Also drop leftover proofing / bookmark marks between runs: harmless, but keep the XML tidy.
        var start = 0
        val text = e.text
        while (start < text.length) {
            var end = start + 1
            while (end < text.length && e.bold.at(end) == e.bold.at(start) && e.italic.at(end) == e.italic.at(start) &&
                e.underline.at(end) == e.underline.at(start)
            ) end++
            val r = p.createRun()
            if (baseRpr != null) r.ctr.rPr = baseRpr.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr
            val b = e.bold.at(start)
            val it = e.italic.at(start)
            val u = e.underline.at(start)
            if (b != baseBold) r.isBold = b
            if (it != baseItalic) r.isItalic = it
            if (u != baseUnderline) r.underline = if (u) UnderlinePatterns.SINGLE else UnderlinePatterns.NONE
            setRunText(r, text.substring(start, end))
            start = end
        }
    }

    private fun BooleanArray.at(i: Int) = i in indices && this[i]

    /** Writes text into a run, turning "\n" into line breaks and "\t" into tabs. */
    private fun setRunText(r: org.apache.poi.xwpf.usermodel.XWPFRun, text: String) {
        val lines = text.split('\n')
        lines.forEachIndexed { li, line ->
            if (li > 0) r.addBreak()
            val parts = line.split('\t')
            parts.forEachIndexed { pi, part ->
                if (pi > 0) r.addTab()
                if (part.isNotEmpty()) r.setText(part, r.ctr.sizeOfTArray())
            }
        }
    }
}
