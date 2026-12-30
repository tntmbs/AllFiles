package com.allfiles.app.files.office

import org.apache.poi.hssf.usermodel.HSSFEvaluationWorkbook
import org.apache.poi.hssf.usermodel.HSSFFont
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.formula.FormulaParser
import org.apache.poi.ss.formula.FormulaRenderer
import org.apache.poi.ss.formula.FormulaType
import org.apache.poi.ss.formula.ptg.AreaPtgBase
import org.apache.poi.ss.formula.ptg.Ptg
import org.apache.poi.ss.formula.ptg.RefPtgBase
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.Font
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.util.CellRangeAddress
import org.apache.poi.xssf.usermodel.XSSFCellStyle
import org.apache.poi.xssf.usermodel.XSSFColor
import org.apache.poi.xssf.usermodel.XSSFEvaluationWorkbook
import org.apache.poi.xssf.usermodel.XSSFFont
import org.apache.poi.xssf.usermodel.XSSFSheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook

/** A block of cells, both ends included. */
data class CellRange(val row1: Int, val col1: Int, val row2: Int = row1, val col2: Int = col1) {
    val single: Boolean get() = row1 == row2 && col1 == col2
    val rows: IntRange get() = row1..row2
    val cols: IntRange get() = col1..col2
    operator fun contains(cell: Pair<Int, Int>) = cell.first in rows && cell.second in cols
    fun meets(o: CellRange) = row1 <= o.row2 && o.row1 <= row2 && col1 <= o.col2 && o.col1 <= col2
    /** The smallest block with both corners. */
    companion object {
        fun of(r1: Int, c1: Int, r2: Int, c2: Int) = CellRange(minOf(r1, r2), minOf(c1, c2), maxOf(r1, r2), maxOf(c1, c2))
    }
    override fun toString() = SheetIO.columnName(col1) + (row1 + 1) + if (single) "" else ":" + SheetIO.columnName(col2) + (row2 + 1)
}

enum class CellAlign { LEFT, CENTER, RIGHT }

/** What the app shows of a cell's look; colours are "RRGGBB". */
data class CellLook(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    /** Points, or null for the workbook's normal size. */
    val size: Float? = null,
    val color: String? = null,
    val fill: String? = null,
    val align: CellAlign? = null,
    /** Excel's number format ("0.00%"). */
    val format: String = "General",
)

/** Formatting, sorting, filtering, copying and merging of cells in .xlsx and .xls files. */
object SheetTools {
    // --------------------------------------------------------------------------------------- looks

    private fun hex(rgb: ByteArray?): String? = rgb?.takeIf { it.size >= 3 }?.takeLast(3)?.joinToString("") { "%02X".format(it) }

    fun look(wb: Workbook, style: CellStyle): CellLook {
        val font = wb.getFontAt(style.fontIndex)
        val normal = wb.getFontAt(0).fontHeightInPoints
        return CellLook(
            bold = font.bold,
            italic = font.italic,
            underline = font.underline != Font.U_NONE,
            size = font.fontHeightInPoints.takeIf { it != normal }?.toFloat(),
            color = runCatching { when (font) {
                is XSSFFont -> font.xssfColor?.let { hex(it.rgbWithTint) }
                is HSSFFont -> font.getHSSFColor(wb as HSSFWorkbook)?.takeIf { font.color != Font.COLOR_NORMAL }?.triplet?.let { t -> t.joinToString("") { "%02X".format(it.toInt() and 0xFF) } }
                else -> null
            } }.getOrNull(),
            fill = if (style.fillPattern != FillPatternType.SOLID_FOREGROUND) null else runCatching { when (style) {
                is XSSFCellStyle -> style.fillForegroundXSSFColor?.let { hex(it.rgbWithTint) }
                else -> (wb as HSSFWorkbook).customPalette.getColor(style.fillForegroundColor)?.triplet?.let { t -> t.joinToString("") { "%02X".format(it.toInt() and 0xFF) } }
            } }.getOrNull(),
            align = when (style.alignment) {
                HorizontalAlignment.LEFT -> CellAlign.LEFT
                HorizontalAlignment.CENTER, HorizontalAlignment.CENTER_SELECTION -> CellAlign.CENTER
                HorizontalAlignment.RIGHT -> CellAlign.RIGHT
                else -> null
            },
            format = style.dataFormatString ?: "General",
        )
    }

    private fun rgb(hex: String) = ByteArray(3) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun hssfColor(wb: HSSFWorkbook, hex: String): Short = rgb(hex).let { wb.customPalette.findSimilarColor(it[0], it[1], it[2]).index }

