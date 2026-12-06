package com.allfiles.app.files.office

import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.sl.usermodel.GroupShape
import org.apache.poi.sl.usermodel.PictureShape
import org.apache.poi.sl.usermodel.Shape
import org.apache.poi.sl.usermodel.SlideShow
import org.apache.poi.sl.usermodel.TableShape
import org.apache.poi.sl.usermodel.TextShape
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xslf.usermodel.XSLFTextShape
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Reads .pptx and .ppt slides as text, tables and pictures (POI can't draw slides on Android: it needs
 * java.awt). PowerPoint .pptx text boxes can be edited: each paragraph's text is replaced, keeping the
 * look of its first run.
 */
object SlidesIO {

    fun read(bytes: ByteArray, pptx: Boolean): List<SlideModel> {
        val show: SlideShow<*, *> = if (pptx) XMLSlideShow(ByteArrayInputStream(bytes)) else HSLFSlideShow(ByteArrayInputStream(bytes))
        show.use { return slides(it) }
    }

    private fun slides(show: SlideShow<*, *>): List<SlideModel> = show.slides.mapIndexed { i, slide ->
        val boxes = ArrayList<TextBoxModel>()
        val pictures = ArrayList<DocBlock.Picture>()
        val tables = ArrayList<List<List<String>>>()
        var title: String? = null
        for (shape in flatten(slide.shapes)) {
            when (shape) {
                is TableShape<*, *> -> tables.add(
                    List(shape.numberOfRows) { r -> List(shape.numberOfColumns) { c -> shape.getCell(r, c)?.text ?: "" } },
                )
                is TextShape<*, *> -> {
                    val paragraphs = shape.textParagraphs.map { p -> p.textRuns.joinToString("") { it.rawText ?: "" } }
                    if (paragraphs.all { it.isBlank() }) continue
                    val isTitle = runCatching { shape.textPlaceholder?.name?.contains("TITLE") == true }.getOrDefault(false)
                    if (isTitle && title == null) title = paragraphs.joinToString(" ").trim()
                    boxes.add(TextBoxModel(paragraphs, isTitle = isTitle, editable = shape is XSLFTextShape))
                }
                is PictureShape<*, *> -> runCatching {
                    val data = shape.pictureData
                    pictures.add(DocBlock.Picture(data.data, data.contentType))
                }
                else -> {}
            }
        }
        if (title == null) title = runCatching { slide.title }.getOrNull()
        SlideModel(number = i + 1, title = title, boxes = boxes, pictures = pictures, tables = tables)
    }

    /** All shapes of a slide, with grouped shapes taken out of their groups, in drawing order. */
    fun flatten(shapes: List<Shape<*, *>>): List<Shape<*, *>> {
        val out = ArrayList<Shape<*, *>>()
        for (s in shapes) {
            if (s is GroupShape<*, *>) out.addAll(flatten(s.shapes)) else out.add(s)
        }
        return out
    }

    /** The text boxes of each slide in the order [read] lists them, used to address edits. */
    private fun textShapes(show: XMLSlideShow): List<List<XSLFTextShape>> = show.slides.map { slide ->
        flatten(slide.shapes).filterIsInstance<XSLFTextShape>().filter { sh ->
            sh.textParagraphs.any { p -> p.textRuns.joinToString("") { it.rawText ?: "" }.isNotBlank() }
        }
    }

    /** A changed text box: slide index, index among the slide's editable boxes, and its new paragraphs. */
    data class BoxEdit(val slide: Int, val box: Int, val paragraphs: List<String>)

    fun write(original: ByteArray, edits: List<BoxEdit>): ByteArray {
        XMLSlideShow(ByteArrayInputStream(original)).use { show ->
            val shapes = textShapes(show)
            for (e in edits) {
                val shape = shapes.getOrNull(e.slide)?.getOrNull(e.box) ?: continue
                setParagraphs(shape, e.paragraphs)
            }
            val out = ByteArrayOutputStream()
            show.write(out)
            return out.toByteArray()
        }
    }

    private fun setParagraphs(shape: XSLFTextShape, lines: List<String>) {
        val paras = shape.textParagraphs.toList()
        for ((i, line) in lines.withIndex()) {
            val p = paras.getOrNull(i) ?: shape.addNewTextParagraph().also { np ->
                // Copy the previous paragraph's bullet / level so new lines look like their neighbours.
                paras.lastOrNull()?.xmlObject?.pPr?.let { np.xmlObject.pPr = it.copy() as org.openxmlformats.schemas.drawingml.x2006.main.CTTextParagraphProperties }
            }
            val runs = p.textRuns
            if (runs.isEmpty()) {
                p.addNewTextRun().setText(line)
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
}
