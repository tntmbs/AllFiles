package com.allfiles.app.files.office

import org.apache.poi.xwpf.usermodel.IBodyElement
import org.apache.poi.xwpf.usermodel.ParagraphAlignment
import org.apache.poi.xwpf.usermodel.UnderlinePatterns
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun
import org.apache.poi.xwpf.usermodel.XWPFParagraph
import org.apache.poi.xwpf.usermodel.XWPFRun
import org.apache.poi.xwpf.usermodel.XWPFTable
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTAbstractNum
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTRPr
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STNumberFormat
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

    fun read(bytes: ByteArray): List<DocBlock> = readPlaced(bytes).map { it.block }

    /** A block and its place in the document's body (a paragraph with a picture gives two blocks with one place). */
    data class Placed(val block: DocBlock, val body: Int)

    fun readPlaced(bytes: ByteArray): List<Placed> = XWPFDocument(ByteArrayInputStream(bytes)).use { doc -> blocks(doc) }

    private fun look(r: XWPFRun, src: Int): DocRun = DocRun(
        text = r.toString(),
        bold = r.isBold,
        italic = r.isItalic,
        underline = r.underline != UnderlinePatterns.NONE,
        strike = r.isStrikeThrough,
        size = r.fontSizeAsDouble?.toFloat(),
        color = r.color?.uppercase()?.takeIf { it != "AUTO" && it.length == 6 },
        link = (r as? XWPFHyperlinkRun)?.let { h -> h.anchor?.takeIf { it.isNotEmpty() }?.let { "#$it" } ?: runCatching { h.getHyperlink(h.document)?.url }.getOrNull() },
        src = src,
    )

    private fun alignOf(p: XWPFParagraph): ParaAlign = when (p.alignment) {
        ParagraphAlignment.CENTER -> ParaAlign.CENTER
        ParagraphAlignment.RIGHT, ParagraphAlignment.END -> ParaAlign.END
        ParagraphAlignment.BOTH, ParagraphAlignment.DISTRIBUTE -> ParaAlign.JUSTIFY
        else -> ParaAlign.START
    }

    private fun blocks(doc: XWPFDocument): List<Placed> {
        val index = IdentityHashMap<XWPFParagraph, Int>()
        doc.paragraphs.forEachIndexed { i, p -> index[p] = i }
        val tableIndex = IdentityHashMap<XWPFTable, Int>()
        doc.tables.forEachIndexed { i, t -> tableIndex[t] = i }
        val counters = HashMap<String, IntArray>()
        val out = ArrayList<Placed>()
        for ((place, element) in doc.bodyElements.withIndex()) {
            fun MutableList<Placed>.add(b: DocBlock) = add(Placed(b, place))
            when (element) {
                is XWPFParagraph -> {
                    val pictures = element.runs.flatMap { r -> r.embeddedPictures.mapNotNull { it.pictureData } }
                    val runs = element.runs.mapIndexed { i, r -> look(r, i) }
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
                                align = alignOf(element),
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

    /** A paragraph can be edited when it only holds plain runs of text and links (no fields, pictures...). */
    fun isEditable(p: XWPFParagraph): Boolean {
        val ctp = p.ctp
        if (ctp.sizeOfFldSimpleArray() > 0 || ctp.sizeOfSdtArray() > 0 ||
            ctp.sizeOfSmartTagArray() > 0 || ctp.sizeOfCustomXmlArray() > 0 || ctp.sizeOfOMathArray() > 0 ||
            ctp.sizeOfOMathParaArray() > 0 || ctp.sizeOfInsArray() > 0 || ctp.sizeOfDelArray() > 0
        ) return false
        val linksPlain = ctp.hyperlinkList.all { h ->
            // Only a plain web address or a place in the document: a link's other settings would be lost.
            h.sizeOfHyperlinkArray() == 0 && h.sizeOfFldSimpleArray() == 0 && h.sizeOfSdtArray() == 0 && h.sizeOfInsArray() == 0 && h.sizeOfDelArray() == 0 &&
                h.sizeOfSmartTagArray() == 0 && (h.anchor.isNullOrEmpty() != h.id.isNullOrEmpty())
        }
        return linksPlain && (ctp.rList + ctp.hyperlinkList.flatMap { it.rList }).all { r ->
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
        val numId = p.numID?.takeIf { it.signum() > 0 } ?: return null // 0 = taken out of the style's list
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
     * null for a new paragraph. [looks] has the look of every letter. [changed] tells the writer to rewrite the text.
     */
    data class EditPara(
        val origIndex: Int?,
        val text: String,
        val looks: List<DocLook>,
        val changed: Boolean,
        /** New paragraph style: 0 = body text, 1..3 = heading; null = leave the style as it is. */
        val heading: Int? = null,
        /** New alignment, or null to leave it. */
        val align: ParaAlign? = null,
        /** New list marker, or null to leave it. */
        val list: ListKind? = null,
        val level: Int = 0,
    ) {
        constructor(origIndex: Int?, text: String, bold: BooleanArray, italic: BooleanArray, underline: BooleanArray, changed: Boolean, heading: Int? = null) :
            this(origIndex, text, text.indices.map { DocLook(bold[it], italic[it], underline[it]) }, changed, heading)
    }

    /** The document's body as the editor shows it, top to bottom. */
    sealed interface BodyItem {
        data class Para(val edit: EditPara) : BodyItem
        /** Something that stays as it is (or a table changed through [EditTable]), by its place in the body. */
        data class Kept(val body: Int) : BodyItem
        /** [width] is the part of the page's width it takes (0..1). */
        class NewPicture(val bytes: ByteArray, val mime: String?, val width: Float) : BodyItem
        class NewTable(val rows: List<List<String>>) : BodyItem
    }

    /** One row of an edited table: [origRow] is its index in the original table, or null for a new row. */
    data class EditRow(val origRow: Int?, val cells: List<String>, val changed: Boolean)

    /** An edited table ([origIndex] among the body tables). Rows missing from [rows] were deleted; new rows go last. */
    data class EditTable(val origIndex: Int, val rows: List<EditRow>)

    /** Changes only paragraphs and tables; see the other [write]. */
    fun write(original: ByteArray, edits: List<EditPara>, editableOriginals: Set<Int>, tables: List<EditTable> = emptyList()): ByteArray =
        writeBody(original, edits.map { BodyItem.Para(it) }, editableOriginals, tables)

    /**
     * Applies the editor's content to the original document and returns the new file.
     * [items] is the body in order; original editable paragraphs that are missing were deleted.
     * [editableOriginals] are the indexes of all paragraphs the editor showed as editable.
     */
    fun writeBody(original: ByteArray, items: List<BodyItem>, editableOriginals: Set<Int>, tables: List<EditTable> = emptyList()): ByteArray {
        XWPFDocument(ByteArrayInputStream(original)).use { doc ->
            val paras = doc.paragraphs.toList()
            val body = doc.bodyElements.toList()
            val docTables = doc.tables.toList()
            // 0. Tables first: they don't move paragraphs around.
            for (et in tables) docTables.getOrNull(et.origIndex)?.let { writeTable(it, et) }
            // 1. Rewrite changed paragraphs and put new things after the one before them.
            var anchor: IBodyElement? = null
            var lastPara: XWPFParagraph? = null
            for (item in items) when (item) {
                is BodyItem.Kept -> body.getOrNull(item.body)?.let { anchor = it }
                is BodyItem.Para -> {
                    val e = item.edit
                    val p = if (e.origIndex != null) paras.getOrNull(e.origIndex) ?: continue else insertAfter(doc, anchor)
                    if (e.origIndex == null) lastPara?.let { copyParagraphLook(it, p) }
                    if (e.changed) rewrite(p, e)
                    e.heading?.let { setHeading(doc, p, it) }
                    e.align?.let { p.alignment = when (it) { ParaAlign.START -> ParagraphAlignment.LEFT; ParaAlign.CENTER -> ParagraphAlignment.CENTER; ParaAlign.END -> ParagraphAlignment.RIGHT; ParaAlign.JUSTIFY -> ParagraphAlignment.BOTH } }
                    e.list?.let { setList(doc, p, it, e.level, anchor as? XWPFParagraph) }
                    anchor = p
                    lastPara = p
                }
                is BodyItem.NewPicture -> insertAfter(doc, anchor).let { p -> addPicture(p, item.bytes, item.mime, item.width); anchor = p }
                is BodyItem.NewTable -> anchor = insertTable(doc, anchor, item.rows)
            }
            // 2. Delete removed paragraphs.
            val kept = items.mapNotNull { (it as? BodyItem.Para)?.edit?.origIndex }.toSet()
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

    /** A cursor right after [anchor], or at the start of the body; null when there is nothing after it. */
    private fun <T> at(doc: XWPFDocument, anchor: IBodyElement?, block: (org.apache.xmlbeans.XmlCursor) -> T?): T? {
        fun xml(e: IBodyElement): org.apache.xmlbeans.XmlObject? = when (e) { is XWPFParagraph -> e.ctp; is XWPFTable -> e.ctTbl; else -> null }
        val from = anchor?.let(::xml) ?: doc.bodyElements.firstNotNullOfOrNull(::xml) ?: return null
        val cursor = from.newCursor()
        return try { if (anchor == null || cursor.toNextSibling()) block(cursor) else null } finally { cursor.dispose() }
    }

    private fun insertAfter(doc: XWPFDocument, anchor: IBodyElement?): XWPFParagraph =
        at(doc, anchor) { doc.insertNewParagraph(it) } ?: doc.createParagraph()

    private fun insertTable(doc: XWPFDocument, anchor: IBodyElement?, rows: List<List<String>>): XWPFTable {
        val cols = rows.maxOf { it.size }
        val t = at(doc, anchor) { doc.insertNewTbl(it) } ?: doc.createTable()
        if (t.ctTbl.tblPr?.isSetTblBorders != true) {
            for (set in listOf(t::setTopBorder, t::setBottomBorder, t::setLeftBorder, t::setRightBorder, t::setInsideHBorder, t::setInsideVBorder)) set(XWPFTable.XWPFBorderType.SINGLE, 4, 0, "808080")
        }
        t.setWidth("100%")
        if (rows.any { row -> row.any { isRtl(it) } }) (t.ctTbl.tblPr ?: t.ctTbl.addNewTblPr()).let { if (!it.isSetBidiVisual) it.addNewBidiVisual() }
        rows.forEachIndexed { r, cells ->
            val row = t.getRow(r) ?: t.createRow()
            while (row.tableCells.size < cols) row.addNewTableCell()
            for (c in 0 until cols) {
                val text = cells.getOrElse(c) { "" }
                val p = row.getCell(c).paragraphs.firstOrNull() ?: row.getCell(c).addParagraph()
                if (isRtl(text)) (p.ctp.pPr ?: p.ctp.addNewPPr()).let { if (!it.isSetBidi) it.addNewBidi() }
                if (text.isNotEmpty()) setRunText(p.createRun(), text)
            }
        }
        return t
    }

    private fun addPicture(p: XWPFParagraph, bytes: ByteArray, mime: String?, width: Float) {
        val type = pictureType(mime, bytes) ?: throw IllegalArgumentException("picture type")
        val (w, h) = ImageSize.of(bytes) ?: (400 to 300)
        val shown = 6.0 * 914400 * width.coerceIn(0.05f, 1f) // the text is about 6 inches wide
        p.createRun().addPicture(ByteArrayInputStream(bytes), type, "picture", shown.toInt(), (shown * h / w.coerceAtLeast(1)).toInt().coerceAtLeast(1))
    }

    /** Makes [p] a list item, or a normal paragraph. It joins the list of the paragraph [before] it if that is the same kind. */
    private fun setList(doc: XWPFDocument, p: XWPFParagraph, kind: ListKind, level: Int, before: XWPFParagraph?) {
        val ppr = p.ctp.pPr ?: p.ctp.addNewPPr()
        if (kind == ListKind.NONE) {
            // 0 = no list, also when the paragraph's style has one.
            if (ppr.isSetNumPr) ppr.unsetNumPr()
            ppr.addNewNumPr().addNewNumId().setVal(java.math.BigInteger.ZERO)
            return
        }
        fun isBullet(q: XWPFParagraph) = runCatching { q.numFmt }.getOrNull() == "bullet"
        val join = before?.takeIf { it.numID != null && it.numID.signum() > 0 && isBullet(it) == (kind == ListKind.BULLET) }?.numID
        val id = join ?: newList(doc, kind)
        if (ppr.isSetNumPr) ppr.unsetNumPr()
        ppr.addNewNumPr().let { n ->
            n.addNewIlvl().setVal(java.math.BigInteger.valueOf(level.toLong()))
            n.addNewNumId().setVal(id)
        }
        if (ppr.isSetInd) ppr.unsetInd() // the list has its own indents
    }

    /** Adds a new bulleted or numbered list to the document. Returns its number. */
    private fun newList(doc: XWPFDocument, kind: ListKind): java.math.BigInteger {
        val numbering = doc.numbering ?: doc.createNumbering()
        val ct = CTAbstractNum.Factory.newInstance()
        ct.abstractNumId = (numbering.abstractNums.mapNotNull { it.ctAbstractNum?.abstractNumId }.maxOrNull() ?: java.math.BigInteger.valueOf(-1)).add(java.math.BigInteger.ONE)
        for (i in 0..8) {
            val l = ct.addNewLvl()
            l.ilvl = java.math.BigInteger.valueOf(i.toLong())
            l.addNewStart().setVal(java.math.BigInteger.ONE)
            l.addNewNumFmt().setVal(if (kind == ListKind.BULLET) STNumberFormat.BULLET else STNumberFormat.DECIMAL)
            l.addNewLvlText().setVal(if (kind == ListKind.BULLET) "•" else "%${i + 1}.")
            l.addNewLvlJc().setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STJc.LEFT)
            l.addNewPPr().addNewInd().let { it.left = java.math.BigInteger.valueOf(720L * (i + 1)); it.hanging = java.math.BigInteger.valueOf(360) }
        }
        return numbering.addNum(numbering.addAbstractNum(org.apache.poi.xwpf.usermodel.XWPFAbstractNum(ct)))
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
        val look = p.runs.firstOrNull()?.let { look(it, 0).look } ?: DocLook()
        rewrite(p, EditPara(null, text, List(text.length) { look }, true))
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
                    if (r.strike) run.isStrikeThrough = true
                    r.size?.let { run.setFontSize(it.toDouble()) }
                    r.color?.let { run.color = it }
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

    private fun copyParagraphLook(from: XWPFParagraph, to: XWPFParagraph) {
        val ppr = from.ctp.pPr ?: return
        // Don't copy heading styles to the new paragraph: users expect "new paragraph" to be body text.
        val style = ppr.pStyle?.getVal()
        if (style != null && HEADING.containsMatchIn(style)) return
        val copy = ppr.copy() as org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr
        if (copy.isSetSectPr) copy.unsetSectPr() // a section must not end twice
        to.ctp.pPr = copy
    }

    private fun rewrite(p: XWPFParagraph, e: EditPara) {
        // The original runs' formatting: a letter keeps everything about its run that wasn't changed here.
        val oldLooks = p.runs.mapIndexed { i, r -> look(r, i).look }
        val oldRpr = p.runs.map { r -> r.ctr?.rPr?.copy() as CTRPr? }
        for (i in p.runs.size - 1 downTo 0) p.removeRun(i)
        for (i in p.ctp.sizeOfHyperlinkArray() - 1 downTo 0) p.ctp.removeHyperlink(i)
        // Also drop leftover proofing / bookmark marks between runs: harmless, but keep the XML tidy.
        var start = 0
        val text = e.text
        fun lookAt(i: Int) = e.looks.getOrNull(i) ?: DocLook()
        while (start < text.length) {
            val look = lookAt(start)
            var end = start + 1
            while (end < text.length && lookAt(end) == look) end++
            val src = look.src ?: 0
            val base = oldLooks.getOrNull(src) ?: DocLook()
            val r = when {
                look.link == null -> p.createRun()
                look.link.startsWith("#") -> {
                    val h = p.ctp.addNewHyperlink()
                    h.anchor = look.link.substring(1)
                    XWPFHyperlinkRun(h, h.addNewR(), p)
                }
                else -> p.createHyperlinkRun(look.link)
            }
            oldRpr.getOrNull(src)?.let { r.ctr.rPr = it.copy() as CTRPr }
            if (look.link == null && base.link != null) r.ctr.rPr?.let { rpr ->
                // No longer a link: without the blue and the line under it.
                while (rpr.sizeOfRStyleArray() > 0) rpr.removeRStyle(0)
                while (rpr.sizeOfColorArray() > 0) rpr.removeColor(0)
                while (rpr.sizeOfUArray() > 0) rpr.removeU(0)
            }
            val rtl = isRtl(text.substring(start, end))
            if (look.bold != base.bold) { r.isBold = look.bold; if (rtl) r.isComplexScriptBold = look.bold }
            if (look.italic != base.italic) { r.isItalic = look.italic; if (rtl) r.isComplexScriptItalic = look.italic }
            if (look.underline != base.underline) r.underline = if (look.underline) UnderlinePatterns.SINGLE else UnderlinePatterns.NONE
            if (look.strike != base.strike) r.isStrikeThrough = look.strike
            if (look.size != base.size) {
                val rpr = r.ctr.rPr ?: r.ctr.addNewRPr()
                while (rpr.sizeOfSzArray() > 0) rpr.removeSz(0)
                while (rpr.sizeOfSzCsArray() > 0) rpr.removeSzCs(0)
                look.size?.let { v ->
                    val half = java.math.BigInteger.valueOf(Math.round(v * 2.0))
                    rpr.addNewSz().setVal(half)
                    rpr.addNewSzCs().setVal(half)
                }
            }
            if (look.color != base.color || (look.link != null && base.link == null && look.color == null)) {
                val rpr = r.ctr.rPr ?: r.ctr.addNewRPr()
                while (rpr.sizeOfColorArray() > 0) rpr.removeColor(0)
                (look.color ?: if (look.link != null) "0563C1" else null)?.let { r.color = it }
            }
            if (look.link != null && base.link == null && !look.underline) r.underline = UnderlinePatterns.SINGLE
            setRunText(r, text.substring(start, end))
            start = end
        }
    }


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
