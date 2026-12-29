package com.allfiles.app.files.pdf

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream

/** The PDF is password-protected or restricted: its pages can't be changed without removing the protection. */
class PdfProtectedException : Exception()

/** A rectangle on the page as the reader sees it (after the page's rotation), in fractions 0..1 from the top-left. */
data class PageRect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Page changes on PDF files with PdfBox: rotate, delete, move, duplicate, add blank pages, and put pictures on a
 * page (added text is drawn into a picture first, so Hebrew and any font look right). Every change loads the file,
 * makes the change and saves a new file; nothing else in the file is touched.
 */
object PdfPages {

    private inline fun <T> edit(bytes: ByteArray, block: (PDDocument) -> T?): ByteArray? {
        PDDocument.load(bytes).use { doc ->
            if (doc.isEncrypted) throw PdfProtectedException()
            block(doc) ?: return null
            val out = ByteArrayOutputStream()
            doc.save(out)
            return out.toByteArray()
        }
    }

    /** Opens the file just to check it can be changed. Returns the number of pages. */
    fun check(bytes: ByteArray): Int = PDDocument.load(bytes).use { doc ->
        if (doc.isEncrypted) throw PdfProtectedException()
        doc.numberOfPages
    }

    fun pageCount(bytes: ByteArray): Int = PDDocument.load(bytes).use { it.numberOfPages }

    /** The words of the PDF, page by page. Null when it has none (scanned pages are pictures). */
    fun text(bytes: ByteArray, maxChars: Int = 3_000_000): String? = PDDocument.load(bytes).use { doc ->
        val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
        val out = StringBuilder()
        var any = false
        for (n in 1..doc.numberOfPages) {
            if (out.length > maxChars) break
            stripper.startPage = n
            stripper.endPage = n
            val page = runCatching { stripper.getText(doc).trim() }.getOrDefault("")
            if (page.isEmpty()) continue
            any = true
            out.append("[Page ").append(n).append("]\n").append(page).append('\n')
        }
        if (any) out.toString() else null
    }

    /** Rotates a page by [degrees] (a multiple of 90; negative turns left). */
    fun rotate(bytes: ByteArray, index: Int, degrees: Int): ByteArray? = edit(bytes) { doc ->
        val page = doc.pages.getOrNull(index) ?: return@edit null
        page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
    }

    /** Null when it's the only page. */
    fun delete(bytes: ByteArray, index: Int): ByteArray? = edit(bytes) { doc ->
        if (doc.numberOfPages <= 1 || index !in 0 until doc.numberOfPages) return@edit null
        doc.removePage(index)
    }

    /** Moves the page at [from] so it becomes page [to]. */
    fun move(bytes: ByteArray, from: Int, to: Int): ByteArray? = edit(bytes) { doc ->
        val n = doc.numberOfPages
        if (from !in 0 until n || to !in 0 until n || from == to) return@edit null
        val page = doc.getPage(from)
        doc.pages.remove(page)
        if (to >= n - 1) doc.pages.add(page) else doc.pages.insertBefore(page, doc.getPage(to))
    }

    /** Adds a copy of a page right after it. */
    fun duplicate(bytes: ByteArray, index: Int): ByteArray? = edit(bytes) { doc ->
        val page = doc.pages.getOrNull(index) ?: return@edit null
        // A new page dictionary that shares the content and resources (they aren't changed in place later:
        // adding to a page appends a new content stream to that page only).
        val dict = COSDictionary(page.cosObject)
        dict.removeItem(COSName.PARENT)
        val copy = PDPage(dict)
        doc.pages.insertAfter(copy, page)
    }

    /** Adds an empty page the size of page [after] right after it (or at the start when [after] is -1). */
    fun addBlank(bytes: ByteArray, after: Int): ByteArray? = edit(bytes) { doc ->
        val n = doc.numberOfPages
        val ref = doc.pages.getOrNull(after.coerceIn(0, (n - 1).coerceAtLeast(0)))
        val blank = PDPage(ref?.mediaBox?.let { PDRectangle(it.lowerLeftX, it.lowerLeftY, it.width, it.height) } ?: PDRectangle.A4)
        ref?.let { blank.rotation = it.rotation }
        when {
            ref == null -> doc.addPage(blank)
            after < 0 -> doc.pages.insertBefore(blank, ref)
            else -> doc.pages.insertAfter(blank, ref)
        }
    }

    /**
     * Where [r] (as the reader sees the page) is in the page's own, unrotated coordinates: x, y, width, height in
     * points from the bottom-left of the crop box.
     */
    fun toPageSpace(box: PDRectangle, rotation: Int, r: PageRect): FloatArray {
        val w = box.width
        val h = box.height
        // Each corner (u, v) -> (x, y): see the comment on [placeImage].
        fun map(u: Float, v: Float): Pair<Float, Float> = when (((rotation % 360) + 360) % 360) {
            90 -> v * w to u * h
            180 -> (1 - u) * w to v * h
            270 -> (1 - v) * w to (1 - u) * h
            else -> u * w to (1 - v) * h
        }
        val (x1, y1) = map(r.left, r.top)
        val (x2, y2) = map(r.right, r.bottom)
        return floatArrayOf(box.lowerLeftX + minOf(x1, x2), box.lowerLeftY + minOf(y1, y2), kotlin.math.abs(x2 - x1), kotlin.math.abs(y2 - y1))
    }

    /** Size of a page in points as the reader sees it (width, height). */
    fun shownSize(bytes: ByteArray, index: Int): Pair<Float, Float>? = PDDocument.load(bytes).use { doc ->
        val page = doc.pages.getOrNull(index) ?: return@use null
        val box = page.cropBox
        if (page.rotation % 180 == 0) box.width to box.height else box.height to box.width
    }

    /**
     * Draws a picture on a page at [rect] (as the reader sees the page). [makeImage] gets the document and the
     * page's rotation and must return the picture already turned by -rotation, so it shows upright.
     *
     * Mapping for a page shown turned clockwise by r degrees, with (u, v) the shown fractions from the top-left and
     * (x, y) the page's own points from the bottom-left: r=0: x=u*W, y=(1-v)*H; r=90: x=v*W, y=u*H;
     * r=180: x=(1-u)*W, y=v*H; r=270: x=(1-v)*W, y=(1-u)*H.
     */
    fun placeImage(bytes: ByteArray, index: Int, rect: PageRect, makeImage: (PDDocument, Int) -> PDImageXObject): ByteArray? = edit(bytes) { doc ->
        val page = doc.pages.getOrNull(index) ?: return@edit null
        val (x, y, w, h) = toPageSpace(page.cropBox, page.rotation, rect).let { listOf(it[0], it[1], it[2], it[3]) }
        val image = makeImage(doc, page.rotation)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.drawImage(image, x, y, w, h)
        }
    }

    private fun com.tom_roush.pdfbox.pdmodel.PDPageTree.getOrNull(i: Int): PDPage? = if (i in 0 until count) get(i) else null
}
