package com.allfiles.app.files

import com.allfiles.app.files.convert.Blocks
import com.allfiles.app.files.convert.PdfTools
import com.allfiles.app.files.create.NewFiles
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.create.Template
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.files.scan.LiveText
import com.allfiles.app.files.scan.OcrEngine
import com.allfiles.app.files.scan.OcrWord
import com.allfiles.app.files.scan.ScanFilter
import com.allfiles.app.files.scan.ScanPixels
import com.allfiles.app.files.scan.TableBuilder
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class CreateConvertScanTest {

    @Test fun everyNewFileAndTemplateOpens() {
        for (he in listOf(true, false)) {
            for (t in NewType.entries) {
                val b = NewFiles.blank(t, he)
                assertEquals(t.name, t.kind, FileTypeDetector.detect("x.${t.ext}", t.mime, b).kind)
            }
            for (t in Template.entries) {
                val b = NewFiles.fromTemplate(t, he)
                when (t.type) {
                    NewType.DOCUMENT -> assertTrue(t.name, DocxIO.read(b).size > 5)
                    NewType.PRESENTATION -> assertEquals(6, SlidesIO.read(b, true).size)
                    else -> SheetIO.open(b).use { wb ->
                        assertEquals(he, wb.getSheetAt(0).isRightToLeft)
                        val cells = SheetIO.snapshot(wb.getSheetAt(0)).rows.flatten()
                        assertTrue(t.name, cells.none { it.startsWith("#") || it.startsWith("=") })
                    }
                }
            }
        }
    }

    @Test fun budgetFormulasWork() {
        SheetIO.open(NewFiles.fromTemplate(Template.BUDGET, false)).use { wb ->
            val s = wb.getSheetAt(0)
            SheetIO.setCell(wb, s, 1, 2, "500")
            SheetIO.setCell(wb, s, 7, 2, "120.5")
            SheetIO.recalc(wb)
            assertEquals("379.5", SheetIO.display(s.getRow(13).getCell(2)))
        }
    }

    @Test fun htmlBecomesBlocks() {
        val b = Blocks.fromHtml("<html><head><title>T</title></head><body><h1>כותרת</h1><p>Hello <b>big</b> world &amp; co</p><ol><li>one</li><li>two</li></ol><table><tr><td>a</td><td>b</td></tr><tr><td>1</td><td>2</td></tr></table></body></html>")
        assertEquals("כותרת", (b[0] as DocBlock.Para).text)
        assertEquals(1, (b[0] as DocBlock.Para).heading)
        assertEquals("Hello big world & co", (b[1] as DocBlock.Para).text)
        assertTrue((b[1] as DocBlock.Para).runs.any { it.bold && it.text == "big" })
        assertEquals("2.", (b[3] as DocBlock.Para).listPrefix)
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), (b[4] as DocBlock.Table).rows)
        val md = Blocks.toMarkdown(b)
        assertTrue(md, md.contains("# כותרת") && md.contains("**big**") && md.contains("| a | b |"))
    }

    @Test fun printedLinesBecomeParagraphs() {
        val text = "This is the first line of a paragraph that\ncontinues on the next line and ends here.\nA new paragraph starts after the full stop.\n\nLast one"
        assertEquals(3, Blocks.joinLines(text).size)
        assertEquals("This is the first line of a paragraph that continues on the next line and ends here.", Blocks.joinLines(text)[0])
        // Short lines (a list, an address) stay apart.
        assertEquals(listOf("milk", "bread", "eggs"), Blocks.joinLines("milk\nbread\neggs"))
    }

    @Test fun pageRanges() {
        assertEquals(listOf(0..2, 4..4), Blocks.parseRanges("1-3, 5", 10))
        for (bad in listOf("", "0", "3-1", "11", "a", "1-")) assertNull(bad, Blocks.parseRanges(bad, 10))
    }

    @Test fun mergeAndSplit() {
        fun pdf(vararg widths: Float) = File.createTempFile("pdf", ".pdf").apply {
            deleteOnExit()
            PDDocument().use { d -> widths.forEach { d.addPage(PDPage(PDRectangle(it, 500f))) }; d.save(this) }
        }
        val a = pdf(100f, 200f)
        val b = pdf(300f)
        val merged = File.createTempFile("merged", ".pdf").apply { deleteOnExit(); outputStream().use { PdfTools.merge(listOf(b, a), it) } }
        assertEquals(3, PdfTools.pages(merged))
        val part = ByteArrayOutputStream().also { PdfTools.extract(merged, listOf(2..2, 0..0), it) }.toByteArray()
        PDDocument.load(part).use { assertEquals(listOf(200f, 300f), it.pages.map { p -> p.mediaBox.width }) }
    }

    private fun word(t: String, left: Int, top: Int, w: Int = 60, h: Int = 20) = OcrWord(t, left, top, left + w, top + h)

    @Test fun hebrewTableStartsOnTheRight() {
        val r = TableBuilder.build(
            listOf(
                word("מקצוע", 500, 10), word("ציון", 300, 12), word("הערות", 100, 9),
                word("מתמטיקה", 490, 60, 80), word("95", 310, 61, 30),
                word("ספרות", 510, 110), word("88", 312, 112, 30), word("טוב", 130, 110, 30), word("מאוד", 92, 110, 30),
            ),
        )
        assertTrue(r.rtl)
        assertEquals(listOf(listOf("מקצוע", "ציון", "הערות"), listOf("מתמטיקה", "95", ""), listOf("ספרות", "88", "טוב מאוד")), r.rows)
    }

    @Test fun englishTableWithTitleAcross() {
        val r = TableBuilder.build(
            listOf(
                word("Grades", 100, 0, 90), word("2026", 200, 0, 300),
                word("Name", 0, 50), word("Test", 200, 50), word("Final", 400, 50),
                word("Dana", 0, 100), word("90", 210, 100, 30), word("|", 300, 100, 3), word("95", 410, 100, 30),
            ),
        )
        assertFalse(r.rtl)
        assertEquals(listOf("Name", "Test", "Final"), r.rows[1])
        assertEquals(listOf("Dana", "90", "95"), r.rows[2])
    }

    @Test fun shadowsDisappear() {
        // A page that gets darker to one side, with ink strokes on it.
        val w = 400
        val h = 300
        fun paper(x: Int) = 235 - x * 130 / w
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val v = if (y % 30 in 10..13 && x % 20 < 12) paper(x) / 4 else paper(x)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        for (f in listOf(ScanFilter.CLEAN, ScanFilter.BLACK_WHITE)) {
            val out = px.copyOf()
            ScanPixels.apply(out, w, h, f)
            for (x in listOf(17, 197, 377)) assertTrue("$f paper at $x", ScanPixels.luma(out[22 * w + x]) > 240)
            for (x in listOf(5, 205, 385)) assertTrue("$f ink at $x", ScanPixels.luma(out[42 * w + x]) < 60)
        }
    }

    @Test fun tableLinesAreRemovedAndLettersStay() {
        val w = 600
        val h = 200
        val black = 0xFF shl 24
        val px = IntArray(w * h) { -1 }
        for (x in 0 until w) for (y in 50..52) px[y * w + x] = black
        for (y in 100..114) for (x in 100..103) px[y * w + x] = black
        assertFalse(ScanPixels.removeLines(px, w, h))
        assertEquals(-1, px[51 * w + 300])
        assertEquals(black, px[107 * w + 101])
    }

    @Test fun aGridIsATable() {
        val n = 400
        val px = IntArray(n * n) { i -> if (i % n % 120 in 10..12 || i / n % 120 in 10..12) 0xFF shl 24 else -1 }
        assertTrue(ScanPixels.removeLines(px, n, n))
        assertTrue(px.all { it == -1 })
    }

    @Test fun leftoverTableLinesGoAndLettersStay() {
        val w = 700
        val h = 700
        val black = 0xFF shl 24
        val px = IntArray(w * h) { -1 }
        for (x in 100 until 180) for (y in 50..51) px[(y + x / 60) * w + x] = black // a thin, tilted piece of a line
        for (y in 100..130) for (x in 100..104) px[y * w + x] = black // "1"
        ScanPixels.removeThinMarks(px, w, h)
        assertEquals(1, px.filter { it == black }.let { if (it.size == 31 * 5) 1 else it.size })
    }

    @Test fun tiltIsFound() {
        val w = 700
        val h = 700
        val black = 0xFF shl 24
        for (deg in listOf(0.0, 2.0, -3.5)) {
            val px = IntArray(w * h) { -1 }
            val slope = kotlin.math.tan(Math.toRadians(deg))
            for (line in 1..10) for (x in 60 until 640) if (x % 14 < 10) for (t in 0..9) {
                val y = (line * 60 + x * slope).toInt() + t
                if (y in 0 until h) px[y * w + x] = black
            }
            assertEquals(deg, ScanPixels.tilt(px, w, h).toDouble(), 0.35)
        }
    }

    @Test fun secondLookRules() {
        fun w(t: String, sure: Float = 90f) = OcrWord(t, 0, 0, 10, 10, sure)
        assertTrue(OcrEngine.betterNumber(w("8"), "88", 90))
        assertFalse(OcrEngine.betterNumber(w("88"), "8", 95))
        assertFalse(OcrEngine.betterNumber(w("88"), "B8", 95))
        assertTrue(OcrEngine.betterInHebrew(w("NIM", 70f), "והוא", 85))
        assertFalse(OcrEngine.betterInHebrew(w("Word", 92f), "סזסע", 40))
        assertFalse(OcrEngine.betterInHebrew(w("Docs"), "0005", 95))
    }

    @Test fun hebrewHyphenAtTheEndOfALine() {
        assertEquals(
            listOf("צמחים הופכים אור שמש, מים ופחמן דו-חמצני לסוכר ולחמצן בעלים"),
            Blocks.joinLines("צמחים הופכים אור שמש, מים ופחמן דו-\nחמצני לסוכר ולחמצן בעלים"),
        )
    }

    @Test fun rightToLeftSheetsAreMarked() {
        SheetIO.open(NewFiles.sheet("גיליון", true, listOf(listOf("א", "ב")))).use { assertTrue(SheetIO.snapshot(it.getSheetAt(0)).rtl) }
        SheetIO.open(NewFiles.sheet("Sheet", false, listOf(listOf("a", "b")))).use { assertFalse(SheetIO.snapshot(it.getSheetAt(0)).rtl) }
    }

    @Test fun pageCorners() {
        assertTrue(ScanPixels.validQuad(listOf(0f to 0f, 1f to 0.1f, 0.9f to 1f, 0.1f to 0.9f)))
        assertFalse(ScanPixels.validQuad(listOf(1f to 0f, 0f to 0f, 1f to 1f, 0f to 1f)))
    }

    @Test fun liveTextKeepsTheBestReading() {
        val l = LiveText()
        assertTrue(l.offer("The quick brown fox jumps", 80))
        assertFalse(l.offer("The quick brwn fox", 60))
        assertEquals("The quick brown fox jumps", l.text)
        assertTrue(l.offer("The quick brown fox jumps over", 90))
        // Another page needs two frames in a row.
        assertFalse(l.offer("שלום עולם זה דף אחר", 85))
        assertTrue(l.offer("שלום עולם זה דף אחר", 85))
        assertFalse(l.offer("~ |", 90))
        assertFalse(LiveText().offer("ilk / ייה ne\n. ... יי\nה | םמ 1", 52))
    }
}
