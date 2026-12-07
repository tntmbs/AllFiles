package com.allfiles.app.files

import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocRun
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.ImageSize
import com.allfiles.app.ui.viewers.office.RichPara
import com.allfiles.app.ui.viewers.office.TableEdit
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class WordEditTest {
    companion object {
        @BeforeClass @JvmStatic
        fun stax() {
            System.setProperty("org.apache.poi.javax.xml.stream.XMLInputFactory", "com.fasterxml.aalto.stax.InputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLOutputFactory", "com.fasterxml.aalto.stax.OutputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLEventFactory", "com.fasterxml.aalto.stax.EventFactoryImpl")
        }

        /** A 1x1 PNG. */
        val PNG: ByteArray = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
        )
    }

    private fun bytes(doc: XWPFDocument) = ByteArrayOutputStream().also { doc.write(it) }.toByteArray()
    private fun paras(b: List<DocBlock>) = b.filterIsInstance<DocBlock.Para>()
    private fun tables(b: List<DocBlock>) = b.filterIsInstance<DocBlock.Table>()
    private fun para(i: Int?, text: String, changed: Boolean = false, heading: Int? = null) =
        DocxIO.EditPara(i, text, BooleanArray(text.length), BooleanArray(text.length), BooleanArray(text.length), changed, heading)

    private fun docWithTable(): ByteArray {
        val doc = XWPFDocument()
        doc.createParagraph().createRun().setText("Before")
        val t = doc.createTable(2, 2)
        t.getRow(0).getCell(0).text = "a"; t.getRow(0).getCell(1).text = "b"
        t.getRow(1).getCell(0).text = "c"; t.getRow(1).getCell(1).text = "ד"
        // Bold first cell: the look must survive an edit.
        t.getRow(0).getCell(0).paragraphs[0].runs[0].isBold = true
        doc.createParagraph().createRun().setText("After")
        return bytes(doc)
    }

    @Test fun tablesAreEditable() {
        val read = DocxIO.read(docWithTable())
        val t = tables(read).single()
        assertEquals(0, t.editIndex)
        assertEquals(listOf(listOf("a", "b"), listOf("c", "ד")), t.rows)
    }

    @Test fun tableEditAddAndDeleteRows() {
        val original = docWithTable()
        val edit = TableEdit(0, listOf(listOf("a", "b"), listOf("c", "ד")))
        edit.rows[0].cells[0] = "A!"
        edit.addRow()
        edit.rows[2].cells[1] = "חדש"
        edit.deleteRow(edit.rows[1])
        assertTrue(edit.changed)
        val paraEdits = listOf(para(0, "Before"), para(1, "After"))
        val out = DocxIO.write(original, paraEdits, setOf(0, 1), listOf(edit.toEdit()))
        val back = DocxIO.read(out)
        assertEquals(listOf(listOf("A!", "b"), listOf("", "חדש")), tables(back).single().rows)
        assertEquals(listOf("Before", "After"), paras(back).map { it.text })
        XWPFDocument(ByteArrayInputStream(out)).use { assertTrue(it.tables[0].getRow(0).getCell(0).paragraphs[0].runs[0].isBold) }
    }

    @Test fun tableKeepsItsLastRow() {
        val edit = TableEdit(0, listOf(listOf("x")))
        edit.deleteRow(edit.rows[0])
        assertEquals(1, edit.rows.size)
        assertFalse(edit.changed)
    }

    @Test fun mergedCellsAreNotEditable() {
        val doc = XWPFDocument()
        val t = doc.createTable(2, 1)
        t.getRow(0).getCell(0).ctTc.addNewTcPr().addNewVMerge()
        assertNull(tables(DocxIO.read(bytes(doc))).single().editIndex)
    }

    @Test fun headingChangeAddsTheStyleWhenMissing() {
        val doc = XWPFDocument()
        doc.createParagraph().createRun().setText("Title text")
        doc.createParagraph().createRun().setText("Body")
        val out = DocxIO.write(bytes(doc), listOf(para(0, "Title text", heading = 2), para(1, "Body")), setOf(0, 1))
        val back = paras(DocxIO.read(out))
        assertEquals(2, back[0].heading)
        assertEquals(0, back[1].heading)
        // And back to body text.
        val again = DocxIO.write(out, listOf(para(0, "Title text", heading = 0), para(1, "Body")), setOf(0, 1))
        assertEquals(0, paras(DocxIO.read(again))[0].heading)
    }

    @Test fun createMakesAWordCopy() {
        val blocks = listOf(
            DocBlock.Para(listOf(DocRun("Heading")), heading = 1),
            DocBlock.Para(listOf(DocRun("שלום "), DocRun("עולם", bold = true))),
            DocBlock.Para(listOf(DocRun("item")), listPrefix = "•"),
            DocBlock.Table(listOf(listOf("1", "2"), listOf("3"))),
            DocBlock.Picture(PNG, "image/png"),
            DocBlock.Para(listOf(DocRun("line1\nline2\tx"))),
        )
        val back = DocxIO.read(DocxIO.create(blocks))
        val p = paras(back).filter { it.text.isNotEmpty() }
        assertEquals("Heading", p[0].text)
        assertEquals(1, p[0].heading)
        assertEquals("שלום עולם", p[1].text)
        assertTrue(p[1].runs.last().bold)
        assertEquals("• item", p[2].text)
        assertEquals("line1\nline2\tx", p.last().text)
        assertEquals(listOf(listOf("1", "2"), listOf("3", "")), tables(back).single().rows)
        assertEquals(1, back.count { it is DocBlock.Picture })
        // Every paragraph and the table of the copy can be edited.
        assertTrue(p.all { it.editIndex != null })
        assertNotNull(tables(back).single().editIndex)
    }

    @Test fun createHandlesAnEmptyDocument() {
        assertTrue(DocxIO.read(DocxIO.create(emptyList())).size <= 1)
    }

    @Test fun imageSizes() {
        assertEquals(1 to 1, ImageSize.of(PNG))
        // Minimal JPEG header: SOI, APP0 (len 16), SOF0 with height 20, width 30.
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1, 1, 0, 0, 1, 0, 1, 0, 0,
            0xFF.toByte(), 0xC0.toByte(), 0, 11, 8, 0, 20, 0, 30, 1, 1, 0x11, 0,
        )
        assertEquals(30 to 20, ImageSize.of(jpeg))
        assertNull(ImageSize.of(byteArrayOf(1, 2, 3)))
    }

    @Test fun replaceAllKeepsFormatting() {
        val text = "cat Cat cat"
        val p = RichPara(0, text, BooleanArray(text.length) { it < 3 }, BooleanArray(text.length), BooleanArray(text.length), 0)
        assertEquals(2, p.replaceAll("cat", "dog!", ignoreCase = false))
        assertEquals("dog! Cat dog!", p.value.text)
        assertTrue(p.bold.take(4).all { it })
        assertFalse(p.bold[5])
        assertEquals(3, p.replaceAll("DOG", "x", ignoreCase = true) + p.replaceAll("Cat", "y", ignoreCase = false))
        assertEquals("x! y x!", p.value.text)
        assertEquals(0, p.replaceAll("zzz", "q", ignoreCase = true))
    }

    @Test fun headingChangeIsSentOnlyWhenPicked() {
        val p = RichPara(3, "x", BooleanArray(1), BooleanArray(1), BooleanArray(1), 0)
        assertNull(p.toEdit().heading)
        p.changeHeading(2)
        assertEquals(2, p.toEdit().heading)
        assertTrue(p.headingChanged)
    }

    @Test fun tableReplaceAll() {
        val t = TableEdit(0, listOf(listOf("aXa", "b"), listOf("X")))
        assertEquals(2, t.replaceAll("x", "-", ignoreCase = true))
        assertEquals(listOf(listOf("a-a", "b"), listOf("-")), t.texts())
    }

    @Test fun controlCharactersDontBreakTheCopy() {
        assertEquals("ab\ncd\te😀", DocxIO.xmlSafe("a\u0007b\rcd\te\u000B￿😀\uD800"))
        val blocks = listOf(DocBlock.Para(listOf(DocRun("tf1\u000Bns\u0008x\rnext"))))
        assertEquals("tf1nsx\nnext", paras(DocxIO.read(DocxIO.create(blocks))).first().text)
    }
}
