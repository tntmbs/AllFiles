package com.allfiles.app.ui.viewers.csv

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.DecodedText
import com.allfiles.app.files.FileTooLargeException
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.csv.CsvCodec
import com.allfiles.app.files.csv.CsvOps
import com.allfiles.app.files.csv.CsvTable
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CsvDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set

    /** Rows of the table; row 0 is shown as the (sticky) header. */
    val rows = mutableStateListOf<List<String>>()
    var columnCount by mutableIntStateOf(0)
        private set

    private var format: DecodedText? = null
    private var delimiter = ','
    private var savedDelimiter = ','
    private var trailingNewline = true
    private var savedRows: List<List<String>> = emptyList()

    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)

    init {
        viewModelScope.launch {
            try {
                val (table, fmt) = withContext(Dispatchers.IO) {
                    CsvCodec.read(access.readAll(file.readUri, MAX_BYTES), file.type.extension)
                }
                format = fmt
                delimiter = table.delimiter
                savedDelimiter = table.delimiter
                separator = table.delimiter
                trailingNewline = table.trailingNewline
                savedRows = table.rows
                setRows(table.rows)
            } catch (e: FileTooLargeException) {
                errorRes = R.string.error_table_too_large
            } catch (e: OutOfMemoryError) {
                errorRes = R.string.error_table_too_large
            } catch (e: Exception) {
                errorRes = R.string.error_open_failed
            } finally {
                loading = false
            }
        }
    }

    private fun setRows(list: List<List<String>>) {
        rows.clear()
        rows.addAll(list)
        columnCount = list.maxOfOrNull { it.size } ?: 0
        refreshFilter()
    }

    private fun changed() {
        columnCount = rows.maxOfOrNull { it.size } ?: 0
        updateDirty()
        refreshFilter()
    }

    private fun updateDirty() {
        // Rows are immutable lists that are replaced when edited, so comparing references is enough (and fast).
        dirtyState = delimiter != savedDelimiter || rows.size != savedRows.size || rows.indices.any { rows[it] !== savedRows[it] }
    }

    // ------------------------------------------------------------- undo / redo

    private val undoStack = ArrayDeque<List<List<String>>>()
    private val redoStack = ArrayDeque<List<List<String>>>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** Remembers the table before a change (rows are immutable lists, so this copies only the outer list). */
    private fun snapshot() {
        undoStack.addLast(rows.toList())
        while (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        redoStack.clear()
        updateUndo()
    }

    private fun updateUndo() {
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(rows.toList())
        setRows(prev)
        updateDirty()
        updateUndo()
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(rows.toList())
        setRows(next)
        updateDirty()
        updateUndo()
    }

    private fun replaceAllRows(list: List<List<String>>) {
        snapshot()
        setRows(list)
        changed()
    }

    // ------------------------------------------------------------- view options

    /** Whether row 0 is a header row (kept on top when sorting, shown in bold). */
    var headerRow by mutableStateOf(true)

    /** Text typed in the filter box; [visibleRows] are the row indexes that match it. */
    var filter by mutableStateOf("")
        private set
    var visibleRows by mutableStateOf<List<Int>>(emptyList())
        private set

    fun updateFilter(q: String) {
        filter = q
        refreshFilter()
    }

    private fun refreshFilter() {
        visibleRows = CsvOps.filter(rows, filter, skipHeader = headerRow && rows.isNotEmpty())
    }

    fun toggleHeader() {
        headerRow = !headerRow
        refreshFilter()
    }

    /** The separator written when saving: ',', ';', '\t' or '|'. */
    var separator by mutableStateOf(',')
        private set

    fun changeSeparator(c: Char) {
        delimiter = c
        separator = c
        updateDirty()
    }

    // ------------------------------------------------------------- editing operations

    fun setCell(row: Int, col: Int, value: String) {
        if (row !in rows.indices) return
        if ((rows[row].getOrNull(col) ?: "") == value) return
        snapshot()
        val r = rows[row].toMutableList()
        while (r.size <= col) r.add("")
        r[col] = value
        rows[row] = r
        changed()
    }

    fun insertRow(at: Int) {
        snapshot()
        rows.add(at.coerceIn(0, rows.size), List(columnCount.coerceAtLeast(1)) { "" })
        changed()
    }

    fun deleteRow(at: Int) {
        if (at !in rows.indices) return
        snapshot()
        rows.removeAt(at)
        changed()
    }

    fun moveRow(from: Int, to: Int) {
        if (from !in rows.indices || to !in rows.indices) return
        replaceAllRows(CsvOps.moveRow(rows.toList(), from, to))
    }

    fun insertColumn(at: Int) {
        snapshot()
        for (i in rows.indices) {
            val r = rows[i].toMutableList()
            while (r.size < at) r.add("")
            r.add(at.coerceAtMost(r.size), "")
            rows[i] = r
        }
        if (rows.isEmpty()) rows.add(listOf(""))
        changed()
    }

    fun deleteColumn(at: Int) {
        snapshot()
        for (i in rows.indices) {
            val r = rows[i]
            if (at < r.size) rows[i] = r.toMutableList().also { it.removeAt(at) }
        }
        changed()
    }

    fun moveColumn(from: Int, to: Int) {
        if (to !in 0 until columnCount) return
        replaceAllRows(CsvOps.moveColumn(rows.toList(), from, to, columnCount))
    }

    fun sort(col: Int, ascending: Boolean) {
        replaceAllRows(CsvOps.sort(rows.toList(), col, ascending, keepHeader = headerRow))
    }

    /** Replaces text in every cell; returns how many replacements were made. */
    fun replaceAll(find: String, replacement: String, matchCase: Boolean): Int {
        val (out, n) = CsvOps.replaceAll(rows.toList(), find, replacement, matchCase)
        if (n > 0) replaceAllRows(out)
        return n
    }

    // ------------------------------------------------------------- DocumentHost

    override val canPrintHtml: Boolean get() = !loading && errorRes == null && rows.size <= MAX_PRINT_ROWS
    override fun printHtml(): String? = if (canPrintHtml) HtmlExport.fromTable(file.facts.name, rows.toList()) else null

    override val canEdit: Boolean get() = !loading && errorRes == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        if (dirtyState) setRows(savedRows)
        delimiter = savedDelimiter
        separator = savedDelimiter
        undoStack.clear(); redoStack.clear(); updateUndo()
        dirtyState = false
        editingState = false
    }

    override suspend fun serialize(): ByteArray {
        val fmt = format ?: throw IllegalStateException("not loaded")
        val table = CsvTable(rows.toList(), delimiter, trailingNewline)
        return withContext(Dispatchers.Default) { CsvCodec.toBytes(table, fmt) }
    }

    private var beforeAi: Pair<List<List<String>>, Boolean>? = null

    override val supportsAi: Boolean get() = canEdit
    override fun aiPayload() = com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TABLE, table = rows.toList())

    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val table = result.table ?: return false
        if (!editingState) startEditing()
        beforeAi = rows.toList() to dirtyState
        snapshot()
        setRows(table)
        dirtyState = true
        return true
    }

    override fun undoAi() {
        val (old, dirty) = beforeAi ?: return
        beforeAi = null
        setRows(old)
        dirtyState = dirty
    }

    override fun markSaved() {
        savedRows = rows.toList()
        savedDelimiter = delimiter
        dirtyState = false
    }

    companion object {
        const val MAX_BYTES = 30L * 1024 * 1024
        const val MAX_PRINT_ROWS = 5000
        const val MAX_UNDO = 100

        fun factory(app: Application, file: OpenedFile) = viewModelFactory {
            initializer { CsvDocViewModel(app, file) }
        }
    }
}
