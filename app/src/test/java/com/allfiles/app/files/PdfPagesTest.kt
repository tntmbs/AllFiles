package com.allfiles.app.files

import com.allfiles.app.files.pdf.PageRect
import com.allfiles.app.files.pdf.PdfPages
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class PdfPagesTest {
    /** Three pages told apart by their widths: 100, 200, 300 points. */
    private fun pdf(): ByteArray = PDDocument().use { doc ->
        for (w in listOf(100f, 200f, 300f)) doc.addPage(PDPage(PDRectangle(w, 500f)))
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    private fun widths(bytes: ByteArray): List<Int> = PDDocument.load(bytes).use { d -> d.pages.map { it.mediaBox.width.toInt() } }
    private fun rotations(bytes: ByteArray): List<Int> = PDDocument.load(bytes).use { d -> d.pages.map { it.rotation } }

    @Test fun rotateDeleteMove() {
        val p = pdf()
        assertEquals(listOf(0, 270, 0), rotations(PdfPages.rotate(p, 1, -90)!!))
        assertEquals(listOf(0, 0, 180), rotations(PdfPages.rotate(PdfPages.rotate(p, 2, 90)!!, 2, 90)!!))
        assertEquals(listOf(100, 300), widths(PdfPages.delete(p, 1)!!))
        assertEquals(listOf(200, 100, 300), widths(PdfPages.move(p, 1, 0)!!))
        assertEquals(listOf(200, 300, 100), widths(PdfPages.move(p, 0, 2)!!))
        assertEquals(listOf(100, 300, 200), widths(PdfPages.move(p, 2, 1)!!))
        assertNull(PdfPages.move(p, 0, 0))
        assertNull(PdfPages.rotate(p, 5, 90))
    }

    @Test fun lastPageCantBeDeleted() {
        val one = PdfPages.delete(PdfPages.delete(pdf(), 0)!!, 0)!!
        assertEquals(listOf(300), widths(one))
        assertNull(PdfPages.delete(one, 0))
    }

    @Test fun duplicateAndBlank() {
        val p = pdf()
        val dup = PdfPages.duplicate(p, 0)!!
        assertEquals(listOf(100, 100, 200, 300), widths(dup))
        // The copy is its own page: rotating it leaves the original as it was.
        assertEquals(listOf(0, 90, 0, 0), rotations(PdfPages.rotate(dup, 1, 90)!!))
        assertEquals(listOf(100, 200, 200, 300), widths(PdfPages.addBlank(p, 1)!!))
        assertEquals(4, PdfPages.pageCount(PdfPages.addBlank(p, 2)!!))
    }

    @Test fun shownRectMapsToPageSpace() {
        val box = PDRectangle(0f, 0f, 200f, 400f)
        val r = PageRect(0f, 0f, 0.5f, 0.25f) // top-left quarter-width strip as shown
        // Not rotated: top-left of the page.
        assertArrayEquals(floatArrayOf(0f, 300f, 100f, 100f), PdfPages.toPageSpace(box, 0, r), 0.01f)
        // Shown turned 90° clockwise (shown 400 wide, 200 high): the shown top-left is the page's bottom-left.
        assertArrayEquals(floatArrayOf(0f, 0f, 50f, 200f), PdfPages.toPageSpace(box, 90, r), 0.01f)
        assertArrayEquals(floatArrayOf(100f, 0f, 100f, 100f), PdfPages.toPageSpace(box, 180, r), 0.01f)
        assertArrayEquals(floatArrayOf(150f, 200f, 50f, 200f), PdfPages.toPageSpace(box, 270, r), 0.01f)
    }

    @Test fun readsTheWordsPageByPage() {
        assertNull(PdfPages.text(pdf()))
        val bytes = PDDocument().use { doc ->
            for (word in listOf("first", null, "third")) {
                val page = PDPage(PDRectangle(300f, 300f)); doc.addPage(page)
                if (word != null) com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { c ->
                    c.beginText(); c.setFont(com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12f); c.newLineAtOffset(20f, 200f); c.showText(word); c.endText()
                }
            }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        assertEquals("[Page 1]\nfirst\n[Page 3]\nthird\n", PdfPages.text(bytes))
    }

    @Test fun insertsAnotherPdf() {
        val other = PdfPages.delete(PdfPages.delete(pdf(), 0)!!, 0)!!.let { PdfPages.duplicate(it, 0)!! } // 300, 300
        assertEquals(listOf(100, 300, 300, 200, 300), widths(PdfPages.insert(pdf(), 0, other)!!))
        assertEquals(listOf(100, 200, 300, 300, 300), widths(PdfPages.insert(pdf(), 2, other)!!))
        val protected = PDDocument.load(pdf()).use { d ->
            d.protect(com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy("a", "b", com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()))
            ByteArrayOutputStream().also { d.save(it) }.toByteArray()
        }
        org.junit.Assert.assertThrows(com.allfiles.app.files.pdf.PdfProtectedException::class.java) { PdfPages.insert(pdf(), 0, protected) }
    }

    @Test fun savesSomePages() {
        val turned = PdfPages.rotate(pdf(), 2, 90)!!
        val out = PdfPages.extract(turned, listOf(2..2, 0..1))
        assertEquals(listOf(300, 100, 200), widths(out))
        assertEquals(listOf(90, 0, 0), rotations(out))
    }

    @Test fun numbersThePages() {
        var p = pdf()
        for (i in 1..3) p = PdfPages.rotate(p, 1, 90)!!
        val out = PdfPages.numberPages(p, PdfPages.NumberPlace(top = false, side = 0.5f), firstPage = 1, startAt = 5, total = true)!!
        assertEquals("[Page 2]\n5 / 6\n[Page 3]\n6 / 6\n", PdfPages.text(out))
        // Upright and in the bottom middle, also on a turned page.
        PDDocument.load(out).use { d ->
            for (n in 2..3) {
                val seen = ArrayList<com.tom_roush.pdfbox.text.TextPosition>()
                object : com.tom_roush.pdfbox.text.PDFTextStripper() {
                    override fun processTextPosition(t: com.tom_roush.pdfbox.text.TextPosition) { seen.add(t) }
                }.apply { startPage = n; endPage = n }.getText(d)
                val t = seen.first()
                assertEquals(d.getPage(n - 1).rotation.toFloat(), t.dir) // upright once the page is turned
                val page = d.getPage(n - 1)
                val (w, h) = if (page.rotation % 180 == 0) page.mediaBox.width to page.mediaBox.height else page.mediaBox.height to page.mediaBox.width
                assertEquals(w / 2, (seen.first().x + seen.last().let { it.x + it.width }) / 2, 1f)
                assertEquals(h - 28, t.y, 1f)
            }
        }
        assertNull(PdfPages.numberPages(p, PdfPages.NumberPlace(true, 0f), 7, 1, false))
    }

    @Test fun marksEveryPage() {
        val turned = PdfPages.rotate(pdf(), 1, 90)!!
        val asked = ArrayList<Int>()
        val out = PdfPages.watermark(turned, 200, 100, 0.8f) { doc, r ->
            asked.add(r)
            com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(doc, ByteArray(3).inputStream(), null, 1, 1, 8, com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
        }!!
        assertEquals(listOf(0, 90), asked)
        PDDocument.load(out).use { d -> assertEquals(listOf(1, 1, 1), d.pages.map { p -> p.resources.xObjectNames.count() }) }
    }
}
