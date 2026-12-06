package com.allfiles.app.files.office

import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.FormulaError
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.usermodel.WorkbookFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Spreadsheet helpers for .xlsx and .xls (Apache POI). Formula cells show their cached result (the value
 * Excel saved), so opening a file never needs to recalculate it. Saving asks Excel to recalculate on open.
 */
object SheetIO {
    const val MAX_ROWS = 5000
    const val MAX_COLUMNS = 200

    fun open(bytes: ByteArray): Workbook = WorkbookFactory.create(ByteArrayInputStream(bytes))

    fun write(wb: Workbook): ByteArray {
        wb.setForceFormulaRecalculation(true)
        val out = ByteArrayOutputStream()
        wb.write(out)
        return out.toByteArray()
    }

    private val formatter = DataFormatter()

    /** The text a cell shows, like Excel does (numbers formatted, formulas as their cached result). */
    fun display(cell: Cell?): String {
        if (cell == null) return ""
        return try {
            when (cell.cellType) {
                CellType.FORMULA -> when (cell.cachedFormulaResultType) {
                    CellType.NUMERIC -> {
                        val style = cell.cellStyle
                        if (DateUtil.isCellDateFormatted(cell)) formatter.formatRawCellContents(cell.numericCellValue, style.dataFormat.toInt(), style.dataFormatString)
                        else formatter.formatRawCellContents(cell.numericCellValue, style.dataFormat.toInt(), style.dataFormatString)
                    }
                    CellType.STRING -> cell.richStringCellValue.string
                    CellType.BOOLEAN -> if (cell.booleanCellValue) "TRUE" else "FALSE"
                    CellType.ERROR -> runCatching { FormulaError.forInt(cell.errorCellValue).string }.getOrDefault("#ERR")
                    else -> ""
                }
                else -> formatter.formatCellValue(cell)
            }
        } catch (e: Exception) {
            ""
        }
    }

    /** What the edit dialog shows: "=SUM(A1:A3)" for formulas, the plain value otherwise. */
    fun editText(cell: Cell?): String {
        if (cell == null) return ""
        return try {
            when (cell.cellType) {
                CellType.FORMULA -> "=" + cell.cellFormula
                CellType.NUMERIC -> if (DateUtil.isCellDateFormatted(cell)) formatter.formatCellValue(cell)
                    else numberText(cell.numericCellValue)
                CellType.BOOLEAN -> if (cell.booleanCellValue) "TRUE" else "FALSE"
                else -> formatter.formatCellValue(cell)
            }
        } catch (e: Exception) {
            display(cell)
        }
    }

    fun numberText(d: Double): String =
        if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    /**
     * Sets a cell from what the user typed: "=..." is a formula, a number stays a number, TRUE/FALSE are
     * booleans, anything else is text. Throws [IllegalArgumentException] for a formula POI can't parse.
     */
    fun setCell(wb: Workbook, sheet: Sheet, rowIndex: Int, col: Int, input: String) {
        val row = sheet.getRow(rowIndex) ?: sheet.createRow(rowIndex)
        val cell = row.getCell(col) ?: row.createCell(col)
        val number = input.trim().toDoubleOrNull()
        when {
            input.isEmpty() -> cell.setBlank()
            input.startsWith("=") && input.length > 1 -> {
                try {
                    cell.cellFormula = input.substring(1)
                } catch (e: Exception) {
                    throw IllegalArgumentException(e)
                }
                runCatching { wb.creationHelper.createFormulaEvaluator().evaluateFormulaCell(cell) }
            }
            number != null && !input.trim().startsWith("+") -> cell.setCellValue(number)
            input.equals("TRUE", ignoreCase = true) -> cell.setCellValue(true)
            input.equals("FALSE", ignoreCase = true) -> cell.setCellValue(false)
            else -> cell.setCellValue(input)
        }
    }

    fun insertRow(sheet: Sheet, at: Int) {
        val last = sheet.lastRowNum
        if (sheet.physicalNumberOfRows > 0 && at <= last) sheet.shiftRows(at, last, 1, true, false)
        sheet.createRow(at)
    }

    fun deleteRow(sheet: Sheet, at: Int) {
        val last = sheet.lastRowNum
        sheet.getRow(at)?.let { sheet.removeRow(it) }
        if (at < last) sheet.shiftRows(at + 1, last, -1, true, false)
    }

    /** A snapshot of one sheet for display, capped at [MAX_ROWS] x [MAX_COLUMNS]. */
    fun snapshot(sheet: Sheet): SheetModel {
        val lastRow = sheet.lastRowNum.coerceAtLeast(-1)
        val rowsShown = minOf(lastRow + 1, MAX_ROWS)
        var columns = 0
        for (r in 0 until rowsShown) {
            val row = sheet.getRow(r) ?: continue
            columns = maxOf(columns, row.lastCellNum.toInt().coerceAtLeast(0))
        }
        val cols = minOf(columns, MAX_COLUMNS)
        val rows = ArrayList<List<String>>(rowsShown)
        for (r in 0 until rowsShown) {
            val row = sheet.getRow(r)
            rows.add(if (row == null) emptyList() else List(minOf(cols, row.lastCellNum.toInt().coerceAtLeast(0))) { c -> display(row.getCell(c)) })
        }
        return SheetModel(
            name = sheet.sheetName,
            rows = rows,
            columnCount = cols,
            truncated = lastRow + 1 > MAX_ROWS || columns > MAX_COLUMNS,
        )
    }

    /** "A", "B", ... "Z", "AA"... */
    fun columnName(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append('A' + rem)
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }
}
