package com.allfiles.app.ui.viewers.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.allfiles.app.files.office.DocxIO

/** One Word table in the editor: cell texts the user can change, plus adding rows at the end and deleting rows. */
class TableEdit(val origIndex: Int, rows: List<List<String>>) {
    class Row(val origRow: Int?, cells: List<String>) {
        private val original = cells.toList()
        val cells = mutableStateListOf<String>().apply { addAll(cells) }
        val changed: Boolean get() = origRow == null || cells.toList() != original
    }

    val columns = rows.maxOfOrNull { it.size } ?: 1
    val rows = mutableStateListOf<Row>().apply { rows.forEachIndexed { i, r -> add(Row(i, r)) } }
    private var structureChanged by mutableStateOf(false)

    val changed: Boolean get() = structureChanged || rows.any { it.changed }

    fun addRow() {
        // New rows copy the look of the last original row, so they get as many cells as it has.
        val cells = rows.firstOrNull { it.origRow != null }?.let { rows.last { r -> r.origRow != null }.cells.size } ?: columns
        rows.add(Row(null, List(cells) { "" }))
        structureChanged = true
    }

    /** A table keeps at least one row. */
    fun deleteRow(row: Row) {
        if (rows.size <= 1) return
        rows.remove(row)
        structureChanged = true
    }

    fun replaceAll(find: String, replacement: String, ignoreCase: Boolean): Int {
        if (find.isEmpty()) return 0
        var count = 0
        for (r in rows) for (i in r.cells.indices) {
            val t = r.cells[i]
            var at = t.indexOf(find, 0, ignoreCase)
            if (at < 0) continue
            val sb = StringBuilder()
            var from = 0
            while (at >= 0) {
                sb.append(t, from, at).append(replacement)
                count++
                from = at + find.length
                at = t.indexOf(find, from, ignoreCase)
            }
            sb.append(t, from, t.length)
            r.cells[i] = sb.toString()
        }
        return count
    }

    class State(val rows: List<Pair<Row, List<String>>>, val structureChanged: Boolean)

    fun snapshot() = State(rows.map { it to it.cells.toList() }, structureChanged)

    fun restore(s: State) {
        for ((row, cells) in s.rows) for (i in cells.indices) if (row.cells[i] != cells[i]) row.cells[i] = cells[i]
        if (rows.toList() != s.rows.map { it.first }) { rows.clear(); rows.addAll(s.rows.map { it.first }) }
        structureChanged = s.structureChanged
    }

    fun texts(): List<List<String>> = rows.map { it.cells.toList() }

    fun toEdit() = DocxIO.EditTable(origIndex, rows.map { DocxIO.EditRow(it.origRow, it.cells.toList(), it.changed) })
}
