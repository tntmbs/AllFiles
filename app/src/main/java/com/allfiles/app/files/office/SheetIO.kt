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

    /**
     * Changes [sheet] from showing [old] to showing [new]. Added and removed rows really move the rows below them,
     * and only cells whose shown value differs are written, so untouched formulas stay formulas.
     */
    fun applyTable(wb: Workbook, sheet: Sheet, old: List<List<String>>, new: List<List<String>>) {
        fun key(row: List<String>) = row.dropLastWhile { it.isEmpty() }.joinToString("\u0001")
        val from = com.allfiles.app.ai.ParagraphMatch.align(old.map(::key), new.map(::key))
        val kept = from.filterNotNull().toSet()
        for (r in old.indices.reversed()) if (r !in kept) deleteRow(sheet, r)
        for ((r, row) in new.withIndex()) {
            val was = from[r]?.let { old[it] }
            if (was == null) insertRow(sheet, r)
            for (c in 0 until maxOf(row.size, was?.size ?: 0)) {
                val v = row.getOrElse(c) { "" }
                if (v != (was?.getOrNull(c) ?: "")) runCatching { setCell(wb, sheet, r, c, v) }
            }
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

    /**
     * Recalculates every formula, so cells that depend on an edited cell show the new result. A formula POI
     * can't work out (an unknown function, a link to another file) keeps the result Excel saved.
     * Stops after [MAX_RECALC] formulas; Excel recalculates everything on open anyway.
     */
    fun recalc(wb: Workbook) {
        val evaluator = runCatching { wb.creationHelper.createFormulaEvaluator() }.getOrNull() ?: return
        runCatching { evaluator.clearAllCachedResultValues() }
        var n = 0
        for (s in 0 until wb.numberOfSheets) {
            for (row in wb.getSheetAt(s)) for (cell in row) {
                if (cell.cellType != CellType.FORMULA) continue
                if (++n > MAX_RECALC) return
                runCatching { evaluator.evaluateFormulaCell(cell) }
            }
        }
    }

    private const val MAX_RECALC = 20_000

    /** Every sheet's formulas as "C5: =A1+B1" (at most [max] in all). */
    fun formulas(wb: Workbook, max: Int = 3000): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        var n = 0
        for (s in 0 until wb.numberOfSheets) {
            val list = ArrayList<String>()
            for (row in wb.getSheetAt(s)) for (cell in row) {
                if (cell.cellType != CellType.FORMULA || n >= max) continue
                runCatching { list.add("${columnName(cell.columnIndex)}${cell.rowIndex + 1}: =${cell.cellFormula}"); n++ }
            }
            if (list.isNotEmpty()) out[wb.getSheetName(s)] = list
        }
        return out
    }

    /** Index of the last used column of [sheet] (-1 when empty). */
    fun lastColumn(sheet: Sheet): Int {
        var last = -1
        for (row in sheet) last = maxOf(last, row.lastCellNum.toInt() - 1)
        return last
    }

    /** Inserts an empty column at [at]; cells to its right (and formulas pointing at them) move one step. */
    fun insertColumn(sheet: Sheet, at: Int) {
        val last = lastColumn(sheet)
        if (at <= last) sheet.shiftColumns(at, last, 1)
    }

    /** Deletes column [at]; cells to its right move one step back. */
    fun deleteColumn(sheet: Sheet, at: Int) {
        for (row in sheet) row.getCell(at)?.let { row.removeCell(it) }
        val last = lastColumn(sheet)
        if (at < last) sheet.shiftColumns(at + 1, last, -1)
    }

    /** Adds an empty sheet at the end with a free name like "Sheet 2". Returns its index. */
    fun addSheet(wb: Workbook, baseName: String): Int {
        var i = wb.numberOfSheets + 1
        var name = "$baseName $i"
        while (wb.getSheet(name) != null) name = "$baseName ${++i}"
        wb.createSheet(name)
        return wb.numberOfSheets - 1
    }

    /** Renames a sheet. Throws [IllegalArgumentException] for a name Excel doesn't allow or one already used. */
    fun renameSheet(wb: Workbook, index: Int, name: String) {
        val n = name.trim()
        org.apache.poi.ss.util.WorkbookUtil.validateSheetName(n)
        val other = wb.getSheetIndex(n)
        if (other >= 0 && other != index) throw IllegalArgumentException("name in use")
        wb.setSheetName(index, n)
    }

    /** Deletes a sheet; a workbook keeps at least one. */
    fun deleteSheet(wb: Workbook, index: Int): Boolean {
        if (wb.numberOfSheets <= 1) return false
        wb.removeSheetAt(index)
        return true
    }

    private val PLAIN_NUMBER = Regex("-?(0|[1-9]\\d{0,14})(\\.\\d*[1-9])?")

    /**
     * A new .xlsx from shown values (used to edit OpenDocument sheets as an Excel copy). Plain numbers become
     * numbers; everything else ("007", "1,5", "1.50") stays text, so it looks exactly as it did.
     */
    fun fromModel(sheets: List<SheetModel>): ByteArray = org.apache.poi.xssf.usermodel.XSSFWorkbook().use { wb ->
        val used = HashSet<String>()
        for ((i, s) in sheets.withIndex()) {
            var name = runCatching { org.apache.poi.ss.util.WorkbookUtil.createSafeSheetName(s.name.ifBlank { "Sheet${i + 1}" }) }.getOrDefault("Sheet${i + 1}")
            var k = 2
            val base = name.take(28)
            while (!used.add(name.lowercase())) name = "$base ${k++}"
            val sheet = wb.createSheet(name)
            s.rows.forEachIndexed { r, row ->
                if (row.isEmpty()) return@forEachIndexed
                val xr = sheet.createRow(r)
                row.forEachIndexed { c, v ->
                    if (v.isEmpty()) return@forEachIndexed
                    val cell = xr.createCell(c)
                    // Up to 11 digits: Excel shows longer numbers rounded or in E-notation.
                    val isNumber = PLAIN_NUMBER.matches(v) && v != "-0" && v.count { it.isDigit() } <= 11
                    if (isNumber) cell.setCellValue(v.toDouble()) else cell.setCellValue(v)
                }
            }
        }
        if (wb.numberOfSheets == 0) wb.createSheet("Sheet1")
        val out = ByteArrayOutputStream()
        wb.write(out)
        out.toByteArray()
    }

    /** A snapshot of one sheet for display, capped at [maxRows] x [maxColumns]. */
    fun snapshot(sheet: Sheet, maxRows: Int = MAX_ROWS, maxColumns: Int = MAX_COLUMNS): SheetModel {
        val lastRow = sheet.lastRowNum.coerceAtLeast(-1)
        val rowsShown = minOf(lastRow + 1, maxRows)
        var columns = 0
        for (r in 0 until rowsShown) {
            val row = sheet.getRow(r) ?: continue
            columns = maxOf(columns, row.lastCellNum.toInt().coerceAtLeast(0))
        }
        val cols = minOf(columns, maxColumns)
        val rows = ArrayList<List<String>>(rowsShown)
        val looks = ArrayList<List<CellLook?>>(rowsShown)
        val known = HashMap<Int, CellLook?>()
        val plain = CellLook()
        fun look(cell: Cell?): CellLook? {
            val style = cell?.cellStyle ?: return null
            return known.getOrPut(style.index.toInt()) { runCatching { SheetTools.look(sheet.workbook, style) }.getOrNull()?.takeIf { it.copy(format = plain.format) != plain } }
        }
        for (r in 0 until rowsShown) {
            val row = sheet.getRow(r)
            rows.add(if (row == null) emptyList() else List(minOf(cols, row.lastCellNum.toInt().coerceAtLeast(0))) { c -> display(row.getCell(c)) })
            looks.add(if (row == null) emptyList() else List(rows.last().size) { c -> look(row.getCell(c)) })
        }
        return SheetModel(
            name = sheet.sheetName,
            rows = rows,
            columnCount = cols,
            truncated = lastRow + 1 > maxRows || columns > maxColumns,
            rtl = runCatching { sheet.isRightToLeft }.getOrDefault(false),
            looks = looks,
            merged = SheetTools.merged(sheet),
            hidden = SheetTools.hiddenRows(sheet),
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