    /** A style like [old] with only what differs between [from] and [to] changed, so borders, fonts... stay. */
    private fun styled(wb: Workbook, old: CellStyle, from: CellLook, to: CellLook): CellStyle {
        val style = wb.createCellStyle()
        style.cloneStyleFrom(old)
        if (from.copy(fill = null, align = null, format = "") != to.copy(fill = null, align = null, format = "")) {
            val was = wb.getFontAt(old.fontIndex)
            val f = wb.createFont()
            f.fontName = was.fontName
            f.fontHeightInPoints = if (from.size == to.size) was.fontHeightInPoints else to.size?.toInt()?.toShort() ?: wb.getFontAt(0).fontHeightInPoints
            f.bold = to.bold
            f.italic = to.italic
            f.strikeout = was.strikeout
            f.typeOffset = was.typeOffset
            f.underline = if (from.underline == to.underline) was.underline else if (to.underline) Font.U_SINGLE else Font.U_NONE
            when {
                from.color == to.color -> if (was is XSSFFont && f is XSSFFont) was.xssfColor?.let { f.setColor(it) } else f.color = was.color
                to.color == null -> {}
                f is XSSFFont -> f.setColor(XSSFColor(rgb(to.color), null))
                else -> f.color = hssfColor(wb as HSSFWorkbook, to.color)
            }
            style.setFont(f)
        }
        if (from.fill != to.fill) {
            if (to.fill == null) style.fillPattern = FillPatternType.NO_FILL
            else {
                if (style is XSSFCellStyle) style.setFillForegroundColor(XSSFColor(rgb(to.fill), null)) else style.fillForegroundColor = hssfColor(wb as HSSFWorkbook, to.fill)
                style.fillPattern = FillPatternType.SOLID_FOREGROUND
            }
        }
        if (from.align != to.align) style.alignment = when (to.align) {
            null -> HorizontalAlignment.GENERAL
            CellAlign.LEFT -> HorizontalAlignment.LEFT
            CellAlign.CENTER -> HorizontalAlignment.CENTER
            CellAlign.RIGHT -> HorizontalAlignment.RIGHT
        }
        if (from.format != to.format) style.dataFormat = wb.createDataFormat().getFormat(to.format)
        return style
    }

