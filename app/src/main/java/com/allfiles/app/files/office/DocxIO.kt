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
        val tableIndex = IdentityHashMap<XWPFTable, Int>()
        doc.tables.forEachIndexed { i, t -> tableIndex[t] = i }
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
                is XWPFTable -> out.add(
                    DocBlock.Table(
                        element.rows.map { row -> row.tableCells.map { it.text } },
                        editIndex = if (isTableEditable(element)) tableIndex[element] else null,
                    ),
                )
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

    /**
     * A table's cells can be edited when every cell holds one plain paragraph (no pictures, links, nested
     * tables or cells merged downwards), so rewriting a cell's text can't lose anything else.
     */
    fun isTableEditable(t: XWPFTable): Boolean = t.rows.isNotEmpty() && t.rows.all { row ->
        row.tableCells.isNotEmpty() && row.tableCells.all { c ->
            c.paragraphs.size == 1 && c.tables.isEmpty() && c.bodyElements.size == 1 &&
                c.ctTc.tcPr?.vMerge == null && isEditable(c.paragraphs[0])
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
        /** New paragraph style: 0 = body text, 1..3 = heading; null = leave the style as it is. */
        val heading: Int? = null,
    )

    /** One row of an edited table: [origRow] is its index in the original table, or null for a new row. */
    data class EditRow(val origRow: Int?, val cells: List<String>, val changed: Boolean)

    /** An edited table ([origIndex] among the body tables). Rows missing from [rows] were deleted; new rows go last. */
    data class EditTable(val origIndex: Int, val rows: List<EditRow>)

    /**
     * Applies the editor's paragraphs to the original document and returns the new file.
     * [edits] lists the editable paragraphs in order; original editable paragraphs that are missing were deleted.
     * [editableOriginals] are the indexes of all paragraphs the editor showed as editable.
     */
    fun write(original: ByteArray, edits: List<EditPara>, editableOriginals: Set<Int>, tables: List<EditTable> = emptyList()): ByteArray {
        XWPFDocument(ByteArrayInputStream(original)).use { doc ->
            val paras = doc.paragraphs.toList()
            val docTables = doc.tables.toList()
            // 0. Tables first: they don't move paragraphs around.
            for (et in tables) docTables.getOrNull(et.origIndex)?.let { writeTable(it, et) }
            // 1. Rewrite changed paragraphs and insert new ones after their anchor.
            var anchor: XWPFParagraph? = null
            for (e in edits) {
                if (e.origIndex != null) {
                    val p = paras.getOrNull(e.origIndex) ?: continue
                    if (e.changed) rewrite(p, e)
                    e.heading?.let { setHeading(doc, p, it) }
                    anchor = p
                } else {
                    val p = insertAfter(doc, anchor, paras.firstOrNull()) ?: continue
                    anchor?.let { copyParagraphLook(it, p) }
                    rewrite(p, e)
                    e.heading?.let { setHeading(doc, p, it) }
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

    private fun writeTable(t: XWPFTable, et: EditTable) {
        val origRows = t.rows.toList()
        if (origRows.isEmpty()) return
        // A Word table must keep at least one row.
        if (et.rows.isEmpty()) return
        val template = origRows.last().ctRow.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow
        for (er in et.rows) {
            val row = er.origRow?.let { origRows.getOrNull(it) } ?: continue
            if (!er.changed) continue
            row.tableCells.forEachIndexed { ci, c ->
                val text = er.cells.getOrElse(ci) { "" }
                if (c.text != text) c.paragraphs.firstOrNull()?.let { rewritePlain(it, text) }
            }
        }
        val kept = et.rows.mapNotNull { it.origRow }.toSet()
        for (i in origRows.indices.reversed()) if (i !in kept) t.removeRow(i)
        for (er in et.rows) {
            if (er.origRow != null) continue
            // Fill a copy of the last row before adding it: POI copies the row's XML into the table.
            val newRow = org.apache.poi.xwpf.usermodel.XWPFTableRow(
                template.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRow, t,
            )
            newRow.tableCells.forEachIndexed { ci, c -> c.paragraphs.firstOrNull()?.let { rewritePlain(it, er.cells.getOrElse(ci) { "" }) } }
            t.addRow(newRow)
        }
    }

    /** Replaces a paragraph's text, keeping the look of its first run. */
    private fun rewritePlain(p: XWPFParagraph, text: String) {
        val first = p.runs.firstOrNull()
        val b = first?.isBold == true
        val i = first?.isItalic == true
        val u = (first?.underline ?: UnderlinePatterns.NONE) != UnderlinePatterns.NONE
        rewrite(p, EditPara(null, text, BooleanArray(text.length) { b }, BooleanArray(text.length) { i }, BooleanArray(text.length) { u }, true))
    }

    /** 0 = body text (the style is removed), 1..6 = "heading N" (added to the document if it has none). */
    private fun setHeading(doc: XWPFDocument, p: XWPFParagraph, level: Int) {
        if (level <= 0) {
            p.ctp.pPr?.let { if (it.isSetPStyle) it.unsetPStyle() }
            return
        }
        p.style = headingStyleId(doc, level.coerceIn(1, 6))
    }

    private fun headingStyleId(doc: XWPFDocument, level: Int): String {
        val styles = doc.styles ?: doc.createStyles()
        val name = "heading $level"
        runCatching { styles.getStyleWithName(name) }.getOrNull()?.styleId?.let { return it }
        val id = "Heading$level"
        if (styles.styleExist(id)) return id
        val ct = org.openxmlformats.schemas.wordprocessingml.x2006.main.CTStyle.Factory.newInstance()
        ct.styleId = id
        ct.addNewName().setVal(name)
        ct.type = org.openxmlformats.schemas.wordprocessingml.x2006.main.STStyleType.PARAGRAPH
        ct.addNewQFormat()
        val ppr = ct.addNewPPr()
        ppr.addNewKeepNext()
        ppr.addNewOutlineLvl().setVal(java.math.BigInteger.valueOf(level - 1L))
        val rpr = ct.addNewRPr()
        rpr.addNewB()
        // Half-points: 16pt, 14pt, 13pt, 12pt...
        val half = when (level) { 1 -> 32L; 2 -> 28L; 3 -> 26L; else -> 24L }
        rpr.addNewSz().setVal(java.math.BigInteger.valueOf(half))
        rpr.addNewSzCs().setVal(java.math.BigInteger.valueOf(half))
        styles.addStyle(org.apache.poi.xwpf.usermodel.XWPFStyle(ct, styles))
        return id
    }

    // ------------------------------------------------------------------------------------------ new file

    /**
     * Builds a new Word file from [blocks] (used to edit .doc, OpenDocument and RTF files as a Word copy).
     * Keeps text, bold / italic / underline, headings, list markers (as text), tables and pictures.
     */
    fun create(blocks: List<DocBlock>): ByteArray = XWPFDocument().use { doc ->
        for (b in blocks) when (b) {
            is DocBlock.Para -> {
                val p = doc.createParagraph()
                if (b.heading in 1..6) p.style = headingStyleId(doc, b.heading)
                if (isRtl(b.text)) (p.ctp.pPr ?: p.ctp.addNewPPr()).addNewBidi()
                b.listPrefix?.let { prefix -> setRunText(p.createRun(), "  ".repeat(b.listLevel.coerceIn(0, 8)) + prefix + " ") }
                for (r in b.runs) {
                    if (r.text.isEmpty()) continue
                    val run = p.createRun()
                    if (r.bold) run.isBold = true
                    if (r.italic) run.isItalic = true
                    if (r.underline) run.underline = UnderlinePatterns.SINGLE
                    setRunText(run, r.text)
                }
            }
            is DocBlock.Table -> {
                val cols = b.rows.maxOfOrNull { it.size } ?: 0
                if (b.rows.isNotEmpty() && cols > 0) {
                    val t = doc.createTable(b.rows.size, cols)
                    b.rows.forEachIndexed { ri, row ->
                        val cells = t.getRow(ri).tableCells
                        for (ci in 0 until cols) {
                            val text = row.getOrElse(ci) { "" }
                            val cp = cells.getOrNull(ci)?.paragraphs?.firstOrNull() ?: continue
                            if (isRtl(text)) (cp.ctp.pPr ?: cp.ctp.addNewPPr()).addNewBidi()
                            if (text.isNotEmpty()) setRunText(cp.createRun(), text)
                        }
                    }
                    // Keep tables apart (Word joins tables that touch).
                    doc.createParagraph()
                }
            }
            is DocBlock.Picture -> {
                val type = pictureType(b.mime, b.bytes)
                val p = doc.createParagraph()
                if (type != null) runCatching {
                    val (w, h) = ImageSize.of(b.bytes) ?: (400 to 300)
                    // At most 6 inches wide (pixels counted at 96 per inch).
                    val scale = minOf(1.0, 576.0 / w.coerceAtLeast(1))
                    p.createRun().addPicture(
                        ByteArrayInputStream(b.bytes), type, "picture",
                        org.apache.poi.util.Units.pixelToEMU((w * scale).toInt().coerceAtLeast(1)),
                        org.apache.poi.util.Units.pixelToEMU((h * scale).toInt().coerceAtLeast(1)),
                    )
                }
            }
        }
        if (doc.bodyElements.isEmpty()) doc.createParagraph()
        val out = ByteArrayOutputStream()
        doc.write(out)
        out.toByteArray()
    }

    private fun isRtl(text: String): Boolean {
        for (ch in text) {
            when (Character.getDirectionality(ch)) {
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            }
        }
        return false
    }

    private fun pictureType(mime: String?, bytes: ByteArray): org.apache.poi.common.usermodel.PictureType? {
        val m = mime?.lowercase().orEmpty()
        return when {
            "png" in m || ImageSize.isPng(bytes) -> org.apache.poi.common.usermodel.PictureType.PNG
            "jpeg" in m || "jpg" in m || ImageSize.isJpeg(bytes) -> org.apache.poi.common.usermodel.PictureType.JPEG
            "gif" in m -> org.apache.poi.common.usermodel.PictureType.GIF
            "bmp" in m -> org.apache.poi.common.usermodel.PictureType.BMP
            "emf" in m -> org.apache.poi.common.usermodel.PictureType.EMF
            "wmf" in m -> org.apache.poi.common.usermodel.PictureType.WMF
            "tif" in m -> org.apache.poi.common.usermodel.PictureType.TIFF
            else -> null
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

    /** Drops characters XML can't hold (control characters, lone surrogates), which would make saving fail. */
    fun xmlSafe(text: String): String {
        if (text.none { (it < ' ' && it != '\t' && it != '\n') || it == '\uFFFE' || it == '\uFFFF' || it.isSurrogate() }) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> { sb.append(c).append(text[i + 1]); i++ }
                c.isSurrogate() -> {}
                c == '\r' -> sb.append('\n')
                c < ' ' && c != '\t' && c != '\n' -> {}
                c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** Writes text into a run, turning "\n" into line breaks and "\t" into tabs. */
    private fun setRunText(r: org.apache.poi.xwpf.usermodel.XWPFRun, text: String) {
        val lines = xmlSafe(text).split('\n')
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
