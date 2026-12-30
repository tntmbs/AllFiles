package com.allfiles.app.ui.viewers.office

import com.allfiles.app.files.office.SheetTools
import com.allfiles.app.files.office.CellRange
import com.allfiles.app.files.office.CellLook
import com.allfiles.app.files.office.CellAlign
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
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

private const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

/**
 * Excel (.xlsx / .xls) spreadsheets, edited in place, and OpenDocument (.ods) spreadsheets, edited as an
 * Excel copy (saved with "Save as copy" as a new .xlsx; the original is never written).
 */
class SheetDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess
    /** Edited as a new Excel copy. */
    val editsCopy = file.type.kind == Kind.ODS
    /** True once the workbook being edited is the Excel copy (not the .ods file). */
    private var baseIsCopy = false
    /** The Excel copy couldn't be made: the file can only be viewed. */
    var copyFailed by mutableStateOf(false)
        private set

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var sheets by mutableStateOf<List<SheetModel>>(emptyList())
        private set
    var selected by mutableIntStateOf(0)

    // State, so the Edit button appears when an .ods file's Excel copy is ready.
    private var workbook by mutableStateOf<Workbook?>(null)
    private var savedBytes: ByteArray? = null
    private var editingState by mutableStateOf(false)

    /** One change to the workbook. Undo opens [base] again and repeats the changes before it, so an op must always do the same. */
    private class Op(val sheet: Int, val run: (Workbook) -> Unit)
    private var base: ByteArray? = null
    private var done by mutableStateOf<List<Op>>(emptyList())
    private var undone by mutableStateOf<List<Op>>(emptyList())
    /** What was [done] when the file was saved. */
    private var savedOps by mutableStateOf<List<Op>>(emptyList())
    /** Undo or redo is running. */
    var busy by mutableStateOf(false)
        private set
    val canUndo: Boolean get() = done.isNotEmpty() && !busy
    val canRedo: Boolean get() = undone.isNotEmpty() && !busy

    var selection by mutableStateOf<CellRange?>(null)
        private set
    private var anchor = 0 to 0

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
            if (editsCopy && errorRes == null && sheets.isNotEmpty()) {
                // Make the Excel copy in the background; the Edit button shows up when it's ready.
                val shown = sheets
                runCatching { withContext(Dispatchers.Default) { SheetIO.fromModel(shown) } }
                    .onSuccess { copy ->
                        baseIsCopy = true
                        savedBytes = copy
                        runCatching { load(copy) }.onFailure { copyFailed = true; workbook = null }
                    }
                    .onFailure {
                        android.util.Log.w("AllFiles", "Couldn't make an Excel copy", it)
                        copyFailed = true
                    }
            }
        }
    }

    private suspend fun load(bytes: ByteArray) {
        if (file.type.kind == Kind.ODS && !baseIsCopy) {
            sheets = withContext(Dispatchers.Default) { OdfReader.readSheets(bytes) }
            return
        }
        val (wb, list) = withContext(Dispatchers.Default) {
            val wb = SheetIO.open(bytes)
            wb to (0 until wb.numberOfSheets).map { SheetIO.snapshot(wb.getSheetAt(it)) }
        }
        runCatching { workbook?.close() }
        workbook = wb
        base = bytes
        done = emptyList()
        undone = emptyList()
        savedOps = emptyList()
        sheets = list
        selected = selected.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    }

    /** Recalculates the formulas and shows every sheet again (a change can affect formulas on other sheets). */
    private fun refresh() {
        val wb = workbook ?: return
        SheetIO.recalc(wb)
        sheets = (0 until wb.numberOfSheets).map { SheetIO.snapshot(wb.getSheetAt(it)) }
        selected = selected.coerceIn(0, (sheets.size - 1).coerceAtLeast(0))
    }

    /** Does and remembers a change to the open sheet. Returns false, with nothing changed, when it can't be done. */
    private fun change(run: (Workbook) -> Unit): Boolean {
        val wb = workbook ?: return false
        if (busy) return false
        return try {
            run(wb)
            done = done + Op(selected, run)
            undone = emptyList()
            refresh()
            true
        } catch (e: Exception) {
            // Half of it may be in the workbook already.
            replay(done, undone, selected)
            false
        }
    }

    private fun changeSheet(run: (org.apache.poi.ss.usermodel.Sheet) -> Unit): Boolean {
        val i = selected
        return change { run(it.getSheetAt(i)) }
    }

    fun undo() { if (canUndo) replay(done.dropLast(1), undone + done.last(), done.last().sheet) }
    fun redo() { if (canRedo) replay(done + undone.last(), undone.dropLast(1), undone.last().sheet) }

    private fun replay(ops: List<Op>, after: List<Op>, show: Int) {
        val from = base ?: return
        busy = true
        viewModelScope.launch {
            try {
                val (wb, list) = withContext(Dispatchers.Default) {
                    val wb = SheetIO.open(from)
                    ops.forEach { it.run(wb) }
                    if (ops.isNotEmpty()) SheetIO.recalc(wb)
                    wb to (0 until wb.numberOfSheets).map { SheetIO.snapshot(wb.getSheetAt(it)) }
                }
                runCatching { workbook?.close() }
                workbook = wb
                sheets = list
                selected = show.coerceIn(0, (list.size - 1).coerceAtLeast(0))
                done = ops
                undone = after
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                busy = false
            }
        }
    }

    // ------------------------------------------------------------------- selection and cell tools

    fun select(row: Int, col: Int) {
        anchor = row to col
        selection = whole(CellRange(row, col))
    }

    fun extendTo(row: Int, col: Int) { selection = whole(CellRange.of(anchor.first, anchor.second, row, col)) }

    fun selectColumn(col: Int) = selectLines(CellRange(0, col, lastRow, col))
    fun selectRow(row: Int) = selectLines(CellRange(row, 0, row, lastColumn))
    fun selectAll() = selectLines(CellRange(0, 0, lastRow, lastColumn))
    private fun selectLines(r: CellRange) { anchor = r.row1 to r.col1; selection = r }
    fun deselect() { selection = null }
    private val lastRow: Int get() = ((sheets.getOrNull(selected)?.rows?.size ?: 1) - 1).coerceAtLeast(0)
    private val lastColumn: Int get() = ((sheets.getOrNull(selected)?.columnCount ?: 1) - 1).coerceAtLeast(0)

    /** [r] made larger until it has every merged cell it touches as a whole. */
    private fun whole(r: CellRange): CellRange {
        var out = r
        val merged = sheets.getOrNull(selected)?.merged.orEmpty()
        while (true) {
            val next = merged.filter { it.meets(out) }.fold(out) { a, m -> CellRange(minOf(a.row1, m.row1), minOf(a.col1, m.col1), maxOf(a.row2, m.row2), maxOf(a.col2, m.col2)) }
            if (next == out) return out
            out = next
        }
    }

    /** The look of the first selected cell; the toolbar shows it. */
    val look: CellLook get() = selection?.let { sel ->
        workbook?.takeIf { !busy }?.let { wb -> sheets.getOrNull(selected) ?: return@let null; runCatching { wb.getSheetAt(selected).getRow(sel.row1)?.getCell(sel.col1)?.let { SheetTools.look(wb, it.cellStyle) } }.getOrNull() }
    } ?: CellLook()

    private fun onSelection(run: (org.apache.poi.ss.usermodel.Sheet, CellRange) -> Unit): Boolean {
        val r = selection ?: return false
        return changeSheet { run(it, r) }
    }

    fun format(change: (CellLook) -> CellLook) = onSelection { s, r -> SheetTools.format(s, r, change) }
    fun fill(down: Boolean) = onSelection { s, r -> SheetTools.fill(s, r, down) }
    fun clearCells() = onSelection { s, r -> SheetTools.clear(s, r) }
    fun merge() = onSelection { s, r -> SheetTools.merge(s, r) }
    fun unmerge() = onSelection { s, r -> SheetTools.unmerge(s, r) }
    val selectionMerged: Boolean get() = selection?.let { r -> sheets.getOrNull(selected)?.merged?.any { it.meets(r) } } == true

    private var copied: Pair<SheetTools.Copied, String>? = null

    /** Copies the selected cells. Returns them as text for the device's clipboard. */
    fun copy(): String? {
        val r = selection ?: return null
        val wb = workbook ?: return null
        val sheet = sheets.getOrNull(selected) ?: return null
        val text = r.rows.joinToString("\n") { row -> r.cols.joinToString("\t") { c -> sheet.rows.getOrNull(row)?.getOrNull(c)?.replace(Regex("[\t\n]"), " ").orEmpty() } }
        copied = SheetTools.copy(wb.getSheetAt(selected), r) to text
        return text
    }

    /** Pastes [clipboard]: with formulas and looks when it was copied here, as typed text otherwise. */
    fun paste(clipboard: String): Boolean {
        val own = copied?.takeIf { it.second == clipboard }?.first
        if (own != null) return onSelection { s, r -> SheetTools.paste(s, r, own) }
        val rows = clipboard.trimEnd('\n', '\r').split(Regex("\r?\n")).map { it.split('\t') }
        return onSelection { s, r -> SheetTools.pasteText(s, r, rows) }
    }

    fun looksLikeHeader(): Boolean = workbook?.let { runCatching { SheetTools.hasHeader(it.getSheetAt(selected)) }.getOrNull() } == true
    fun sort(col: Int, ascending: Boolean, header: Boolean) = changeSheet { SheetTools.sort(it, col, ascending, header) }
    fun filter(col: Int, allowed: Set<String>?) = changeSheet { SheetTools.filter(it, col, allowed) }

    /** The different values shown in a column under its first row. */
    fun valuesOf(col: Int): List<String> = sheets.getOrNull(selected)?.let { s ->
        val top = s.rows.indexOfFirst { row -> row.any { it.isNotEmpty() } }.coerceAtLeast(0)
        s.rows.drop(top + 1).map { it.getOrElse(col) { "" } }.distinct().sorted()
    }.orEmpty()

    fun shownValuesOf(col: Int): Set<String> = sheets.getOrNull(selected)?.let { s ->
        s.rows.filterIndexed { r, _ -> r > 0 && r !in s.hidden }.map { it.getOrElse(col) { "" } }.toSet()
    }.orEmpty()

    fun find(text: String, matchCase: Boolean): List<Pair<Int, Int>> = SheetTools.find(sheets.getOrNull(selected)?.rows.orEmpty(), text, matchCase)

    fun replaceAll(find: String, replacement: String, matchCase: Boolean): Int {
        var n = 0
        val ok = changeSheet { n = SheetTools.replace(it, find, replacement, matchCase) }
        if (n == 0 && ok) done = done.dropLast(1) // nothing changed: nothing to undo
        return if (ok) n else 0
    }

    fun editText(row: Int, col: Int): String {
        val sheet = workbook?.getSheetAt(selected) ?: return ""
        return SheetIO.editText(sheet.getRow(row)?.getCell(col))
    }

    /** Returns false when a formula can't be understood. */
    fun setCell(row: Int, col: Int, text: String): Boolean {
        if (text == editText(row, col)) return true
        return changeSheet { SheetIO.setCell(it.workbook, it, row, col, text) }
    }

    fun insertRow(at: Int) = changeSheet { SheetIO.insertRow(it, at) }
    fun deleteRow(at: Int) = changeSheet { SheetIO.deleteRow(it, at) }
    fun insertColumn(at: Int) = changeSheet { SheetIO.insertColumn(it, at) }
    fun deleteColumn(at: Int) = changeSheet { SheetIO.deleteColumn(it, at) }

    fun addSheet(baseName: String): Boolean = change { SheetIO.addSheet(it, baseName) }.also { if (it) selected = sheets.size - 1 }

    /** False when Excel doesn't allow the name (or another sheet has it). */
    fun renameSheet(name: String): Boolean {
        val i = selected
        return change { SheetIO.renameSheet(it, i, name) }
    }

    fun deleteSheet(): Boolean {
        val i = selected
        return change { if (!SheetIO.deleteSheet(it, i)) throw IllegalStateException() }.also { if (it) selection = null }
    }

    val canDeleteSheet: Boolean get() = sheets.size > 1

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.sheets(file.facts.name, sheets) else null

    override val canEdit: Boolean get() = !loading && errorRes == null && workbook != null

    override val canOverwrite: Boolean get() = !editsCopy

    override fun copyTarget(name: String, mime: String?): Pair<String, String> =
        if (editsCopy) (name.substringBeforeLast('.', name) + ".xlsx") to XLSX_MIME else name to (mime ?: XLSX_MIME)

    /** Reads the new file back and checks every sheet shows what the editor showed. */
    override suspend fun verify(bytes: ByteArray): Int? {
        val want = sheets
        return withContext(Dispatchers.Default) {
            val back = runCatching {
                SheetIO.open(bytes).use { wb -> (0 until wb.numberOfSheets).map { SheetIO.snapshot(wb.getSheetAt(it)) } }
            }.getOrNull() ?: return@withContext R.string.error_save_check_format
            val same = back.size == want.size && back.zip(want).all { (a, b) -> a.name == b.name && trim(a.rows) == trim(b.rows) }
            if (same) null else R.string.error_save_check_format
        }
    }

    /** Empty cells at the end of rows and empty rows at the end don't count. */
    private fun trim(rows: List<List<String>>): List<List<String>> =
        rows.map { r -> r.dropLastWhile { it.isEmpty() } }.dropLastWhile { it.isEmpty() }
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = done != savedOps

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        editingState = false
        selection = null
        if (done.isEmpty() && savedOps.isEmpty()) return
        val bytes = savedBytes ?: return
        viewModelScope.launch {
            try { load(bytes) } catch (e: Throwable) { errorRes = officeErrorRes(e) }
        }
    }

    override suspend fun serialize(): ByteArray {
        val wb = workbook?.takeIf { !busy } ?: throw IllegalStateException()
        opsCandidate = done
        return withContext(Dispatchers.Default) { SheetIO.write(wb) }.also { savedBytesCandidate = it }
    }

    private var savedBytesCandidate: ByteArray? = null
    private var opsCandidate: List<Op> = emptyList()

    override fun markSaved() {
        savedBytesCandidate?.let { savedBytes = it }
        savedBytesCandidate = null
        savedOps = opsCandidate
    }

    private var aiOp: Op? = null

    /** The AI may only change a sheet it sees all of: rows missing from its answer count as deleted. */
    override val supportsAi: Boolean
        get() = canEdit && !busy && sheets.getOrNull(selected)?.truncated == false
    override val supportsAiChat: Boolean get() = !loading && errorRes == null && sheets.isNotEmpty()
    override fun aiContext(): com.allfiles.app.ai.AiPayload? {
        val sheet = sheets.getOrNull(selected) ?: return null
        return com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TABLE, table = sheet.rows)
    }

    /** The other sheets, and the formulas of all of them. */
    override suspend fun aiExtra(): String? {
        val all = sheets
        val open = selected
        // The workbook may only be read here, on the main thread, where it is changed too.
        val formulas = workbook?.let { SheetIO.formulas(it) }.orEmpty()
        return withContext(Dispatchers.Default) {
            buildString {
                all.getOrNull(open)?.let { append("The open sheet is \"${it.name}\". ") }
                if (all.size > 1) append("All sheets: ").append(all.joinToString { it.name }).append('\n')
                formulas.forEach { (name, list) ->
                    append("Formulas in \"$name\":\n")
                    list.forEach { append(it).append('\n') }
                }
                all.forEachIndexed { i, s ->
                    if (i == open || s.rows.isEmpty()) return@forEachIndexed
                    append("Sheet \"${s.name}\":\n")
                    s.rows.forEachIndexed { r, row -> if (row.any { it.isNotEmpty() }) append("${r + 1}: ").append(row.joinToString(" | ")).append('\n') }
                }
            }
        }
    }

    override val aiPart: String? get() = sheets.getOrNull(selected)?.name
    override suspend fun showAiPart(part: String?): Boolean {
        val i = sheets.indexOfFirst { it.name == part }
        if (i < 0) return false
        selected = i
        return true
    }

    override fun aiPayload(): com.allfiles.app.ai.AiPayload? {
        val sheet = sheets.getOrNull(selected) ?: return null
        if (sheet.truncated) return null
        return com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TABLE, table = sheet.rows)
    }

    /** Changes only the cells whose shown value changed, so untouched formulas stay formulas. */
    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val table = result.table ?: return false
        val old = sheets.getOrNull(selected) ?: return false
        if (!editingState) startEditing()
        return changeSheet { SheetIO.applyTable(it.workbook, it, old.rows, table) }.also { if (it) aiOp = done.last() }
    }

    override fun undoAi() {
        val op = aiOp ?: return
        aiOp = null
        val at = done.indexOf(op)
        // What was typed later is undone too, and can be brought back with redo.
        if (at >= 0 && !busy) replay(done.take(at), undone + done.drop(at).reversed(), op.sheet)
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
    data class ColumnMenu(val col: Int) : SheetAction
    data object Rename : SheetAction
    data object DeleteSheet : SheetAction
    data class Sort(val col: Int) : SheetAction
    data class Filter(val col: Int) : SheetAction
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
    var findOpen by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var goTo by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val sheet = vm.sheets.getOrNull(vm.selected) ?: return
    Column(Modifier.fillMaxSize()) {
        if (vm.sheets.size > 1 || vm.isEditing) {
            PrimaryScrollableTabRow(selectedTabIndex = vm.selected, edgePadding = 8.dp) {
                vm.sheets.forEachIndexed { i, s ->
                    Tab(selected = i == vm.selected, onClick = { if (i != vm.selected) { vm.selected = i; vm.deselect() } }, text = { Text(s.name, maxLines = 1) })
                }
            }
        }
        if (vm.editsCopy) Column(Modifier.padding(8.dp)) {
            ViewOnlyNote(
                when {
                    vm.copyFailed -> R.string.office_view_only_sheet
                    vm.isEditing -> R.string.sheet_copy_editing
                    else -> R.string.sheet_copy_note
                },
            )
        }
        if (sheet.truncated) Column(Modifier.padding(8.dp)) { ViewOnlyNote(R.string.sheet_truncated) }
        if (vm.isEditing) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val newName = stringResource(R.string.sheet_default_name)
                TextButton(onClick = { if (!vm.addSheet(newName)) onMessage(R.string.error_generic) }) { Text(stringResource(R.string.sheet_add)) }
                TextButton(onClick = { action = SheetAction.Rename }) { Text(stringResource(R.string.sheet_rename)) }
                TextButton(enabled = vm.canDeleteSheet, onClick = { action = SheetAction.DeleteSheet }) { Text(stringResource(R.string.sheet_delete)) }
            }
            SheetToolbar(vm, onFind = { findOpen = true }, onMessage = onMessage)
            if (findOpen) SheetFindBar(vm, onClose = { findOpen = false }) { r, c -> vm.select(r, c); goTo = r to c }
            val sel = vm.selection
            if (sel == null) Text(
                stringResource(R.string.sheet_edit_hint),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            ) else Row(
                Modifier.fillMaxWidth().clickable { action = SheetAction.Cell(sel.row1, sel.col1) }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(sel.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 12.dp))
                Text(remember(vm.sheets, sel) { vm.editText(sel.row1, sel.col1) }.ifEmpty { stringResource(R.string.sheet_type_here) }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            if (vm.busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (sheet.hidden.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(androidx.compose.ui.res.pluralStringResource(R.plurals.sheet_hidden_rows, sheet.hidden.size, sheet.hidden.size), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { showHidden = !showHidden }) { Text(stringResource(if (showHidden) R.string.sheet_hide_rows else R.string.sheet_show_rows)) }
        }
        // A right-to-left sheet starts on the right, whatever the app's language is.
        val direction = if (sheet.rtl) LayoutDirection.Rtl else LocalLayoutDirection.current
        CompositionLocalProvider(LocalLayoutDirection provides direction) {
            Grid(
                sheet, vm.isEditing, if (vm.isEditing) vm.selection else null, showHidden, goTo,
                // The first tap picks a cell, the next one opens it; a long press picks everything up to there.
                onCell = { r, c -> if (vm.selection?.contains(r to c) == true && (vm.selection!!.single || vm.sheets[vm.selected].merged.contains(vm.selection!!))) action = SheetAction.Cell(vm.selection!!.row1, vm.selection!!.col1) else vm.select(r, c) },
                onLong = { r, c -> if (vm.selection == null) vm.select(r, c) else vm.extendTo(r, c) },
                onRow = { action = SheetAction.RowMenu(it) },
                onColumn = { action = SheetAction.ColumnMenu(it) },
            )
        }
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
                    DropdownMenuItem(text = { Text(stringResource(R.string.sheet_select_row)) }, onClick = { vm.selectRow(a.row); action = null })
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
        is SheetAction.ColumnMenu -> AlertDialog(
            onDismissRequest = { action = null },
            title = { Text(stringResource(R.string.csv_column) + " " + SheetIO.columnName(a.col)) },
            text = {
                Column {
                    DropdownMenuItem(text = { Text(stringResource(R.string.sheet_select_column)) }, onClick = { vm.selectColumn(a.col); action = null })
                    DropdownMenuItem(text = { Text(stringResource(R.string.sheet_sort)) }, onClick = { action = SheetAction.Sort(a.col) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.sheet_filter)) }, onClick = { action = SheetAction.Filter(a.col) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_insert_column_before)) }, onClick = {
                        if (!vm.insertColumn(a.col)) onMessage(R.string.error_generic); action = null
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_insert_column_after)) }, onClick = {
                        if (!vm.insertColumn(a.col + 1)) onMessage(R.string.error_generic); action = null
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.csv_delete_column)) }, onClick = {
                        if (!vm.deleteColumn(a.col)) onMessage(R.string.error_generic); action = null
                    })
                }
            },
            confirmButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
        SheetAction.Rename -> {
            var name by remember { mutableStateOf(sheet.name) }
            AlertDialog(
                onDismissRequest = { action = null },
                title = { Text(stringResource(R.string.sheet_rename)) },
                text = {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, singleLine = true,
                        label = { Text(stringResource(R.string.sheet_name)) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    )
                },
                confirmButton = {
                    TextButton(onClick = { if (vm.renameSheet(name)) action = null else onMessage(R.string.sheet_bad_name) }) {
                        Text(stringResource(R.string.action_ok))
                    }
                },
                dismissButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) } },
            )
        }
        SheetAction.DeleteSheet -> AlertDialog(
            onDismissRequest = { action = null },
            title = { Text(stringResource(R.string.sheet_delete)) },
            text = { Text(stringResource(R.string.sheet_delete_confirm, sheet.name)) },
            confirmButton = {
                TextButton(onClick = { if (!vm.deleteSheet()) onMessage(R.string.error_generic); action = null }) {
                    Text(stringResource(R.string.sheet_delete))
                }
            },
            dismissButton = { TextButton(onClick = { action = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
        is SheetAction.Sort -> SortDialog(a.col, vm, onDismiss = { action = null }, onMessage = onMessage)
        is SheetAction.Filter -> FilterDialog(a.col, vm, onDismiss = { action = null }, onMessage = onMessage)
        null -> {}
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Grid(
    sheet: SheetModel, editing: Boolean, selection: CellRange?, showHidden: Boolean, goTo: Pair<Int, Int>?,
    onCell: (Int, Int) -> Unit, onLong: (Int, Int) -> Unit, onRow: (Int) -> Unit, onColumn: (Int) -> Unit,
) {
    val h = rememberScrollState()
    val list = rememberLazyListState()
    // While editing, show one spare row and column so new data can be typed past the end.
    val cols = (sheet.columnCount + if (editing) 1 else 0).coerceAtLeast(1)
    val rowCount = sheet.rows.size + if (editing) 1 else 0
    val shown = remember(rowCount, sheet.hidden, showHidden) { (0 until rowCount).filter { showHidden || it !in sheet.hidden } }
    val colPx = with(androidx.compose.ui.platform.LocalDensity.current) { COL_W.roundToPx() }
    LaunchedEffect(goTo) {
        if (goTo == null) return@LaunchedEffect
        val i = shown.indexOf(goTo.first)
        if (i >= 0) list.scrollToItem((i - 2).coerceAtLeast(0))
        h.scrollTo(((goTo.second - 1) * colPx).coerceAtLeast(0))
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.background(MaterialTheme.colorScheme.secondaryContainer)) {
            Box(Modifier.width(NUM_W).height(32.dp))
            Row(Modifier.horizontalScroll(h)) {
                for (c in 0 until cols) {
                    Box(
                        Modifier.width(COL_W).height(32.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                            .combinedClickable(onClick = { if (editing) onColumn(c) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(SheetIO.columnName(c), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        HorizontalDivider()
        LazyColumn(Modifier.weight(1f), state = list) {
            items(shown) { r -> SheetRow(r, sheet, cols, h, editing, selection, onCell, onLong, onRow) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetRow(
    r: Int, sheet: SheetModel, cols: Int, h: ScrollState, editing: Boolean, selection: CellRange?,
    onCell: (Int, Int) -> Unit, onLong: (Int, Int) -> Unit, onRow: (Int) -> Unit,
) {
    val row = sheet.rows.getOrNull(r) ?: emptyList()
    val merged = remember(sheet.merged, r) { sheet.merged.filter { r in it.rows } }
    Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(
            Modifier.width(NUM_W).heightIn(min = 36.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .combinedClickable(onClick = { if (editing) onRow(r) }),
            contentAlignment = Alignment.Center,
        ) { Text((r + 1).toString(), style = MaterialTheme.typography.labelSmall) }
        Row(Modifier.horizontalScroll(h)) {
            var c = 0
            while (c < cols) {
                val col = c
                // A merged cell is as wide as its columns; in the rows under its first it is left empty.
                val m = merged.firstOrNull { col in it.cols }
                val span = m?.let { minOf(it.col2, cols - 1) - col + 1 } ?: 1
                c += span
                val v = if (m != null && m.row1 != r) "" else row.getOrNull(col) ?: ""
                val look = if (m != null) sheet.look(m.row1, m.col1) else sheet.look(r, col)
                val picked = selection != null && (r to col) in selection
                val fill = colorOf(look?.fill) ?: if (look?.fill == "000000") androidx.compose.ui.graphics.Color.Black else null
                Box(
                    Modifier.width(COL_W * span).heightIn(min = 36.dp).fillMaxHeight()
                        .then(if (fill != null) Modifier.background(fill) else Modifier)
                        .then(if (picked) Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)) else Modifier)
                        .border(if (picked) 1.5.dp else 0.5.dp, if (picked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                        .combinedClickable(onClick = { if (editing) onCell(r, col) }, onLongClick = { if (editing) onLong(r, col) })
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    val numeric = v.isNotEmpty() && v.replace(",", "").replace("%", "").toDoubleOrNull() != null
                    val align = when (look?.align) {
                        CellAlign.LEFT -> TextAlign.Left
                        CellAlign.CENTER -> TextAlign.Center
                        CellAlign.RIGHT -> TextAlign.Right
                        null -> if (numeric) TextAlign.End else null
                    }
                    Text(
                        v, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontFamily = if (numeric) FontFamily.Monospace else null,
                        color = when {
                            // On a coloured cell the theme's own text colour could be unreadable.
                            fill != null && (look?.color == null || look.color == "000000") -> if (fill.luminance() > 0.4f) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White
                            else -> colorOf(look?.color) ?: androidx.compose.ui.graphics.Color.Unspecified
                        },
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content).let { st ->
                            if (look == null) st else st.merge(com.allfiles.app.files.office.DocLook(look.bold, look.italic, look.underline, size = look.size).span())
                        },
                        modifier = if (align != null) Modifier.fillMaxWidth() else Modifier,
                        textAlign = align,
                    )
                }
            }
        }
    }
}