    /** Changes the look of every cell in [range], also of empty ones. */
    fun format(sheet: Sheet, range: CellRange, change: (CellLook) -> CellLook) {
        val wb = sheet.workbook
        val made = HashMap<Int, CellStyle>()
        for (r in range.rows) {
            val row = sheet.getRow(r) ?: sheet.createRow(r)
            for (c in range.cols) {
                val cell = row.getCell(c) ?: row.createCell(c)
                val old = cell.cellStyle
                cell.cellStyle = made.getOrPut(old.index.toInt()) {
                    val from = look(wb, old)
                    val to = change(from)
                    if (to == from) old else styled(wb, old, from, to)
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------ contents

    /** What is in a cell, without its place. */
    data class Content(val formula: String? = null, val number: Double? = null, val text: String? = null, val bool: Boolean? = null, val look: CellLook? = null)

    private fun content(cell: Cell?): Content = when (cell?.cellType) {
        CellType.FORMULA -> Content(formula = cell.cellFormula)
        CellType.NUMERIC -> Content(number = cell.numericCellValue)
        CellType.STRING -> Content(text = cell.stringCellValue)
        CellType.BOOLEAN -> Content(bool = cell.booleanCellValue)
        else -> Content()
    }

    private fun put(sheet: Sheet, r: Int, c: Int, v: Content, dr: Int, dc: Int) {
        val empty = v.formula == null && v.number == null && v.text == null && v.bool == null
        val cell = sheet.getRow(r)?.getCell(c) ?: if (empty) return else (sheet.getRow(r) ?: sheet.createRow(r)).createCell(c)
        when {
            v.formula != null -> cell.cellFormula = moved(sheet, v.formula, dr, dc)
            v.number != null -> { cell.setBlank(); cell.setCellValue(v.number) }
            v.text != null -> { cell.setBlank(); cell.setCellValue(v.text) }
            v.bool != null -> { cell.setBlank(); cell.setCellValue(v.bool) }
            else -> cell.setBlank()
        }
    }

    /** [formula] as Excel writes it after copying the cell [dr] rows down and [dc] columns on: A1 moves, ${'$'}A${'$'}1 doesn't. */
    fun moved(sheet: Sheet, formula: String, dr: Int, dc: Int): String {
        if (dr == 0 && dc == 0) return formula
        val wb = sheet.workbook
        val x = if (wb is XSSFWorkbook) XSSFEvaluationWorkbook.create(wb) else null
        val h = if (wb is HSSFWorkbook) HSSFEvaluationWorkbook.create(wb) else null
        val ptgs: Array<Ptg> = FormulaParser.parse(formula, x ?: h, FormulaType.CELL, wb.getSheetIndex(sheet))
        val version = wb.spreadsheetVersion
        for (p in ptgs) when (p) {
            is RefPtgBase -> {
                val r = if (p.isRowRelative) p.row + dr else p.row
                val c = if (p.isColRelative) p.column + dc else p.column
                if (r !in 0..version.lastRowIndex || c !in 0..version.lastColumnIndex) return "#REF!"
                p.row = r; p.column = c
            }
            is AreaPtgBase -> {
                // A whole column or row stays whole.
                val allRows = p.firstRow == 0 && p.lastRow == version.lastRowIndex
                val allCols = p.firstColumn == 0 && p.lastColumn == version.lastColumnIndex
                val r1 = if (p.isFirstRowRelative && !allRows) p.firstRow + dr else p.firstRow
                val r2 = if (p.isLastRowRelative && !allRows) p.lastRow + dr else p.lastRow
                val c1 = if (p.isFirstColRelative && !allCols) p.firstColumn + dc else p.firstColumn
                val c2 = if (p.isLastColRelative && !allCols) p.lastColumn + dc else p.lastColumn
                if (minOf(r1, r2) < 0 || maxOf(r1, r2) > version.lastRowIndex || minOf(c1, c2) < 0 || maxOf(c1, c2) > version.lastColumnIndex) return "#REF!"
                p.firstRow = minOf(r1, r2); p.lastRow = maxOf(r1, r2); p.firstColumn = minOf(c1, c2); p.lastColumn = maxOf(c1, c2)
            }
        }
        return FormulaRenderer.toFormulaString(x ?: h, ptgs)
    }

    // -------------------------------------------------------------------------------- copy and fill

    /** Copied cells; formulas know where they came from. */
    class Copied(val row: Int, val col: Int, val cells: List<List<Content>>)

    fun copy(sheet: Sheet, range: CellRange): Copied = Copied(range.row1, range.col1, range.rows.map { r ->
        range.cols.map { c ->
            val cell = sheet.getRow(r)?.getCell(c)
            content(cell).copy(look = cell?.let { look(sheet.workbook, it.cellStyle) })
        }
    })

    /** Puts copied cells at the top left of [at], again and again when [at] is a whole number of times as large. */
    fun paste(sheet: Sheet, at: CellRange, copied: Copied) {
        val h = copied.cells.size
        val w = copied.cells[0].size
        val rows = (at.row2 - at.row1 + 1).let { if (it % h == 0) it else h }
        val cols = (at.col2 - at.col1 + 1).let { if (it % w == 0) it else w }
        unmerge(sheet, CellRange(at.row1, at.col1, at.row1 + rows - 1, at.col1 + cols - 1))
        for (r in 0 until rows) for (c in 0 until cols) {
            val v = copied.cells[r % h][c % w]
            val tr = at.row1 + r
            val tc = at.col1 + c
            put(sheet, tr, tc, v, tr - (copied.row + r % h), tc - (copied.col + c % w))
            val look = v.look ?: CellLook()
            if (v.look != null || sheet.getRow(tr)?.getCell(tc) != null) format(sheet, CellRange(tr, tc)) { look }
        }
    }

    /** Puts text from another app in, as if it was typed. */
    fun pasteText(sheet: Sheet, at: CellRange, rows: List<List<String>>) {
        for ((r, row) in rows.withIndex()) for ((c, v) in row.withIndex()) {
            try {
                SheetIO.setCell(sheet.workbook, sheet, at.row1 + r, at.col1 + c, v)
            } catch (e: IllegalArgumentException) {
                // Not a formula Excel knows: keep it as text.
                sheet.getRow(at.row1 + r).getCell(at.col1 + c).setCellValue(v)
            }
        }
    }

    fun clear(sheet: Sheet, range: CellRange) {
        for (r in range.rows) for (c in range.cols) sheet.getRow(r)?.getCell(c)?.setBlank()
    }

    /**
     * Fills [range] from its first row ([down]) or first column. Two numbers at the start go on as a series
     * (1, 2, 3... or 10, 20, 30...); formulas move along.
     */
    fun fill(sheet: Sheet, range: CellRange, down: Boolean) {
        val lines = if (down) range.cols else range.rows
        val length = if (down) range.row2 - range.row1 else range.col2 - range.col1
        for (line in lines) {
            fun at(i: Int) = if (down) range.row1 + i to line else line to range.col1 + i
            fun cell(i: Int) = at(i).let { (r, c) -> sheet.getRow(r)?.getCell(c) }
            val first = content(cell(0))
            val second = content(cell(1).takeIf { length >= 1 })
            val series = length >= 2 && first.number != null && second.number != null
            val look = cell(0)?.let { look(sheet.workbook, it.cellStyle) } ?: CellLook()
            for (i in (if (series) 2 else 1)..length) {
                val (r, c) = at(i)
                val v = if (series) Content(number = first.number!! + (second.number!! - first.number) * i) else first
                put(sheet, r, c, v, if (down) i else 0, if (down) 0 else i)
                if (sheet.getRow(r)?.getCell(c) != null) format(sheet, CellRange(r, c)) { look }
            }
        }
    }

    // -------------------------------------------------------------------------------------- merging

    fun merged(sheet: Sheet): List<CellRange> = sheet.mergedRegions.map { CellRange(it.firstRow, it.firstColumn, it.lastRow, it.lastColumn) }

    /** Makes [range] one cell, which keeps the first cell's content only (as Excel does). */
    fun merge(sheet: Sheet, range: CellRange) {
        require(!range.single)
        unmerge(sheet, range)
        for (r in range.rows) for (c in range.cols) if (r != range.row1 || c != range.col1) sheet.getRow(r)?.getCell(c)?.setBlank()
        sheet.addMergedRegion(CellRangeAddress(range.row1, range.row2, range.col1, range.col2))
    }

    /** Splits every merged cell that [range] touches. Returns whether there were any. */
    fun unmerge(sheet: Sheet, range: CellRange): Boolean {
        val hit = merged(sheet).withIndex().filter { it.value.meets(range) }.map { it.index }
        if (hit.isNotEmpty()) sheet.removeMergedRegions(hit)
        return hit.isNotEmpty()
    }

    // -------------------------------------------------------------------------------- sort and filter

    /** True when the first row looks like names of columns: only texts, above something that isn't. */
    fun hasHeader(sheet: Sheet): Boolean {
        val top = sheet.getRow(sheet.firstRowNum) ?: return false
        val cells = top.filter { it.cellType != CellType.BLANK }
        if (cells.isEmpty() || cells.any { it.cellType != CellType.STRING }) return false
        val next = sheet.getRow(top.rowNum + 1) ?: return false
        return next.any { it.cellType == CellType.NUMERIC || it.cellType == CellType.FORMULA || it.cellType == CellType.BOOLEAN } ||
            cells.all { sheet.workbook.getFontAt(it.cellStyle.fontIndex).bold }
    }

    /**
     * Sorts the sheet's rows by column [col]: numbers and dates first, then texts, empty cells always last.
     * Whole rows move together, with their looks and formulas. Throws when merged cells are in the way.
     */
    fun sort(sheet: Sheet, col: Int, ascending: Boolean, header: Boolean) {
        val first = sheet.firstRowNum.coerceAtLeast(0) + if (header) 1 else 0
        val last = sheet.lastRowNum
        if (last <= first) return
        val cols = 0..SheetIO.lastColumn(sheet)
        if (merged(sheet).any { it.row2 >= first }) throw IllegalStateException("merged cells")
        SheetIO.recalc(sheet.workbook)
        data class Line(val row: Int, val kind: Int, val number: Double, val text: String)
        val lines = (first..last).map { r ->
            val cell = sheet.getRow(r)?.getCell(col)
            val type = cell?.cellType?.let { if (it == CellType.FORMULA) cell.cachedFormulaResultType else it }
            when (type) {
                CellType.NUMERIC -> Line(r, 0, cell.numericCellValue, "")
                CellType.STRING -> cell.stringCellValue.let { Line(r, if (it.isEmpty()) 9 else 1, 0.0, it) }
                CellType.BOOLEAN -> Line(r, 2, if (cell.booleanCellValue) 1.0 else 0.0, "")
                CellType.ERROR -> Line(r, 3, 0.0, "")
                else -> Line(r, 9, 0.0, "")
            }
        }
        val texts = java.text.Collator.getInstance()
        val order = Comparator<Line> { a, b ->
            if ((a.kind == 9) != (b.kind == 9)) return@Comparator a.kind - b.kind
            val d = compareValuesBy(a, b, { it.kind }, { it.number }).let { if (it != 0) it else texts.compare(a.text, b.text) }
            if (ascending) d else -d
        }
        val sorted = lines.sortedWith(order)
        if (sorted == lines) return
        class Moved(val content: Content, val style: CellStyle)
        val before = (first..last).associateWith { r -> cols.map { c -> sheet.getRow(r)?.getCell(c)?.let { Moved(content(it), it.cellStyle) } } }
        val hidden = hiddenRows(sheet)
        for ((i, line) in sorted.withIndex()) {
            val target = first + i
            if (line.row == target) continue
            // A row hidden by a filter stays hidden at its new place.
            if ((line.row in hidden) != (target in hidden)) (sheet.getRow(target) ?: sheet.createRow(target)).zeroHeight = line.row in hidden
            before.getValue(line.row).forEachIndexed { c, m ->
                if (m == null) { sheet.getRow(target)?.let { row -> row.getCell(c)?.let { row.removeCell(it) } }; return@forEachIndexed }
                val row = sheet.getRow(target) ?: sheet.createRow(target)
                (row.getCell(c) ?: row.createCell(c)).cellStyle = m.style
                put(sheet, target, c, m.content, target - line.row, 0)
            }
        }
    }

    fun hiddenRows(sheet: Sheet): Set<Int> = sheet.filter { it.zeroHeight }.map { it.rowNum }.toSet()

    /**
     * Shows only the rows whose cell in column [col] shows one of [allowed] (all rows when null). The first row is
     * the header and always stays. Replaces an earlier filter.
     */
    fun filter(sheet: Sheet, col: Int, allowed: Set<String>?) {
        for (row in sheet) if (row.zeroHeight) row.zeroHeight = false
        if (sheet is XSSFSheet && sheet.ctWorksheet.isSetAutoFilter) sheet.ctWorksheet.unsetAutoFilter()
        if (allowed == null) return
        SheetIO.recalc(sheet.workbook)
        val top = sheet.firstRowNum.coerceAtLeast(0)
        val last = sheet.lastRowNum
        for (r in top + 1..last) {
            if (SheetIO.display(sheet.getRow(r)?.getCell(col)) !in allowed) (sheet.getRow(r) ?: sheet.createRow(r)).zeroHeight = true
        }
        if (sheet is XSSFSheet && last > top) {
            // So Excel shows its filter arrows, with this choice in them.
            sheet.setAutoFilter(CellRangeAddress(top, last, 0, SheetIO.lastColumn(sheet).coerceAtLeast(col)))
            // Written as XML: the POI library in the app has no classes for these.
            val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
            val x = sheet.ctWorksheet.autoFilter.newCursor()
            try {
                x.toEndToken()
                x.beginElement("filterColumn", ns)
                x.insertAttributeWithValue("colId", col.toString())
                x.beginElement("filters", ns)
                if ("" in allowed) x.insertAttributeWithValue("blank", "1")
                for (v in allowed) if (v.isNotEmpty()) {
                    x.beginElement("filter", ns)
                    x.insertAttributeWithValue("val", v)
                    x.toNextToken()
                }
            } finally {
                x.dispose()
            }
        }
    }

    // ------------------------------------------------------------------------------- find and replace

    /** The cells that show or contain [find], row by row. */
    fun find(rows: List<List<String>>, find: String, matchCase: Boolean): List<Pair<Int, Int>> =
        if (find.isEmpty()) emptyList()
        else rows.flatMapIndexed { r, row -> row.mapIndexedNotNull { c, v -> if (v.contains(find, !matchCase)) r to c else null } }

    /** Replaces text in every cell that isn't a formula. Returns how many cells changed. */
    fun replace(sheet: Sheet, find: String, replacement: String, matchCase: Boolean): Int {
        if (find.isEmpty()) return 0
        var n = 0
        for (row in sheet) for (cell in row) {
            if (cell.cellType != CellType.STRING && cell.cellType != CellType.NUMERIC) continue
            val old = if (cell.cellType == CellType.STRING) cell.stringCellValue else SheetIO.editText(cell)
            val new = old.replace(find, replacement, !matchCase)
            if (new == old) continue
            // A text stays a text ("007"), a number becomes one again when it still is.
            if (cell.cellType == CellType.STRING) cell.setCellValue(new) else SheetIO.setCell(sheet.workbook, sheet, row.rowNum, cell.columnIndex, new)
            n++
        }
        return n
    }
}
