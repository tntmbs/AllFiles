package com.allfiles.app.files

import com.allfiles.app.files.office.CellAlign
import com.allfiles.app.files.office.CellLook
import com.allfiles.app.files.office.CellRange
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SheetTools
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetToolsTest {
    init { SheetEditTest.stax() }

    /** Runs a check on a new sheet with [rows], as .xlsx and as .xls. */
    private fun both(vararg rows: List<String>, check: (Sheet) -> Unit) {
        for (make in listOf<() -> Workbook>({ XSSFWorkbook() }, { HSSFWorkbook() })) make().use { wb ->
            val s = wb.createSheet("S")
            rows.forEachIndexed { r, row -> row.forEachIndexed { c, v -> if (v.isNotEmpty()) SheetIO.setCell(wb, s, r, c, v) } }
            SheetIO.recalc(wb)
            check(s)
        }
    }

    /** The sheet as it reads back from its saved file. */
    private fun saved(s: Sheet) = SheetIO.open(SheetIO.write(s.workbook)).use { SheetIO.snapshot(it.getSheetAt(0)) }
    private fun shown(s: Sheet): List<List<String>> { SheetIO.recalc(s.workbook); return SheetIO.snapshot(s).rows }

    @Test fun looksSurviveSavingAndKeepTheRest() = both(listOf("1.5", "x")) { s ->
        val cell = s.getRow(0).getCell(0)
        cell.cellStyle = s.workbook.createCellStyle().apply { borderTop = BorderStyle.THICK }
        SheetTools.format(s, CellRange(0, 0, 1, 1)) { it.copy(bold = true, italic = true, underline = true, size = 20f, color = "FF0000", fill = "FFFF00", align = CellAlign.CENTER, format = "0.00") }
        val m = saved(s)
        assertEquals("1.50", m.rows[0][0])
        val want = CellLook(true, true, true, 20f, "FF0000", "FFFF00", CellAlign.CENTER, "0.00")
        assertEquals(want, m.look(0, 0)); assertEquals(want, m.look(1, 1))
        assertEquals(BorderStyle.THICK, s.getRow(0).getCell(0).cellStyle.borderTop)
        SheetTools.format(s, CellRange(0, 0)) { CellLook() }
        assertNull(saved(s).look(0, 0))
        assertEquals(want, saved(s).look(0, 1))
    }

    @Test fun formulasMoveLikeInExcel() = both(listOf("1")) { s ->
        assertEquals("B3+\$A\$1+\$A3+B\$1", SheetTools.moved(s, "A1+\$A\$1+\$A1+A\$1", 2, 1))
        assertEquals("SUM(A3:B4)", SheetTools.moved(s, "SUM(A2:B3)", 1, 0))
        assertEquals("SUM(A:A)", SheetTools.moved(s, "SUM(A:A)", 5, 0))
        assertEquals("#REF!", SheetTools.moved(s, "A1", -1, 0))
    }

    @Test fun copyAndPaste() = both(listOf("1", "2", "=A1+B1"), listOf("3", "4")) { s ->
        SheetTools.format(s, CellRange(0, 2)) { it.copy(bold = true) }
        SheetTools.paste(s, CellRange(1, 2), SheetTools.copy(s, CellRange(0, 2)))
        assertEquals("7", shown(s)[1][2])
        assertTrue(SheetIO.snapshot(s).look(1, 2)!!.bold)
        // One cell into many.
        SheetTools.paste(s, CellRange(3, 0, 4, 1), SheetTools.copy(s, CellRange(0, 0)))
        assertEquals(listOf(listOf("1", "1"), listOf("1", "1")), shown(s).drop(3).map { it.take(2) })
        SheetTools.pasteText(s, CellRange(5, 0), listOf(listOf("5", "=2*4", "שלום"), listOf("=not a formula(")))
        assertEquals(listOf("5", "8", "שלום"), shown(s)[5].take(3))
        assertEquals("=not a formula(", shown(s)[6][0])
    }

    @Test fun fillGoesOnWithSeriesAndFormulas() = both(listOf("10", "=A1*2", "x"), listOf("20")) { s ->
        SheetTools.fill(s, CellRange(0, 0, 3, 0), down = true)
        SheetTools.fill(s, CellRange(0, 1, 3, 2), down = true)
        assertEquals(listOf(listOf("10", "20", "x"), listOf("20", "40", "x"), listOf("30", "60", "x"), listOf("40", "80", "x")), shown(s))
        SheetTools.fill(s, CellRange(0, 2, 0, 4), down = false)
        assertEquals(listOf("x", "x", "x"), shown(s)[0].drop(2))
    }

    @Test fun mergeAndSplit() = both(listOf("a", "b"), listOf("c", "d")) { s ->
        SheetTools.merge(s, CellRange(0, 0, 0, 1))
        assertEquals(listOf(CellRange(0, 0, 0, 1)), saved(s).merged)
        assertEquals(listOf("a", ""), saved(s).rows[0])
        SheetTools.merge(s, CellRange(0, 0, 1, 1))
        assertEquals(1, saved(s).merged.size)
        assertTrue(SheetTools.unmerge(s, CellRange(1, 1)))
        assertTrue(saved(s).merged.isEmpty())
    }

    @Test fun sortMovesWholeRowsWithTheirFormulas() =
        both(listOf("Name", "N", "Twice"), listOf("b", "10", "=B2*2"), listOf("ג", "", "=B3*2"), listOf("a", "9", "=B4*2"), listOf("c", "text", "1")) { s ->
            assertTrue(SheetTools.hasHeader(s))
            SheetTools.format(s, CellRange(3, 0)) { it.copy(bold = true) }
            SheetTools.sort(s, 1, ascending = true, header = true)
            assertEquals(listOf(listOf("Name", "N", "Twice"), listOf("a", "9", "18"), listOf("b", "10", "20"), listOf("c", "text", "1"), listOf("ג", "", "0")), shown(s))
            assertTrue(SheetIO.snapshot(s).look(1, 0)!!.bold)
            assertNull(SheetIO.snapshot(s).look(3, 0))
            SheetTools.sort(s, 1, ascending = false, header = true)
            assertEquals(listOf("Name", "c", "b", "a", "ג"), shown(s).map { it[0] }) // empty stays last
            assertEquals(shown(s), saved(s).rows)
            SheetTools.merge(s, CellRange(1, 0, 2, 0))
            assertThrows(IllegalStateException::class.java) { SheetTools.sort(s, 0, true, true) }
        }

    @Test fun filterHidesRowsAndComesOff() = both(listOf("City", "N"), listOf("Haifa", "1"), listOf("Eilat", "2"), listOf("Haifa", "3"), listOf("", "4")) { s ->
        SheetTools.filter(s, 0, setOf("Haifa", ""))
        assertEquals(setOf(2), saved(s).hidden)
        assertEquals(5, saved(s).rows.size)
        SheetTools.sort(s, 1, ascending = false, header = true)
        assertEquals("Eilat", shown(s)[SheetTools.hiddenRows(s).single()][0])
        SheetTools.filter(s, 1, setOf("1"))
        assertEquals(3, saved(s).hidden.size)
        SheetTools.filter(s, 0, null)
        assertTrue(saved(s).hidden.isEmpty())
    }

    @Test fun theFilterIsWrittenForExcel() = XSSFWorkbook().use { wb ->
        val s = wb.createSheet("S")
        listOf("City", "Haifa", "A&B <x>", "").forEachIndexed { r, v -> s.createRow(r).createCell(0).setCellValue(v) }
        SheetTools.filter(s, 0, setOf("A&B <x>", ""))
        XSSFWorkbook(SheetIO.write(wb).inputStream()).use { back ->
            val xml = back.getSheetAt(0).ctWorksheet.autoFilter.toString()
            assertTrue(xml, xml.contains("ref=\"A1:A4\"") && xml.contains("colId=\"0\"") && xml.contains("blank=\"1\"") && xml.contains("<main:filter val=\"A&amp;B &lt;x>\"/>"))
        }
    }

    @Test fun findAndReplace() = both(listOf("cat Cat", "12", "=A1"), listOf("dog", "", "\u05D0")) { s ->
        val rows = shown(s)
        assertEquals(listOf(0 to 0, 0 to 2), SheetTools.find(rows, "CAT", matchCase = false))
        assertEquals(emptyList<Pair<Int, Int>>(), SheetTools.find(rows, "CAT", matchCase = true))
        assertEquals(1, SheetTools.replace(s, "cat", "x", matchCase = true))
        assertEquals(1, SheetTools.replace(s, "2", "5", matchCase = true))
        assertEquals(listOf("x Cat", "15", "x Cat"), shown(s)[0])
        assertEquals(org.apache.poi.ss.usermodel.CellType.NUMERIC, s.getRow(0).getCell(1).cellType)
        assertFalse(s.getRow(0).getCell(2).cellFormula.isEmpty())
    }
}
