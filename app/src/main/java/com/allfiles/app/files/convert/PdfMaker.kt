package com.allfiles.app.files.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristic
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import com.allfiles.app.files.office.DocBlock
import java.io.ByteArrayOutputStream

/**
 * Draws headings, paragraphs, lists, tables and pictures on A4 pages. Android's own text engine lays out the lines,
 * so Hebrew and mixed text come out right and the text in the PDF stays real text (it can be searched and copied).
 */
class PdfMaker(private val landscape: Boolean = false, private val fontSize: Float = 11.5f) {
    private val pageW = if (landscape) 842 else 595
    private val pageH = if (landscape) 595 else 842
    private val margin = 46f
    private val bodyW = pageW - 2 * margin
    private val bottom = pageH - margin

    private val doc = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var number = 0
    private var y = margin

    private fun canvas(): Canvas = (page ?: newPage()).canvas

    private fun newPage(): PdfDocument.Page {
        page?.let { doc.finishPage(it) }
        val p = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, ++number).create())
        page = p
        y = margin
        return p
    }

    private fun paint(size: Float, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = Color.BLACK
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun layout(text: CharSequence, paint: TextPaint, width: Int, dir: TextDirectionHeuristic) =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(dir)
            .setLineSpacing(0f, 1.15f)
            .setIncludePad(false)
            .build()

    /** Every section starts on a new page. */
    fun make(sections: List<List<DocBlock>>): ByteArray {
        try {
            for (section in sections) {
                newPage()
                section.forEach(::block)
            }
            if (page == null) newPage()
            page?.let { doc.finishPage(it) }
            page = null
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            page?.let { runCatching { doc.finishPage(it) } }
            doc.close()
        }
    }

    private fun block(b: DocBlock) = when (b) {
        is DocBlock.Para -> para(b)
        is DocBlock.Table -> table(b.rows)
        is DocBlock.Picture -> picture(b)
    }

    private fun para(p: DocBlock.Para) {
        if (p.text.isBlank() && p.listPrefix == null) { y += fontSize * 0.9f; return }
        val size = when (p.heading) { 0 -> fontSize; 1 -> fontSize * 1.9f; 2 -> fontSize * 1.5f; 3 -> fontSize * 1.25f; else -> fontSize * 1.1f }
        val text = SpannableStringBuilder()
        for (r in p.runs) {
            val start = text.length
            text.append(r.text)
            val style = (if (r.bold) Typeface.BOLD else 0) or (if (r.italic) Typeface.ITALIC else 0)
            if (style != 0) text.setSpan(StyleSpan(style), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (r.underline) text.setSpan(UnderlineSpan(), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val rtl = Blocks.isRtl(p.text)
        val dir = if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR
        val paint = paint(size, bold = p.heading > 0)
        val indent = if (p.listPrefix != null || p.listLevel > 0) (p.listLevel + 1) * 18f else 0f
        val l = layout(text, paint, (bodyW - indent).toInt(), dir)
        if (p.heading > 0) {
            y += size * 0.5f
            // A heading never stays alone at the bottom of a page.
            if (y + l.height + fontSize * 2.5f > bottom && y > margin + size) newPage()
        }
        val x = if (rtl) margin else margin + indent
        p.listPrefix?.let { mark ->
            val first = l.getLineBottom(0) - l.getLineTop(0)
            if (y + first > bottom) newPage()
            val w = paint.measureText(mark)
            canvas().drawText(mark, if (rtl) pageW - margin - indent + 5f else margin + indent - 5f - w, y + l.getLineBaseline(0), paint)
        }
        drawLines(l, x)
        y += if (p.listPrefix != null) fontSize * 0.25f else fontSize * 0.6f
    }

    /** Draws a laid-out text from line to line, moving to a new page when one is full. */
    private fun drawLines(l: StaticLayout, x: Float) {
        var line = 0
        while (line < l.lineCount) {
            val top = l.getLineTop(line)
            var end = line
            while (end < l.lineCount && y + l.getLineBottom(end) - top <= bottom) end++
            if (end == line) {
                if (y > margin + 1) { newPage(); continue }
                end = line + 1 // a single line taller than a page: draw it anyway
            }
            val height = (l.getLineBottom(end - 1) - top).toFloat()
            val c = canvas()
            c.save()
            c.translate(x, y - top)
            c.clipRect(-margin, top.toFloat(), bodyW + margin, top + height)
            l.draw(c)
            c.restore()
            y += height
            line = end
            if (line < l.lineCount) newPage()
        }
    }

    private fun table(rows: List<List<String>>) {
        val cols = rows.maxOfOrNull { it.size } ?: 0
        if (cols == 0) return
        val rtl = Blocks.isRtl(rows.take(50).joinToString(" ") { it.joinToString(" ") })
        val size = if (cols > 6) fontSize * 0.75f else fontSize * 0.9f
        val text = paint(size)
        val pad = 4f
        val widths = FloatArray(cols) { c ->
            val widest = rows.asSequence().take(400).maxOf { r -> text.measureText(r.getOrElse(c) { "" }.lineSequence().maxByOrNull { it.length }?.take(80) ?: "") }
            (widest + 2 * pad + 2).coerceIn(34f, 190f)
        }
        // A table wider than the page continues on the next pages, group of columns by group of columns.
        val groups = ArrayList<IntRange>()
        var start = 0
        var sum = 0f
        for (c in 0 until cols) {
            if (c > start && sum + widths[c] > bodyW) { groups.add(start until c); start = c; sum = 0f }
            sum += widths[c]
        }
        groups.add(start until cols)
        val line = Paint().apply { color = 0xFF9E9E9E.toInt(); style = Paint.Style.STROKE; strokeWidth = 0.6f }
        y += 4f
        groups.forEachIndexed { g, group ->
            if (g > 0) newPage()
            for (row in rows) tableRow(row, group, widths, rtl, text, pad, line)
        }
        y += fontSize
    }

    private fun tableRow(row: List<String>, group: IntRange, widths: FloatArray, rtl: Boolean, text: TextPaint, pad: Float, line: Paint) {
        val layouts = group.map { c ->
            layout(row.getOrElse(c) { "" }, text, (widths[c] - 2 * pad).toInt(), if (rtl) TextDirectionHeuristics.FIRSTSTRONG_RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
        }
        val tallest = layouts.maxBy { it.height }
        val height = tallest.height + 2 * pad
        if (y + height > bottom && y > margin + 1) newPage()
        // A row taller than a page is cut between lines and continues on the next one.
        var from = 0
        do {
            val room = bottom - y - 2 * pad
            var to = tallest.height
            if (to - from > room) {
                to = (0 until tallest.lineCount).map { tallest.getLineBottom(it) }.lastOrNull { it > from && it - from <= room } ?: (from + room.toInt())
            }
            val part = to - from + 2 * pad
            var x = if (rtl) pageW - margin else margin
            val c = canvas()
            group.forEachIndexed { i, col ->
                val left = if (rtl) x - widths[col] else x
                c.drawRect(left, y, left + widths[col], y + part, line)
                c.save()
                c.clipRect(left, y + pad - 1, left + widths[col], y + part - pad + 1)
                c.translate(left + pad, y + pad - from)
                layouts[i].draw(c)
                c.restore()
                x = if (rtl) left else left + widths[col]
            }
            y += part
            from = to
            if (from < tallest.height) newPage()
        } while (from < tallest.height)
    }

    private fun picture(p: DocBlock.Picture) {
        val bmp = decode(p.bytes) ?: return
        var w = bmp.width * 0.75f
        var h = bmp.height * 0.75f
        val k = minOf(1f, bodyW / w, (pageH - 2 * margin) / h)
        w *= k
        h *= k
        if (y + h > bottom && y > margin + 1) newPage()
        canvas().drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), RectF(margin + (bodyW - w) / 2, y, margin + (bodyW + w) / 2, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
        y += h + fontSize * 0.6f
        bmp.recycle()
    }

    /** A picture inside a document, at a size that is sharp in print. */
    private fun decode(bytes: ByteArray): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > 2000) s *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()
}
