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
}
