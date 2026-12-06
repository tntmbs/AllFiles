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
    }

    private fun changed() {
        dirtyState = true
        columnCount = rows.maxOfOrNull { it.size } ?: 0
    }

    // ------------------------------------------------------------- editing operations

    fun setCell(row: Int, col: Int, value: String) {
        if (row !in rows.indices) return
        val r = rows[row].toMutableList()
        while (r.size <= col) r.add("")
        if (r[col] == value) return
        r[col] = value
        rows[row] = r
        changed()
    }

    fun insertRow(at: Int) {
        rows.add(at.coerceIn(0, rows.size), List(columnCount.coerceAtLeast(1)) { "" })
        changed()
    }

    fun deleteRow(at: Int) {
        if (at !in rows.indices) return
        rows.removeAt(at)
        changed()
    }

    fun insertColumn(at: Int) {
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
        for (i in rows.indices) {
            val r = rows[i]
            if (at < r.size) rows[i] = r.toMutableList().also { it.removeAt(at) }
        }
        changed()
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

    override fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val table = result.table ?: return false
        if (!editingState) startEditing()
        beforeAi = rows.toList() to dirtyState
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
        dirtyState = false
    }

    companion object {
        const val MAX_BYTES = 30L * 1024 * 1024
        const val MAX_PRINT_ROWS = 5000

        fun factory(app: Application, file: OpenedFile) = viewModelFactory {
            initializer { CsvDocViewModel(app, file) }
        }
    }
}
