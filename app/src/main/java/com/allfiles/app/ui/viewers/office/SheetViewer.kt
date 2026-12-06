package com.allfiles.app.ui.viewers.office

import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.Kind
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.OfficeHtml
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SheetModel
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.poi.ss.usermodel.Workbook

/** Excel (.xlsx / .xls: view + edit) and OpenDocument (.ods: view) spreadsheets. */
class SheetDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess
    private val editable = file.type.kind == Kind.XLSX || file.type.kind == Kind.XLS

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var sheets by mutableStateOf<List<SheetModel>>(emptyList())
        private set
    var selected by mutableIntStateOf(0)

    private var workbook: Workbook? = null
    private var savedBytes: ByteArray? = null
    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                load(bytes)
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
            }
        }
    }

    private suspend fun load(bytes: ByteArray) {
        if (file.type.kind == Kind.ODS) {
            sheets = withContext(Dispatchers.Default) { OdfReader.readSheets(bytes) }
            return
        }
        val (wb, list) = withContext(Dispatchers.Default) {
            val wb = SheetIO.open(bytes)
            wb to (0 until wb.numberOfSheets).map { SheetIO.snapshot(wb.getSheetAt(it)) }
        }
        runCatching { workbook?.close() }
        workbook = wb
        sheets = list
        selected = selected.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    }

    private fun refresh(sheetIndex: Int) {
        val wb = workbook ?: return
        sheets = sheets.toMutableList().also { it[sheetIndex] = SheetIO.snapshot(wb.getSheetAt(sheetIndex)) }
        dirtyState = true
    }

    fun editText(row: Int, col: Int): String {
        val sheet = workbook?.getSheetAt(selected) ?: return ""
        return SheetIO.editText(sheet.getRow(row)?.getCell(col))
    }

    /** Returns false when a formula can't be understood. */
    fun setCell(row: Int, col: Int, text: String): Boolean {
        val wb = workbook ?: return false
        return try {
            SheetIO.setCell(wb, wb.getSheetAt(selected), row, col, text)
            refresh(selected)
            true
        } catch (e: IllegalArgumentException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    fun insertRow(at: Int) = mutate { SheetIO.insertRow(it, at) }
    fun deleteRow(at: Int) = mutate { SheetIO.deleteRow(it, at) }

    private fun mutate(block: (org.apache.poi.ss.usermodel.Sheet) -> Unit): Boolean {
        val wb = workbook ?: return false
        return try {
            block(wb.getSheetAt(selected))
            refresh(selected)
            true
        } catch (e: Exception) {
            false
        }
    }

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.sheets(file.facts.name, sheets) else null

    override val canEdit: Boolean get() = editable && !loading && errorRes == null && workbook != null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        editingState = false
        if (!dirtyState) return
        dirtyState = false
        val bytes = savedBytes ?: return
        viewModelScope.launch {
            try { load(bytes) } catch (e: Throwable) { errorRes = officeErrorRes(e) }
        }
    }

    override suspend fun serialize(): ByteArray {
        val wb = workbook ?: throw IllegalStateException()
        return withContext(Dispatchers.Default) { SheetIO.write(wb) }.also { savedBytesCandidate = it }
    }

    private var savedBytesCandidate: ByteArray? = null

    override fun markSaved() {
        savedBytesCandidate?.let { savedBytes = it }
        savedBytesCandidate = null
        dirtyState = false
    }

    private var beforeAi: Pair<ByteArray, Boolean>? = null

    override val supportsAi: Boolean get() = canEdit
    override fun aiPayload(): com.allfiles.app.ai.AiPayload? {
        val sheet = sheets.getOrNull(selected) ?: return null
        if (sheet.truncated) return null
        return com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TABLE, table = sheet.rows)
    }

    /** Changes only the cells whose shown value changed, so untouched formulas stay formulas. */
    override fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val table = result.table ?: return false
        val wb = workbook ?: return false
        val old = sheets.getOrNull(selected) ?: return false
        return try {
            if (!editingState) startEditing()
            beforeAi = SheetIO.write(wb) to dirtyState
            val sheet = wb.getSheetAt(selected)
            val rows = maxOf(table.size, old.rows.size)
            for (r in 0 until rows) {
                val newRow = table.getOrNull(r) ?: emptyList()
                val oldRow = old.rows.getOrNull(r) ?: emptyList()
                for (c in 0 until maxOf(newRow.size, oldRow.size)) {
                    val nv = newRow.getOrNull(c) ?: ""
                    if (nv != (oldRow.getOrNull(c) ?: "")) runCatching { SheetIO.setCell(wb, sheet, r, c, nv) }
                }
            }
            refresh(selected)
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun undoAi() {
        val (bytes, dirty) = beforeAi ?: return
        beforeAi = null
        viewModelScope.launch {
            try { load(bytes) } catch (e: Throwable) { errorRes = officeErrorRes(e) }
            dirtyState = dirty
        }
    }

    override fun onCleared() {
        runCatching { workbook?.close() }
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { SheetDocViewModel(app, file) } }
    }
}

private val COL_W = 120.dp
private val NUM_W = 48.dp

