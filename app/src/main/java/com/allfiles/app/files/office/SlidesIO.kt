package com.allfiles.app.files.office

import org.apache.poi.openxml4j.opc.PackagingURIHelper
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.sl.usermodel.GroupShape
import org.apache.poi.sl.usermodel.PictureShape
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.sl.usermodel.Shape
import org.apache.poi.sl.usermodel.SimpleShape
import org.apache.poi.sl.usermodel.Slide
import org.apache.poi.sl.usermodel.SlideShow
import org.apache.poi.sl.usermodel.TableShape
import org.apache.poi.sl.usermodel.TextShape
import org.apache.poi.xslf.usermodel.SlideLayout
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFTable
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.apache.poi.openxml4j.opc.TargetMode
import org.apache.poi.xslf.usermodel.XSLFPictureData
import org.apache.poi.xslf.usermodel.XSLFRelation
import org.apache.xmlbeans.XmlObject
import org.apache.xmlbeans.XmlOptions
import org.openxmlformats.schemas.drawingml.x2006.main.CTTransform2D
import org.openxmlformats.schemas.presentationml.x2006.main.CTGraphicalObjectFrame
import org.openxmlformats.schemas.presentationml.x2006.main.CTPicture
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Reads .pptx and .ppt slides as text, tables, pictures and speaker notes (POI can't draw slides on
 * Android: it needs java.awt). In .pptx files the text boxes, table cells and existing notes can be
 * edited (each paragraph's text is replaced, keeping the look of its first run) and slides can be added,
 * copied, moved and deleted.
 *
 * Android has no java.awt.geom, and several POI calls use it (shape anchors, XSLFShape.copy, so also
 * importContent, createTable, createPicture and creating a notes slide). This file never calls them: it
 * copies and builds shapes as XML instead.
 */
object SlidesIO {

    fun read(bytes: ByteArray, pptx: Boolean): List<SlideModel> {
        val show: SlideShow<*, *> = if (pptx) XMLSlideShow(ByteArrayInputStream(bytes)) else HSLFSlideShow(ByteArrayInputStream(bytes))
        show.use { return slides(it) }
    }

    private fun textOf(shape: TextShape<*, *>): List<String> = shape.textParagraphs.map { p -> p.textRuns.joinToString("") { it.rawText ?: "" } }

    private val TEXT_PLACEHOLDERS = setOf(Placeholder.TITLE, Placeholder.CENTERED_TITLE, Placeholder.BODY, Placeholder.SUBTITLE, Placeholder.CONTENT)

    /** An empty title / body placeholder of a .pptx slide ("Click to add title"): listed so it can be filled in. */
    private fun isEmptyPlaceholder(shape: Shape<*, *>): Boolean =
        shape is XSLFTextShape && runCatching { shape.textType in TEXT_PLACEHOLDERS }.getOrDefault(false)

    /** Which text shapes a slide lists, in order. [read] and [write] must agree on it. */
    private fun listed(shape: Shape<*, *>): Boolean =
        shape is TextShape<*, *> && shape !is TableShape<*, *> && (textOf(shape).any { it.isNotBlank() } || isEmptyPlaceholder(shape))

    private fun slides(show: SlideShow<*, *>): List<SlideModel> = show.slides.mapIndexed { i, slide ->
        val shown = HashMap<Any, DocBlock.Picture>()
        val boxes = ArrayList<TextBoxModel>()
        val pictures = ArrayList<DocBlock.Picture>()
        val tables = ArrayList<List<List<String>>>()
        val tableEditable = ArrayList<Boolean>()
        var title: String? = null
        for (shape in flatten(slide.shapes)) {
            when {
                shape is TableShape<*, *> -> {
                    tables.add(List(shape.numberOfRows) { r -> List(shape.numberOfColumns) { c -> shape.getCell(r, c)?.text ?: "" } })
                    tableEditable.add(shape is XSLFTable && tableCellsEditable(shape))
                }
                shape is TextShape<*, *> && listed(shape) -> {
                    val paragraphs = textOf(shape)
                    val isTitle = runCatching {
                        shape.textPlaceholder?.name?.contains("TITLE") == true ||
                            (shape is XSLFTextShape && shape.textType in setOf(Placeholder.TITLE, Placeholder.CENTERED_TITLE))
                    }.getOrDefault(false)
                    if (isTitle && title == null && paragraphs.any { it.isNotBlank() }) title = paragraphs.joinToString(" ").trim()
                    boxes.add(TextBoxModel(paragraphs, isTitle = isTitle, editable = shape is XSLFTextShape))
                }
                shape is PictureShape<*, *> -> runCatching {
                    val data = shape.pictureData
                    pictures.add(DocBlock.Picture(data.data, data.contentType).also { shown[shape] = it })
                }
            }
        }
        if (title == null) title = runCatching { slide.title }.getOrNull()
        SlideModel(
            number = i + 1, title = title, boxes = boxes, pictures = pictures, tables = tables,
            notes = runCatching { notesText(slide) }.getOrNull(), tableEditable = tableEditable,
            shapes = (slide as? XSLFSlide)?.let { s -> runCatching { SlideShapes.read(s, textShapes(s), tableShapes(s), shown) }.getOrNull() }.orEmpty(),
            width = runCatching { show.pageSize.width.toFloat() }.getOrDefault(720f),
            height = runCatching { show.pageSize.height.toFloat() }.getOrDefault(540f),
        )
    }

    private fun tableCellsEditable(t: XSLFTable): Boolean = (0 until t.numberOfRows).all { r ->
        (0 until t.numberOfColumns).all { c -> val cell = t.getCell(r, c); cell == null || !cell.isMerged }
    }

    /** The text of a slide's speaker notes, without the slide-number box. */
    private fun notesText(slide: Slide<*, *>): String? {
        val notes = slide.notes ?: return null
        val parts = notes.shapes.mapNotNull { sh ->
            if (sh !is TextShape<*, *>) return@mapNotNull null
            val ph = runCatching { (sh as? SimpleShape<*, *>)?.placeholder }.getOrNull()
            if (ph == Placeholder.SLIDE_NUMBER || ph == Placeholder.SLIDE_IMAGE || ph == Placeholder.HEADER ||
                ph == Placeholder.FOOTER || ph == Placeholder.DATETIME
            ) return@mapNotNull null
            if (sh is XSLFTextShape && ph != Placeholder.BODY) return@mapNotNull null
            textOf(sh).joinToString("\n").takeIf { it.isNotBlank() }
        }
        return parts.joinToString("\n").ifBlank { null }
    }

    /** All shapes of a slide, with grouped shapes taken out of their groups, in drawing order. */
    fun flatten(shapes: List<Shape<*, *>>): List<Shape<*, *>> {
        val out = ArrayList<Shape<*, *>>()
        for (s in shapes) {
            if (s is GroupShape<*, *>) out.addAll(flatten(s.shapes)) else out.add(s)
        }
        return out
    }

    /** The text boxes of a slide in the order [read] lists them, used to address edits. */
    private fun textShapes(slide: XSLFSlide): List<XSLFTextShape> =
        flatten(slide.shapes).filter { listed(it) }.filterIsInstance<XSLFTextShape>()

    private fun tableShapes(slide: XSLFSlide): List<XSLFTable> = flatten(slide.shapes).filterIsInstance<XSLFTable>()

    /** A changed text box: slide index, index among the slide's editable boxes, and its new paragraphs. */
    data class BoxEdit(val slide: Int, val box: Int, val paragraphs: List<String>)

    /** A changed table cell: slide index, table index on the slide, row, column, new text. */
    data class CellEdit(val slide: Int, val table: Int, val row: Int, val col: Int, val text: String)

    /** New speaker notes for a slide. */
    data class NotesEdit(val slide: Int, val text: String)

    fun write(
        original: ByteArray,
        edits: List<BoxEdit>,
        cells: List<CellEdit> = emptyList(),
        notes: List<NotesEdit> = emptyList(),
    ): ByteArray {
        XMLSlideShow(ByteArrayInputStream(original)).use { show ->
            apply(show, edits, cells, notes)
            return bytes(show)
        }
    }

    private fun apply(show: XMLSlideShow, edits: List<BoxEdit>, cells: List<CellEdit>, notes: List<NotesEdit>) {
        val slides = show.slides
        for (e in edits) {
            val shape = slides.getOrNull(e.slide)?.let { textShapes(it) }?.getOrNull(e.box) ?: continue
            setParagraphs(shape, e.paragraphs)
        }
        for (c in cells) {
            val table = slides.getOrNull(c.slide)?.let { tableShapes(it) }?.getOrNull(c.table) ?: continue
            val cell = runCatching { table.getCell(c.row, c.col) }.getOrNull() ?: continue
            setParagraphs(cell, c.text.split('\n'))
        }
        for (n in notes) {
            val slide = slides.getOrNull(n.slide) ?: continue
            setNotes(slide, n.text)
        }
    }

    private fun bytes(show: XMLSlideShow): ByteArray {
        val out = ByteArrayOutputStream()
        show.write(out)
        return out.toByteArray()
    }

    /** The notes text box of a slide that already has notes (a new notes page would need java.awt). */
    private fun notesBody(slide: XSLFSlide): XSLFTextShape? {
        val notes = slide.notes ?: return null
        return notes.shapes.filterIsInstance<XSLFTextShape>().firstOrNull { runCatching { it.textType == Placeholder.BODY }.getOrDefault(false) }
    }

    private fun setNotes(slide: XSLFSlide, text: String) {
        val body = notesBody(slide) ?: return
        setParagraphs(body, text.split('\n'))
    }

    private fun setParagraphs(shape: XSLFTextShape, lines: List<String>) {
        val paras = shape.textParagraphs.toList()
        for ((i, raw) in lines.withIndex()) {
            val line = DocxIO.xmlSafe(raw)
            val p = paras.getOrNull(i) ?: shape.addNewTextParagraph().also { np ->
                // Copy the previous paragraph's bullet / level so new lines look like their neighbours.
                paras.lastOrNull()?.xmlObject?.pPr?.let { np.xmlObject.pPr = it.copy() as org.openxmlformats.schemas.drawingml.x2006.main.CTTextParagraphProperties }
            }
            val runs = p.textRuns
            if (runs.isEmpty()) {
                if (line.isNotEmpty()) p.addNewTextRun().setText(line)
            } else {
                if (runs[0].rawText != line) runs[0].setText(line)
                // Remove the other runs: their text is now in the first run.
                for (j in runs.size - 1 downTo 1) p.removeTextRun(runs[j])
            }
        }
        for (i in paras.size - 1 downTo lines.size) shape.removeTextParagraph(paras[i])
    }

    /** The order of boxes that [write] uses: index among the slide's *editable* boxes. */
    fun editableIndex(slide: SlideModel, boxIndex: Int): Int = slide.boxes.take(boxIndex).count { it.editable }

    // ------------------------------------------------------------------------------------------ slides

    enum class SlideOp { MOVE_UP, MOVE_DOWN, DUPLICATE, DELETE, ADD_AFTER }

    /**
     * Applies pending text changes, then changes the slide list. Returns the new file, or null when the
     * operation doesn't apply (moving the first slide up, deleting the only slide...).
     */
    fun slideOp(
        original: ByteArray, index: Int, op: SlideOp,
        edits: List<BoxEdit> = emptyList(), cells: List<CellEdit> = emptyList(), notes: List<NotesEdit> = emptyList(),
    ): ByteArray? {
        XMLSlideShow(ByteArrayInputStream(original)).use { show ->
            apply(show, edits, cells, notes)
            val slides = show.slides
            val slide = slides.getOrNull(index) ?: if (op == SlideOp.ADD_AFTER && slides.isEmpty()) null else return null
            when (op) {
                SlideOp.MOVE_UP -> if (index > 0) show.setSlideOrder(slide, index - 1) else return null
                SlideOp.MOVE_DOWN -> if (index < slides.size - 1) show.setSlideOrder(slide, index + 1) else return null
                SlideOp.DELETE -> if (slides.size > 1) show.removeSlide(index) else return null
                SlideOp.DUPLICATE -> {
                    val src = slide!!
                    val copy = show.createSlide(src.slideLayout)
                    if (!copyShapes(src, copy)) return null
                    show.setSlideOrder(copy, index + 1)
                }
                SlideOp.ADD_AFTER -> {
                    val master = slide?.slideMaster ?: show.slideMasters.firstOrNull() ?: return null
                    val layout = master.getLayout(SlideLayout.TITLE_AND_CONTENT) ?: slide?.slideLayout ?: master.slideLayouts.firstOrNull() ?: return null
                    val added = newSlide(show, layout)
                    show.setSlideOrder(added, (index + 1).coerceAtMost(show.slides.size - 1))
                }
            }
            return bytes(show)
        }
    }

    sealed interface ShapeOp {
        data class Place(val shape: Int, val rect: SlideRect) : ShapeOp
        data class Delete(val shape: Int) : ShapeOp
        data class Format(val shape: Int, val change: (TextLook) -> TextLook) : ShapeOp
        data class AddText(val text: String, val rect: SlideRect) : ShapeOp
        class AddPicture(val bytes: ByteArray, val mime: String, val rect: SlideRect) : ShapeOp
    }

    /** Applies pending text changes, then changes what is on slide [index]. Returns the new file, or null when it can't be done. */
    fun shapeOp(
        original: ByteArray, index: Int, op: ShapeOp,
        edits: List<BoxEdit> = emptyList(), cells: List<CellEdit> = emptyList(), notes: List<NotesEdit> = emptyList(),
    ): ByteArray? {
        XMLSlideShow(ByteArrayInputStream(original)).use { show ->
            apply(show, edits, cells, notes)
            val slide = show.slides.getOrNull(index) ?: return null
            when (op) {
                is ShapeOp.Place -> SlideShapes.setPlace(slide.shapes.getOrNull(op.shape) ?: return null, op.rect)
                is ShapeOp.Delete -> if (!slide.removeShape(slide.shapes.getOrNull(op.shape) ?: return null)) return null
                is ShapeOp.Format -> SlideShapes.format(slide.shapes.getOrNull(op.shape) as? XSLFTextShape ?: return null, op.change)
                is ShapeOp.AddText -> {
                    val sp = CTShape.Factory.parse(textXml(SlideShapes.nextId(slide), op.text), fragment())
                    setXfrm(sp.spPr.xfrm, op.rect.x.toDouble(), op.rect.y.toDouble(), op.rect.w.toDouble(), op.rect.h.toDouble())
                    slide.xmlObject.cSld.spTree.addNewSp().set(sp)
                }
                is ShapeOp.AddPicture -> {
                    val type = pictureType(DocBlock.Picture(op.bytes, op.mime)) ?: return null
                    val id = SlideShapes.nextId(slide)
                    val rel = addImage(slide, op.bytes, type)
                    val pic = CTPicture.Factory.parse(pictureXml(id, rel), fragment())
                    setXfrm(pic.spPr.xfrm, op.rect.x.toDouble(), op.rect.y.toDouble(), op.rect.w.toDouble(), op.rect.h.toDouble())
                    slide.xmlObject.cSld.spTree.addNewPic().set(pic)
                }
            }
            return bytes(show)
        }
    }

    /**
     * Puts a picture's file into the presentation and links the slide to it. Returns the link's id. (POI's addPicture
     * needs Java's image reader as soon as there is another picture, and Android doesn't have it.)
     */
    private fun addImage(slide: XSLFSlide, bytes: ByteArray, type: org.apache.poi.sl.usermodel.PictureData.PictureType): String {
        val pkg = slide.packagePart.`package`
        var n = 1
        fun name() = PackagingURIHelper.createPartName("/ppt/media/image$n${type.extension}")
        while (pkg.containPart(name())) n++
        val part = pkg.createPart(name(), type.contentType)
        part.outputStream.use { it.write(bytes) }
        return slide.packagePart.addRelationship(part.partName, TargetMode.INTERNAL, XSLFRelation.IMAGES.relation).id
    }

    /** A text box; Hebrew and Arabic lines run from the right. */
    private fun textXml(id: Int, text: String) = buildString {
        append("<p:sp $NS><p:nvSpPr><p:cNvPr id=\"$id\" name=\"TextBox $id\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>")
        append("<p:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>")
        append("<p:txBody><a:bodyPr wrap=\"square\"><a:spAutoFit/></a:bodyPr><a:lstStyle/>")
        for (line in text.split('\n')) {
            append("<a:p>")
            if (DocxIO.isRtl(line)) append("<a:pPr algn=\"r\" rtl=\"1\"/>")
            if (line.isNotEmpty()) append("<a:r><a:rPr lang=\"en-US\" sz=\"1800\"/><a:t>").append(esc(line)).append("</a:t></a:r>")
            append("</a:p>")
        }
        append("</p:txBody></p:sp>")
    }

    /**
     * A new slide with the layout's placeholders left empty: POI copies the layout's sample text ("Click to
     * edit Master text styles") into them, which PowerPoint only shows as a hint.
     */
    private fun newSlide(show: XMLSlideShow, layout: org.apache.poi.xslf.usermodel.XSLFSlideLayout): XSLFSlide {
        val slide = show.createSlide(layout)
        for (sp in slide.xmlObject.cSld.spTree.spArray) {
            val body = sp.txBody ?: continue
            body.setPArray(arrayOf(org.openxmlformats.schemas.drawingml.x2006.main.CTTextParagraph.Factory.newInstance()))
        }
        return slide
    }

    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    /**
     * Gives [copy] the shapes and background of [src] by copying their XML, and links the copy to the same
     * pictures and links. Returns false when the slide holds something that can't be copied this way
     * (a chart, a video...).
     */
    private fun copyShapes(src: XSLFSlide, copy: XSLFSlide): Boolean {
        val ids = HashMap<String, String>()
        fun remap(x: XmlObject): Boolean {
            val cur = x.newCursor()
            try {
                while (!cur.toNextToken().isNone) {
                    if (!cur.isAttr || cur.name.namespaceURI != REL_NS) continue
                    val old = cur.textValue
                    val new = ids[old] ?: run {
                        val rel = src.packagePart.getRelationship(old) ?: return false
                        val id = if (rel.targetMode == TargetMode.EXTERNAL) {
                            copy.packagePart.addExternalRelationship(rel.targetURI.toString(), rel.relationshipType).id
                        } else when (val part = src.getRelationById(old)) {
                            is XSLFPictureData -> copy.addRelation(null, XSLFRelation.IMAGES, part).relationship.id
                            is XSLFSlide -> copy.addRelation(null, XSLFRelation.SLIDE, part).relationship.id
                            else -> return false
                        }
                        id.also { ids[old] = it }
                    }
                    cur.textValue = new
                }
            } finally {
                cur.dispose()
            }
            return true
        }
        val tree = src.xmlObject.cSld.spTree.copy()
        if (!remap(tree)) return false
        val bg = if (src.xmlObject.cSld.isSetBg) src.xmlObject.cSld.bg.copy() else null
        if (bg != null && !remap(bg)) return false
        copy.xmlObject.cSld.spTree.set(tree)
        if (bg != null) copy.xmlObject.cSld.addNewBg().set(bg)
        return true
    }

    // ------------------------------------------------------------------------------------------ new file

    /**
     * Builds a new .pptx from [slides] (used to edit .ppt and OpenDocument presentations as a PowerPoint
     * copy): a "title and content" slide for each, with its text, tables, pictures and notes.
     */
    fun create(slides: List<SlideModel>): ByteArray = XMLSlideShow().use { show ->
        var nextId = 1000
        val master = show.slideMasters.first()
        val layout = master.getLayout(SlideLayout.TITLE_AND_CONTENT) ?: master.slideLayouts.first()
        val page = show.pageSize
        for (m in slides) {
            val s = newSlide(show, layout)
            val placeholders = s.placeholders.toList()
            val titleBox = placeholders.firstOrNull { runCatching { it.textType == Placeholder.TITLE }.getOrDefault(false) }
            val body = placeholders.firstOrNull { it !== titleBox }
            titleBox?.let { setParagraphs(it, listOf(m.title ?: "")) }
            val lines = m.boxes.filter { !it.isTitle }.flatMap { it.paragraphs }
            body?.let { setParagraphs(it, lines.ifEmpty { listOf("") }) }
            val extras = m.tables.size + m.pictures.size
            if (extras > 0) {
                // Text on the left half, tables and pictures stacked on the right half. Positions are set in
                // the XML: POI's anchor API needs java.awt, which Android doesn't have.
                val pw = page.width.toDouble()
                val ph = page.height.toDouble()
                (body?.xmlObject as? CTShape)?.spPr?.let { sp ->
                    setXfrm(sp.xfrm ?: sp.addNewXfrm(), 30.0, 110.0, pw / 2 - 36, ph - 140)
                }
                val left = pw / 2 + 6
                val w = pw / 2 - 36
                var top = 110.0
                val each = (ph - top - 30) / extras
                for (rows in m.tables) {
                    val cols = rows.maxOfOrNull { it.size } ?: 0
                    if (rows.isEmpty() || cols == 0) continue
                    val frame = CTGraphicalObjectFrame.Factory.parse(tableXml(nextId++, rows, cols, emu(w / cols)), fragment())
                    setXfrm(frame.xfrm, left, top, w, each - 6)
                    s.xmlObject.cSld.spTree.addNewGraphicFrame().set(frame)
                    top += each
                }
                for (pic in m.pictures) {
                    val type = pictureType(pic) ?: continue
                    runCatching {
                        val rel = addImage(s, pic.bytes, type)
                        val (iw, ih) = ImageSize.of(pic.bytes) ?: (4 to 3)
                        val scale = minOf(w / iw, (each - 6) / ih)
                        val shape = CTPicture.Factory.parse(pictureXml(nextId++, rel), fragment())
                        setXfrm(shape.spPr.xfrm, left, top, iw * scale, ih * scale)
                        s.xmlObject.cSld.spTree.addNewPic().set(shape)
                    }
                    top += each
                }
            }
        }
        bytes(show)
    }

    /** Points to EMU (the unit of positions in Office files). */
    private fun emu(points: Double): Long = (points * 12700).toLong()

    private fun fragment() = XmlOptions().setLoadReplaceDocumentElement(null)

    private const val NS = "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" " +
        "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:r=\"$REL_NS\""

    private fun esc(t: String) = DocxIO.xmlSafe(t).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun cellXml(text: String) = buildString {
        append("<a:tc><a:txBody><a:bodyPr/><a:lstStyle/>")
        for (line in text.split('\n')) {
            if (line.isEmpty()) append("<a:p/>") else append("<a:p><a:r><a:rPr lang=\"en-US\" sz=\"1200\"/><a:t>").append(esc(line)).append("</a:t></a:r></a:p>")
        }
        append("</a:txBody><a:tcPr/></a:tc>")
    }

    /** A table shape ("Medium Style 2 - Accent 1", PowerPoint's default look). */
    private fun tableXml(id: Int, rows: List<List<String>>, cols: Int, colWidth: Long) = buildString {
        append("<p:graphicFrame $NS><p:nvGraphicFramePr><p:cNvPr id=\"$id\" name=\"Table $id\"/>")
        append("<p:cNvGraphicFramePr><a:graphicFrameLocks noGrp=\"1\"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr>")
        append("<p:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/></p:xfrm>")
        append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/table\"><a:tbl>")
        append("<a:tblPr firstRow=\"1\" bandRow=\"1\"><a:tableStyleId>{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}</a:tableStyleId></a:tblPr><a:tblGrid>")
        repeat(cols) { append("<a:gridCol w=\"$colWidth\"/>") }
        append("</a:tblGrid>")
        for (row in rows) {
            append("<a:tr h=\"370840\">")
            for (c in 0 until cols) append(cellXml(row.getOrElse(c) { "" }))
            append("</a:tr>")
        }
        append("</a:tbl></a:graphicData></a:graphic></p:graphicFrame>")
    }

    private fun pictureXml(id: Int, rel: String) =
        "<p:pic $NS><p:nvPicPr><p:cNvPr id=\"$id\" name=\"Picture $id\"/><p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>" +
            "<p:blipFill><a:blip r:embed=\"${esc(rel)}\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>" +
            "<p:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic>"

    private fun setXfrm(x: CTTransform2D, left: Double, top: Double, w: Double, h: Double) {
        (x.off ?: x.addNewOff()).let { it.x = emu(left); it.y = emu(top) }
        (x.ext ?: x.addNewExt()).let { it.cx = emu(w); it.cy = emu(h) }
    }

    private fun pictureType(p: DocBlock.Picture): org.apache.poi.sl.usermodel.PictureData.PictureType? {
        val m = p.mime?.lowercase().orEmpty()
        return when {
            "png" in m || ImageSize.isPng(p.bytes) -> org.apache.poi.sl.usermodel.PictureData.PictureType.PNG
            "jpeg" in m || "jpg" in m || ImageSize.isJpeg(p.bytes) -> org.apache.poi.sl.usermodel.PictureData.PictureType.JPEG
            "gif" in m -> org.apache.poi.sl.usermodel.PictureData.PictureType.GIF
            "bmp" in m -> org.apache.poi.sl.usermodel.PictureData.PictureType.BMP
            "emf" in m -> org.apache.poi.sl.usermodel.PictureData.PictureType.EMF
            "wmf" in m -> org.apache.poi.sl.usermodel.PictureData.PictureType.WMF
            else -> null
        }
    }
}
