package com.allfiles.app.files

import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.RtfParser
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SlidesIO
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficeTest {
    companion object {
        @BeforeClass @JvmStatic
        fun stax() {
            System.setProperty("org.apache.poi.javax.xml.stream.XMLInputFactory", "com.fasterxml.aalto.stax.InputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLOutputFactory", "com.fasterxml.aalto.stax.OutputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLEventFactory", "com.fasterxml.aalto.stax.EventFactoryImpl")
        }
    }

    private fun paras(blocks: List<DocBlock>) = blocks.filterIsInstance<DocBlock.Para>()

    @Test fun rtfHebrewAndFormatting() {
        val rtf = "{\\rtf1\\ansi\\ansicpg1255{\\fonttbl{\\f0 Arial;}}\\f0 \\b Bold\\b0  plain\\par \\'f9\\'ec\\'e5\\'ed \\u1488?\\par}"
        val p = paras(RtfParser.parse(rtf))
        assertEquals(2, p.size)
        assertEquals("Bold plain", p[0].text)
        assertTrue(p[0].runs[0].bold)
        assertEquals("שלום א", p[1].text)
    }

    @Test fun docxEditRoundTrip() {
        val doc = XWPFDocument()
        doc.createParagraph().createRun().setText("First")
        doc.createParagraph().createRun().setText("Second")
        doc.createParagraph().createRun().setText("Third")
        val bytes = ByteArrayOutputStream().also { doc.write(it) }.toByteArray()

        val read = paras(DocxIO.read(bytes))
        assertEquals(listOf("First", "Second", "Third"), read.map { it.text })
        val text = "Changed"
        val bold = BooleanArray(text.length) { it < 3 }
        val edits = listOf(
            DocxIO.EditPara(0, text, bold, BooleanArray(text.length), BooleanArray(text.length), changed = true),
            DocxIO.EditPara(null, "New", BooleanArray(3), BooleanArray(3), BooleanArray(3), changed = true),
            // paragraph 1 ("Second") deleted
            DocxIO.EditPara(2, "Third", BooleanArray(5), BooleanArray(5), BooleanArray(5), changed = false),
        )
        val out = DocxIO.write(bytes, edits, setOf(0, 1, 2))
        val after = paras(DocxIO.read(out))
        assertEquals(listOf("Changed", "New", "Third"), after.map { it.text })
        assertTrue(after[0].runs[0].bold)
        assertEquals("Cha", after[0].runs[0].text)
    }

    @Test fun xlsxCachedValuesAndEdit() {
        val wb = XSSFWorkbook()
        val sh = wb.createSheet("Data")
        sh.createRow(0).apply { createCell(0).setCellValue(2.0); createCell(1).setCellValue(3.0) }
        sh.createRow(1).createCell(0).cellFormula = "A1+B1"
        wb.creationHelper.createFormulaEvaluator().evaluateAll()
        val bytes = ByteArrayOutputStream().also { wb.write(it) }.toByteArray()

        val open = SheetIO.open(bytes)
        val snap = SheetIO.snapshot(open.getSheetAt(0))
        assertEquals("5", snap.rows[1][0])
        assertEquals("=A1+B1", SheetIO.editText(open.getSheetAt(0).getRow(1).getCell(0)))
        SheetIO.setCell(open, open.getSheetAt(0), 0, 0, "10")
        SheetIO.insertRow(open.getSheetAt(0), 0)
        val again = SheetIO.open(SheetIO.write(open))
        assertEquals("10", SheetIO.display(again.getSheetAt(0).getRow(1).getCell(0)))
        assertEquals("AA", SheetIO.columnName(26))
    }

    @Test fun pptxTextEdit() {
        val show = XMLSlideShow()
        val slide = show.createSlide()
        slide.createTextBox().apply { text = "Hello" }
        val bytes = ByteArrayOutputStream().also { show.write(it) }.toByteArray()
        val slides = SlidesIO.read(bytes, pptx = true)
        assertEquals("Hello", slides[0].boxes[0].paragraphs[0])
        val out = SlidesIO.write(bytes, listOf(SlidesIO.BoxEdit(0, 0, listOf("שלום", "second"))))
        assertEquals(listOf("שלום", "second"), SlidesIO.read(out, pptx = true)[0].boxes[0].paragraphs)
    }

    private fun odf(content: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("content.xml"))
            z.write(content.toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun odtAndOds() {
        val ns = """xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0""""
        val odt = """<office:document-content $ns><office:automatic-styles><style:style style:name="T1"><style:text-properties fo:font-weight="bold"/></style:style></office:automatic-styles>
            <office:body><office:text><text:h text:outline-level="2">Title</text:h><text:p>Hi <text:span text:style-name="T1">there</text:span></text:p></office:text></office:body></office:document-content>"""
        val blocks = paras(OdfReader.readText(odf(odt)))
        assertEquals(2, blocks[0].heading)
        assertEquals("Hi there", blocks[1].text)
        assertTrue(blocks[1].runs.last().bold)

        val ods = """<office:document-content $ns><office:body><office:spreadsheet><table:table table:name="S1">
            <table:table-row><table:table-cell><text:p>a</text:p></table:table-cell><table:table-cell table:number-columns-repeated="2"><text:p>b</text:p></table:table-cell></table:table-row>
            <table:table-row table:number-rows-repeated="1000"><table:table-cell/></table:table-row></table:table></office:spreadsheet></office:body></office:document-content>"""
        val sheets = OdfReader.readSheets(odf(ods))
        assertEquals("S1", sheets[0].name)
        assertEquals(listOf(listOf("a", "b", "b")), sheets[0].rows)
    }
}