private sealed interface SheetAction {
    data class Cell(val row: Int, val col: Int) : SheetAction
    data class RowMenu(val row: Int) : SheetAction
}

@Composable
fun SheetViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: SheetDocViewModel = viewModel(key = "sheet-${file.recent.id}", factory = SheetDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.sheets.isEmpty() -> CenteredMessage(R.string.office_empty)
        else -> SheetScreen(vm, file, onMessage)
    }
}

@Composable
private fun SheetScreen(vm: SheetDocViewModel, file: OpenedFile, onMessage: (Int) -> Unit) {
    var action by remember { mutableStateOf<SheetAction?>(null) }
    val sheet = vm.sheets.getOrNull(vm.selected) ?: return
    Column(Modifier.fillMaxSize()) {
        if (vm.sheets.size > 1) {
            PrimaryScrollableTabRow(selectedTabIndex = vm.selected, edgePadding = 8.dp) {
                vm.sheets.forEachIndexed { i, s ->
                    Tab(selected = i == vm.selected, onClick = { vm.selected = i }, text = { Text(s.name, maxLines = 1) })
                }
            }
        }
        if (file.type.kind == Kind.ODS) Column(Modifier.padding(8.dp)) { ViewOnlyNote(R.string.office_view_only_sheet) }
        if (sheet.truncated) Column(Modifier.padding(8.dp)) { ViewOnlyNote(R.string.sheet_truncated) }
        if (vm.isEditing) {
            Text(
                stringResource(R.string.sheet_edit_hint),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Grid(sheet, vm.isEditing, onCell = { r, c -> action = SheetAction.Cell(r, c) }, onRow = { action = SheetAction.RowMenu(it) })
    }

    when (val a = action) {
        is SheetAction.Cell -> {
            var text by remember(a) { mutableStateOf(vm.editText(a.row, a.col)) }
            AlertDialog(
                onDismissRequest = { action = null },
                title = { Text(SheetIO.columnName(a.col) + (a.row + 1)) },
                text = {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        supportingText = { Text(stringResource(R.string.sheet_formula_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (vm.setCell(a.row, a.col, text)) action = null else onMessage(R.string.sheet_bad_formula)
                    }) { Text(stringResource(R.string.action_ok)) }
                },
                dismissButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
        is SheetAction.RowMenu -> AlertDialog(
            onDismissRequest = { action = null },
            title = { Text(stringResource(R.string.sheet_row_n, a.row + 1)) },
            text = {
                Column {
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_insert_row_above)) }, onClick = {
                        if (!vm.insertRow(a.row)) onMessage(R.string.error_generic); action = null
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_insert_row_below)) }, onClick = {
                        if (!vm.insertRow(a.row + 1)) onMessage(R.string.error_generic); action = null
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_delete_row)) }, onClick = {
                        if (!vm.deleteRow(a.row)) onMessage(R.string.error_generic); action = null
                    })
                }
            },
            confirmButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
        null -> {}
    }
}

@Composable
private fun Grid(sheet: SheetModel, editing: Boolean, onCell: (Int, Int) -> Unit, onRow: (Int) -> Unit) {
    val h = rememberScrollState()
    // While editing, show one spare row and column so new data can be typed past the end.
    val cols = (sheet.columnCount + if (editing) 1 else 0).coerceAtLeast(1)
    val rowCount = sheet.rows.size + if (editing) 1 else 0
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.background(MaterialTheme.colorScheme.secondaryContainer)) {
            Box(Modifier.width(NUM_W).height(32.dp))
            Row(Modifier.horizontalScroll(h)) {
                for (c in 0 until cols) {
                    Box(Modifier.width(COL_W).height(32.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant), contentAlignment = Alignment.Center) {
                        Text(SheetIO.columnName(c), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f)) {
            items((0 until rowCount).toList()) { r ->
                SheetRow(r, sheet.rows.getOrNull(r) ?: emptyList(), cols, h, editing, onCell, onRow)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetRow(r: Int, row: List<String>, cols: Int, h: ScrollState, editing: Boolean, onCell: (Int, Int) -> Unit, onRow: (Int) -> Unit) {
    Row {
        Box(
            Modifier.width(NUM_W).heightIn(min = 36.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .combinedClickable(onClick = { if (editing) onRow(r) }),
            contentAlignment = Alignment.Center,
        ) { Text((r + 1).toString(), style = MaterialTheme.typography.labelSmall) }
        Row(Modifier.horizontalScroll(h)) {
            for (c in 0 until cols) {
                val v = row.getOrNull(c) ?: ""
                Box(
                    Modifier.width(COL_W).heightIn(min = 36.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                        .combinedClickable(onClick = { if (editing) onCell(r, c) }, onLongClick = { if (editing) onRow(r) })
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    val numeric = v.isNotEmpty() && v.replace(",", "").replace("%", "").toDoubleOrNull() != null
                    Text(
                        v, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontFamily = if (numeric) FontFamily.Monospace else null,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                        modifier = if (numeric) Modifier.fillMaxWidth() else Modifier,
                        textAlign = if (numeric) androidx.compose.ui.text.style.TextAlign.End else null,
                    )
                }
            }
        }
    }
}
