package com.allfiles.app.files.office

import org.apache.poi.sl.usermodel.GroupShape
import org.apache.poi.sl.usermodel.PictureShape
import org.apache.poi.xslf.usermodel.XSLFShape
import org.apache.poi.xslf.usermodel.XSLFSlide
import org.apache.poi.xslf.usermodel.XSLFTable
import org.apache.poi.xslf.usermodel.XSLFTextRun
import org.apache.poi.xslf.usermodel.XSLFTextShape
import org.openxmlformats.schemas.drawingml.x2006.main.CTRegularTextRun
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextCharacterProperties
import org.openxmlformats.schemas.drawingml.x2006.main.STTextAlignType
import org.openxmlformats.schemas.drawingml.x2006.main.STTextUnderlineType
import org.openxmlformats.schemas.presentationml.x2006.main.CTConnector
import org.openxmlformats.schemas.presentationml.x2006.main.CTGraphicalObjectFrame
import org.openxmlformats.schemas.presentationml.x2006.main.CTGroupShape
import org.openxmlformats.schemas.presentationml.x2006.main.CTPicture
import org.openxmlformats.schemas.presentationml.x2006.main.CTPlaceholder
import org.openxmlformats.schemas.presentationml.x2006.main.CTShape

/** A place on a slide, in points from its top left. */
data class SlideRect(val x: Float, val y: Float, val w: Float, val h: Float)

/** The look of a text box's letters; [color] is "RRGGBB" or null for the theme's. */
data class TextLook(
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
    val size: Float? = null, val color: String? = null, val align: CellAlign? = null,
)

/** One thing on a slide that can be moved; its index in [SlideModel.shapes] is its address for [SlidesIO.shapeOp]. */
data class SlideShapeModel(
    val kind: Kind,
    /** Null when the file doesn't say where it is. */
    val rect: SlideRect?,
    val rotation: Float = 0f,
    /** For a text: its index among the slide's text boxes. */
    val box: Int? = null,
    val look: TextLook? = null,
    val picture: DocBlock.Picture? = null,
    /** For a table: its index among the slide's tables. */
    val table: Int? = null,
) {
    enum class Kind { TEXT, PICTURE, TABLE, OTHER }
}

/** Reads and changes where the shapes of a .pptx slide are and how their text looks, in the file's XML (POI's own calls need java.awt). */
internal object SlideShapes {
    private const val EMU = 12700.0

    // ---------------------------------------------------------------------------------------- read

    fun read(slide: XSLFSlide, boxes: List<XSLFTextShape>, tables: List<XSLFTable>, pictures: Map<Any, DocBlock.Picture>): List<SlideShapeModel> = slide.shapes.map { s ->
        val place = runCatching { place(slide, s) }.getOrNull()
        val rotation = runCatching { rotation(s) }.getOrDefault(0f)
        when (s) {
            is XSLFTable -> SlideShapeModel(SlideShapeModel.Kind.TABLE, place, table = tables.indexOf(s).takeIf { it >= 0 })
            is PictureShape<*, *> -> SlideShapeModel(SlideShapeModel.Kind.PICTURE, place, rotation, picture = pictures[s])
            is XSLFTextShape -> {
                val i = boxes.indexOf(s)
                if (i < 0) SlideShapeModel(SlideShapeModel.Kind.OTHER, place, rotation) else SlideShapeModel(SlideShapeModel.Kind.TEXT, place, rotation, box = i, look = look(s))
            }
            is GroupShape<*, *> -> SlideShapeModel(SlideShapeModel.Kind.OTHER, place, rotation)
            else -> SlideShapeModel(SlideShapeModel.Kind.OTHER, place, rotation)
        }
    }

    private fun rotation(s: XSLFShape): Float = when (val x = s.xmlObject) {
        is CTShape -> x.spPr?.xfrm?.rot
        is CTPicture -> x.spPr?.xfrm?.rot
        is CTGroupShape -> x.grpSpPr?.xfrm?.rot
        else -> null
    }?.let { it / 60000f } ?: 0f

