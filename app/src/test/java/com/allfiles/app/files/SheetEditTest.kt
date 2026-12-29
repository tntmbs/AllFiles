package com.allfiles.app.files

import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SheetModel
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class SheetEditTest {
    companion object {
        @BeforeClass @JvmStatic
        fun stax() {
            System.setProperty("org.apache.poi.javax.xml.stream.XMLInputFactory", "com.fasterxml.aalto.stax.InputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLOutputFactory", "com.fasterxml.aalto.stax.OutputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLEventFactory", "com.fasterxml.aalto.stax.EventFactoryImpl")
        }
    }

    private fun book(): XSSFWorkbook {
        val wb = XSSFWorkbook()
        val s = wb.createSheet("Data")
        s.createRow(0).apply { createCell(0).setCellValue(1.0); createCell(1).setCellValue(2.0); createCell(2).cellFormula = "A1+B1" }
        wb.creationHelper.createFormulaEvaluator().evaluateAll()
        val other = wb.createSheet("Other")
        other.createRow(0).createCell(0).cellFormula = "Data!C1*10"
        wb.creationHelper.createFormulaEvaluator().evaluateAll()
        return wb
    }

    @Test fun listsFormulasForTheAi() {
        book().use { wb -> assertEquals(mapOf("Data" to listOf("C1: =A1+B1"), "Other" to listOf("A1: =Data!C1*10")), SheetIO.formulas(wb)) }
    }

    @Test fun dependentFormulasUpdateAfterAnEdit() {
        book().use { wb ->
            SheetIO.setCell(wb, wb.getSheet("Data"), 0, 0, "5")
            SheetIO.recalc(wb)
            assertEquals("7", SheetIO.display(wb.getSheet("Data").getRow(0).getCell(2)))
            assertEquals("70", SheetIO.display(wb.getSheet("Other").getRow(0).getCell(0)))
        }
    }

    @Test fun aNewTableKeepsFormulasWhenRowsAreAddedAndRemoved() {
        XSSFWorkbook().use { wb ->
            val s = wb.createSheet("S")
            listOf("Name", "Ann", "Bob", "Cid").forEachIndexed { r, n ->
                s.createRow(r).apply {
                    createCell(0).setCellValue(n)
                    if (r > 0) { createCell(1).setCellValue(r.toDouble()); createCell(2).cellFormula = "B${r + 1}*2" }
                }
            }
            SheetIO.recalc(wb)
            val old = SheetIO.snapshot(s).rows
            val new = listOf(old[0], old[1], listOf("New", "9", "=B3*2"), listOf("Bob", "20", "4"))
            SheetIO.applyTable(wb, s, old, new)
            SheetIO.recalc(wb)
            assertEquals(listOf(listOf("Name"), listOf("Ann", "1", "2"), listOf("New", "9", "18"), listOf("Bob", "20", "40")), SheetIO.snapshot(s).rows.map { it.dropLastWhile(String::isEmpty) })
            assertEquals("B4*2", s.getRow(3).getCell(2).cellFormula)
        }
    }

    @Test fun unknownFunctionsKeepTheirSavedResult() {
        XSSFWorkbook().use { wb ->
            val c = wb.createSheet("S").createRow(0).createCell(0)
            c.cellFormula = "1+1"
            wb.creationHelper.createFormulaEvaluator().evaluateAll()
            // Pretend Excel saved a result for a function POI doesn't know.
            c.ctCell.f.stringValue = "NOSUCHFUNCTION(1)"
            SheetIO.recalc(wb)
            assertEquals(CellType.FORMULA, c.cellType)
            assertEquals("2", SheetIO.display(c))
        }
    }

    @Test fun insertAndDeleteColumnsMoveFormulas() {
        book().use { wb ->
            val s = wb.getSheet("Data")
            SheetIO.insertColumn(s, 1)
            assertEquals("", SheetIO.display(s.getRow(0).getCell(1)))
            assertEquals("2", SheetIO.display(s.getRow(0).getCell(2)))
            assertEquals("A1+C1", s.getRow(0).getCell(3).cellFormula)
            SheetIO.deleteColumn(s, 1)
            assertEquals("2", SheetIO.display(s.getRow(0).getCell(1)))
            assertEquals("A1+B1", s.getRow(0).getCell(2).cellFormula)
            SheetIO.recalc(wb)
            assertEquals("3", SheetIO.display(s.getRow(0).getCell(2)))
        }
    }

    @Test fun sheetsAddRenameDelete() {
        book().use { wb ->
            val i = SheetIO.addSheet(wb, "Sheet")
            assertEquals(2, i)
            assertEquals("Sheet 3", wb.getSheetName(i))
            SheetIO.renameSheet(wb, i, "גיליון חדש")
            assertEquals("גיליון חדש", wb.getSheetName(i))
            assertTrue(runCatching { SheetIO.renameSheet(wb, i, "Data") }.isFailure)
            assertTrue(runCatching { SheetIO.renameSheet(wb, i, "a/b") }.isFailure)
            assertTrue(runCatching { SheetIO.renameSheet(wb, i, "") }.isFailure)
            assertTrue(SheetIO.deleteSheet(wb, i))
            assertTrue(SheetIO.deleteSheet(wb, 1))
            assertFalse(SheetIO.deleteSheet(wb, 0))
            assertEquals(1, wb.numberOfSheets)
        }
    }

    @Test fun excelCopyKeepsWhatWasShown() {
        val model = listOf(
            SheetModel("Sales", listOf(listOf("Item", "Qty", "Code", "Price"), listOf("תפוח", "12", "007", "1.50"), emptyList(), listOf("", "-3.25", "1,5", "123456789012")), 4),
            SheetModel("Sales", listOf(listOf("dup name")), 1),
            SheetModel("Bad/Name?", listOf(listOf("x")), 1),
        )
        val bytes = SheetIO.fromModel(model)
        SheetIO.open(bytes).use { wb ->
            assertEquals(3, wb.numberOfSheets)
            val back = SheetIO.snapshot(wb.getSheetAt(0))
            assertEquals(listOf("Item", "Qty", "Code", "Price"), back.rows[0])
            assertEquals(listOf("תפוח", "12", "007", "1.50"), back.rows[1])
            assertEquals(listOf("", "-3.25", "1,5", "123456789012"), back.rows[3])
            val r = wb.getSheetAt(0).getRow(1)
            assertEquals(CellType.NUMERIC, r.getCell(1).cellType)
            assertEquals(CellType.STRING, r.getCell(2).cellType)
            assertEquals(CellType.STRING, r.getCell(3).cellType)
            assertTrue(wb.getSheetName(1) != wb.getSheetName(0))
            assertFalse(wb.getSheetName(2).contains("/"))
        }
    }
}