    private fun number(v: Any?): Double = when (v) { is Number -> v.toDouble(); else -> v.toString().toDouble() }

    private fun rect(x: Any?, y: Any?, w: Any?, h: Any?) =
        SlideRect((number(x) / EMU).toFloat(), (number(y) / EMU).toFloat(), (number(w) / EMU).toFloat(), (number(h) / EMU).toFloat())

    private fun own(x: Any): SlideRect? = when (x) {
        is CTShape -> x.spPr?.xfrm?.takeIf { it.off != null && it.ext != null }?.let { rect(it.off.x, it.off.y, it.ext.cx, it.ext.cy) }
        is CTPicture -> x.spPr?.xfrm?.takeIf { it.off != null && it.ext != null }?.let { rect(it.off.x, it.off.y, it.ext.cx, it.ext.cy) }
        is CTConnector -> x.spPr?.xfrm?.takeIf { it.off != null && it.ext != null }?.let { rect(it.off.x, it.off.y, it.ext.cx, it.ext.cy) }
        is CTGraphicalObjectFrame -> x.xfrm?.takeIf { it.off != null && it.ext != null }?.let { rect(it.off.x, it.off.y, it.ext.cx, it.ext.cy) }
        is CTGroupShape -> x.grpSpPr?.xfrm?.takeIf { it.off != null && it.ext != null }?.let { rect(it.off.x, it.off.y, it.ext.cx, it.ext.cy) }
        else -> null
    }

    /** Where [s] is: its own place, or the one its layout or master gives the placeholder. */
    private fun place(slide: XSLFSlide, s: XSLFShape): SlideRect? {
        own(s.xmlObject)?.let { return it }
        val ph = when (val x = s.xmlObject) {
            is CTShape -> x.nvSpPr?.nvPr?.ph
            is CTPicture -> x.nvPicPr?.nvPr?.ph
            is CTGraphicalObjectFrame -> x.nvGraphicFramePr?.nvPr?.ph
            else -> null
        } ?: return null
        val layout = slide.slideLayout
        val inLayout = layout.xmlObject.cSld.spTree.spList.firstOrNull { same(it.nvSpPr?.nvPr?.ph, ph, byIndex = true) }
        inLayout?.let { own(it) }?.let { return it }
        val wanted = inLayout?.nvSpPr?.nvPr?.ph ?: ph
        return layout.slideMaster.xmlObject.cSld.spTree.spList.firstOrNull { same(it.nvSpPr?.nvPr?.ph, wanted, byIndex = false) }?.let { own(it) }
    }

    private fun same(a: CTPlaceholder?, b: CTPlaceholder, byIndex: Boolean): Boolean {
        if (a == null) return false
        if (byIndex && (a.isSetIdx || b.isSetIdx)) return a.idx == b.idx
        fun type(p: CTPlaceholder) = p.type.toString().let { when (it) { "ctrTitle" -> "title"; "subTitle", "obj" -> "body"; else -> it } }
        return type(a) == type(b)
    }

    private fun runs(shape: XSLFTextShape): List<XSLFTextRun> = shape.textParagraphs.flatMap { it.textRuns }

    fun look(shape: XSLFTextShape): TextLook {
        val r = runs(shape).firstOrNull()
        val algn = shape.textParagraphs.firstOrNull()?.xmlObject?.pPr?.takeIf { it.isSetAlgn }?.algn
        return TextLook(
            bold = runCatching { r?.isBold }.getOrNull() == true,
            italic = runCatching { r?.isItalic }.getOrNull() == true,
            underline = runCatching { r?.isUnderlined }.getOrNull() == true,
            size = runCatching { r?.fontSize?.toFloat() }.getOrNull(),
            color = runCatching { props(r)?.takeIf { it.isSetSolidFill && it.solidFill.isSetSrgbClr }?.solidFill?.srgbClr?.`val`?.joinToString("") { b -> "%02X".format(b) } }.getOrNull(),
            align = when (algn) { STTextAlignType.L -> CellAlign.LEFT; STTextAlignType.CTR -> CellAlign.CENTER; STTextAlignType.R -> CellAlign.RIGHT; else -> null },
        )
    }

    private fun props(r: XSLFTextRun?): CTTextCharacterProperties? = (r?.xmlObject as? CTRegularTextRun)?.rPr

    // -------------------------------------------------------------------------------------- change

    private fun emu(points: Float): Long = Math.round(points * EMU)

    fun setPlace(s: XSLFShape, r: SlideRect) {
        val xfrm = when (val x = s.xmlObject) {
            is CTShape -> x.spPr.let { it.xfrm ?: it.addNewXfrm() }
            is CTPicture -> x.spPr.let { it.xfrm ?: it.addNewXfrm() }
            is CTConnector -> x.spPr.let { it.xfrm ?: it.addNewXfrm() }
            is CTGraphicalObjectFrame -> x.xfrm ?: x.addNewXfrm()
            is CTGroupShape -> {
                // What is inside keeps its own coordinates; the file scales them to the group's new size.
                val g = x.grpSpPr.xfrm ?: throw IllegalArgumentException("group without a place")
                g.off.x = emu(r.x); g.off.y = emu(r.y); g.ext.cx = emu(r.w); g.ext.cy = emu(r.h)
                return
            }
            else -> throw IllegalArgumentException("shape")
        }
        (xfrm.off ?: xfrm.addNewOff()).let { it.x = emu(r.x); it.y = emu(r.y) }
        (xfrm.ext ?: xfrm.addNewExt()).let { it.cx = emu(r.w); it.cy = emu(r.h) }
    }

    /** Changes only what differs between the box's look now and [change] of it, on all of its text. */
    fun format(shape: XSLFTextShape, change: (TextLook) -> TextLook) {
        val from = look(shape)
        val to = change(from)
        for (r in runs(shape)) {
            val run = r.xmlObject as? CTRegularTextRun ?: continue
            val p = run.rPr ?: run.addNewRPr()
            if (from.bold != to.bold) p.b = to.bold
            if (from.italic != to.italic) p.i = to.italic
            if (from.underline != to.underline) p.u = if (to.underline) STTextUnderlineType.SNG else STTextUnderlineType.NONE
            if (from.size != to.size) { if (to.size == null) { if (p.isSetSz) p.unsetSz() } else p.sz = Math.round(to.size * 100) }
            if (from.color != to.color) {
                if (p.isSetGradFill) p.unsetGradFill()
                if (p.isSetSolidFill) p.unsetSolidFill()
                to.color?.let { hex -> p.addNewSolidFill().addNewSrgbClr().setVal(ByteArray(3) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }) }
            }
        }
        if (from.align != to.align) for (p in shape.textParagraphs) {
            val ppr = p.xmlObject.pPr ?: p.xmlObject.addNewPPr()
            when (to.align) {
                null -> if (ppr.isSetAlgn) ppr.unsetAlgn()
                CellAlign.LEFT -> ppr.algn = STTextAlignType.L
                CellAlign.CENTER -> ppr.algn = STTextAlignType.CTR
                CellAlign.RIGHT -> ppr.algn = STTextAlignType.R
            }
        }
    }

    /** A free number for a new shape's id. */
    fun nextId(slide: XSLFSlide): Int {
        fun all(shapes: List<XSLFShape>): List<Int> = shapes.flatMap { s ->
            @Suppress("UNCHECKED_CAST")
            listOf(s.shapeId) + if (s is GroupShape<*, *>) all(s.shapes as List<XSLFShape>) else emptyList()
        }
        return (all(slide.shapes).maxOrNull() ?: 1).coerceAtLeast(1) + 1
    }
}
