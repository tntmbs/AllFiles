package com.allfiles.app.ui.viewers.db

import com.allfiles.app.files.db.NewColumn
import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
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
import com.allfiles.app.files.FileTooLargeException
import com.allfiles.app.files.Kind
import com.allfiles.app.files.db.AccessSource
import com.allfiles.app.files.db.BadValueException
import com.allfiles.app.files.db.DbRefusedException
import com.allfiles.app.files.db.DbRow
import com.allfiles.app.files.db.DbSource
import com.allfiles.app.files.db.SqliteSource
import com.allfiles.app.files.db.TableEdit
import com.allfiles.app.files.db.checkAccess
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.viewers.office.CenteredMessage
import com.allfiles.app.ui.viewers.office.CenteredProgress
import com.allfiles.app.ui.viewers.office.ViewOnlyNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private const val PAGE = 200
/** Rows of the open table the AI chat works with. */
private const val MAX_AI_ROWS = 4000L
private const val MAX_DB_BYTES = 300L * 1024 * 1024

/** Databases up to this size can be edited (the saved file is written from memory). */
private const val MAX_DB_EDIT_BYTES = 100L * 1024 * 1024

/**
 * Access and SQLite databases: list of tables, then a table's rows 200 at a time. In edit mode cells can be
 * changed and rows added or deleted; all changes go into a private copy until the user saves.
 */
class DatabaseViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var tables by mutableStateOf<List<String>>(emptyList())
        private set
    var table by mutableStateOf<String?>(null)
        private set
    var columns by mutableStateOf<List<String>>(emptyList())
        private set
    var rows by mutableStateOf<List<DbRow>>(emptyList())
        private set
    var total by mutableStateOf(0L)
        private set
    var loadingRows by mutableStateOf(false)
        private set
    var tableEdit by mutableStateOf(TableEdit(false))
        private set

    private var source: DbSource? = null
    private var copy: File? = null
    private val lock = Mutex() // database objects aren't thread-safe
    private val isAccess = file.type.kind == Kind.ACCESS_DB

    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)
    var busy by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            try {
                tables = withContext(Dispatchers.IO) {
                    val s = openCopy(writable = false)
                    s.tables()
                }
            } catch (e: FileTooLargeException) {
                errorRes = R.string.error_db_too_large
            } catch (e: Throwable) {
                android.util.Log.w("AllFiles", "database open failed", e)
                errorRes = R.string.error_db_open
            } finally {
                loading = false
            }
        }
    }

    /** Copies the user's file into our cache and opens the copy. */
    private fun openCopy(writable: Boolean): DbSource {
        runCatching { source?.close() }
        source = null
        copy?.delete()
        val ext = if (isAccess) (file.type.extension.ifEmpty { "mdb" }) else "db"
        val f = File(getApplication<Application>().cacheDir, "db-${System.nanoTime()}.$ext")
        getApplication<Application>().appContainer.fileAccess.copyToFile(file.readUri, f, MAX_DB_BYTES)
        copy = f
        return open(f, writable)
    }

    private fun open(f: File, writable: Boolean): DbSource {
        val s = if (isAccess) AccessSource(f, writable) else SqliteSource(f, writable)
        source = s
        return s
    }

    fun open(name: String?) {
        table = name
        rows = emptyList()
        columns = emptyList()
        total = 0
        tableEdit = TableEdit(false)
        if (name != null) more()
    }

    fun more() {
        val name = table ?: return
        val s = source ?: return
        if (loadingRows) return
        loadingRows = true
        viewModelScope.launch {
            try {
                val offset = rows.size
                val result = withContext(Dispatchers.IO) {
                    lock.withLock {
                        Page(
                            if (offset == 0) s.columns(name) else columns,
                            s.rows(name, offset, PAGE),
                            if (offset == 0) s.rowCount(name) else total,
                            if (offset == 0) s.editInfo(name) else tableEdit,
                        )
                    }
                }
                if (table == name) {
                    columns = result.cols
                    rows = rows + result.rows
                    total = result.count
                    tableEdit = result.edit
                }
            } catch (e: Throwable) {
                errorRes = R.string.error_db_open
            } finally {
                loadingRows = false
            }
        }
    }

    private class Page(val cols: List<String>, val rows: List<DbRow>, val count: Long, val edit: TableEdit)

    /** Reads the rows that were on screen again (after a change). */
    private suspend fun reload() {
        val name = table ?: return
        val s = source ?: return
        val n = rows.size.coerceAtLeast(PAGE)
        val result = withContext(Dispatchers.IO) {
            lock.withLock { Page(s.columns(name), s.rows(name, 0, n), s.rowCount(name), s.editInfo(name)) }
        }
        if (table == name) {
            columns = result.cols
            rows = result.rows
            total = result.count
            tableEdit = result.edit
        }
    }

    // ------------------------------------------------------------------ editing

    override val canEdit: Boolean get() = !loading && errorRes == null && source != null && (copy?.length() ?: 0) <= MAX_DB_EDIT_BYTES
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        viewModelScope.launch { enterEditing() }
    }

    /** False when the database can't be opened for writing. */
    private suspend fun enterEditing(): Boolean {
        if (editingState) return true
        if (!canEdit || busy) return false
        busy = true
        return run {
            try {
                withContext(Dispatchers.IO) {
                    lock.withLock {
                        val f = copy ?: throw IllegalStateException()
                        runCatching { source?.close() }
                        try {
                            open(f, writable = true)
                        } catch (e: Throwable) {
                            open(f, writable = false)
                            throw e
                        }
                    }
                }
                editingState = true
                reload()
                true
            } catch (e: Throwable) {
                android.util.Log.w("AllFiles", "database can't be opened for editing", e)
                message = R.string.db_cant_edit
                false
            } finally {
                busy = false
            }
        }
    }

    override fun discardChanges() {
        beforeAi?.first?.delete()
        beforeAi = null
        editingState = false
        val wasDirty = dirtyState
        dirtyState = false
        viewModelScope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    lock.withLock {
                        // Throw away the edited copy: read the user's file again.
                        if (wasDirty) openCopy(writable = false) else copy?.let { runCatching { source?.close() }; open(it, false) }
                    }
                }
                tables = withContext(Dispatchers.IO) { lock.withLock { source!!.tables() } }
                if (table != null && table !in tables) open(null) else reload()
            } catch (e: Throwable) {
                errorRes = R.string.error_db_open
            } finally {
                busy = false
            }
        }
    }

    /** A message for the screen to show once (a string resource), e.g. why a change was refused. */
    var message by mutableStateOf<Int?>(null)

    /** Runs a change; returns null when it worked, or the problem to show in the dialog. */
    private suspend fun change(block: (DbSource, String) -> Unit): String? = changeIn(table) { s, t -> block(s, t ?: throw DbRefusedException(null)) }

    private suspend fun changeIn(name: String?, block: (DbSource, String?) -> Unit): String? {
        val s = source ?: return null
        val ctx = getApplication<Application>()
        return try {
            withContext(Dispatchers.IO) { lock.withLock { block(s, name) } }
            dirtyState = true
            reload()
            null
        } catch (e: BadValueException) {
            when {
                e.kind == "number" -> ctx.getString(R.string.db_bad_number)
                e.kind == "date" -> ctx.getString(R.string.db_bad_date)
                e.kind == "yesno" -> ctx.getString(R.string.db_bad_yesno)
                e.kind.startsWith("length:") -> ctx.getString(R.string.db_bad_length, e.kind.substringAfter(':').toIntOrNull() ?: 0)
                else -> ctx.getString(R.string.db_bad_value)
            }
        } catch (e: DbRefusedException) {
            ctx.getString(R.string.db_refused) + (e.message?.takeIf { it.isNotBlank() }?.let { "\n\n$it" } ?: "")
        } catch (e: Throwable) {
            ctx.getString(R.string.db_refused)
        }
    }

    suspend fun updateCell(row: DbRow, column: String, value: String?): String? =
        change { s, t -> s.update(t, row.id ?: throw DbRefusedException(null), column, value) }

    suspend fun insertRow(values: Map<String, String>): String? = change { s, t -> s.insert(t, values) }

    suspend fun deleteRow(row: DbRow): String? = change { s, t -> s.delete(t, row.id ?: throw DbRefusedException(null)) }

    suspend fun addColumn(column: NewColumn): String? = change { s, t -> s.addColumn(t, column) }

    /** Makes a table and opens it. */
    suspend fun createTable(name: String, columns: List<NewColumn>): String? {
        val problem = changeIn(null) { s, _ -> s.createTable(name, columns) }
        if (problem == null) {
            tables = withContext(Dispatchers.IO) { lock.withLock { source!!.tables() } }
            open(name)
        }
        return problem
    }

    // ---- AI chat: reads the tables, and can change the rows of the open one

    override val supportsAiChat: Boolean get() = !loading && errorRes == null && source != null
    override val supportsAi: Boolean get() = canEdit && !busy && table != null && columns.isNotEmpty() && (!editingState || tableEdit.editable)
    override val aiPart: String? get() = table

    override suspend fun showAiPart(part: String?): Boolean {
        if (part == null || part !in tables) return false
        if (table != part) open(part)
        loadForAi()
        return table == part
    }

    /** The open table's rows on screen under its column names. */
    override fun aiPayload(): com.allfiles.app.ai.AiPayload? =
        if (table == null || columns.isEmpty()) null
        else com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TABLE, table = listOf(columns) + rows.map { it.cells })

    /** Loads up to [MAX_AI_ROWS] rows of the open table, so the AI isn't limited to the ones scrolled to. */
    private suspend fun loadForAi() {
        while (table != null && errorRes == null && (columns.isEmpty() || rows.size < minOf(total, MAX_AI_ROWS))) {
            val before = rows.size
            if (!loadingRows) more()
            while (loadingRows) kotlinx.coroutines.delay(30)
            if (rows.size == before) return
        }
    }

    override suspend fun aiRead(): com.allfiles.app.ai.AiPayload? {
        if (table == null) return null // everything is in aiExtra then
        loadForAi()
        return aiContext()
    }

    override suspend fun aiExtra(): String? {
        val s = source ?: return null
        val open = table
        val shown = rows.size
        return withContext(Dispatchers.IO) {
            lock.withLock {
                buildString {
                    append(if (open == null) "A database. Its tables:\n" else "The open table is \"$open\" (its first row above is the column names). All tables of the database:\n")
                    for (t in s.tables()) {
                        val n = runCatching { s.rowCount(t) }.getOrDefault(-1)
                        append("Table \"$t\", $n rows, columns: ").append(runCatching { s.columns(t) }.getOrDefault(emptyList()).joinToString(" | ")).append('\n')
                        if (t == open) { if (n > shown) append("(only the first $shown rows of it are given)\n"); continue }
                        if (length > 1_000_000) continue
                        runCatching { s.rows(t, 0, PAGE) }.getOrDefault(emptyList()).forEach { append(it.cells.joinToString(" | ") { c -> c.take(300) }).append('\n') }
                        if (n > PAGE) append("(only the first $PAGE rows of it are given)\n")
                    }
                }
            }
        }
    }

    /** The database file and whether it had changes before the AI's last change. */
    private var beforeAi: Pair<File, Boolean>? = null

    /** All of the change or, when the database refuses a part of it, nothing. */
    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val new = result.table ?: return false
        val name = table ?: return false
        if (new.firstOrNull() != columns) return false // columns can't be changed this way
        val shown = rows.size
        // Rows that weren't part of the change must never count as deleted.
        if (!enterEditing() || !tableEdit.editable || rows.size != shown) return false
        val s = source ?: return false
        val old = rows
        val cols = columns
        busy = true
        return try {
            withContext(Dispatchers.IO) { lock.withLock { backup() } }
            val ok = withContext(Dispatchers.IO) {
                lock.withLock {
                    runCatching { s.applyRows(name, cols, old, new.drop(1)) }.onFailure { android.util.Log.w("AllFiles", "AI change refused", it) }.isSuccess
                }
            }
            if (ok) { dirtyState = true; reload() } else restore()
            ok
        } finally {
            busy = false
        }
    }

    private fun backup() {
        beforeAi?.first?.delete()
        val f = File(getApplication<Application>().cacheDir, "dbundo-${System.nanoTime()}")
        copy!!.copyTo(f, overwrite = true)
        beforeAi = f to dirtyState
    }

    private suspend fun restore() {
        val (f, dirty) = beforeAi ?: return
        beforeAi = null
        withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching { source?.close() }
                f.copyTo(copy!!, overwrite = true)
                f.delete()
                open(copy!!, writable = editingState)
            }
        }
        dirtyState = dirty
        tables = withContext(Dispatchers.IO) { lock.withLock { source!!.tables() } }
        reload()
    }

    override fun undoAi() {
        viewModelScope.launch { restore() }
    }

    override suspend fun serialize(): ByteArray = withContext(Dispatchers.IO) {
        lock.withLock { copy?.readBytes() ?: throw IllegalStateException("no copy") }
    }

    /** Opens the bytes to save as a database again: same tables, same row counts, and (SQLite) no damage. */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.IO) {
        val s = source ?: return@withContext R.string.error_save_failed
        val (names, counts) = lock.withLock {
            val n = s.tables()
            n to n.associateWith { runCatching { s.rowCount(it) }.getOrDefault(-1L) }.filterValues { it >= 0 }
        }
        val f = File(getApplication<Application>().cacheDir, "dbcheck-${System.nanoTime()}.${if (isAccess) file.type.extension.ifEmpty { "mdb" } else "db"}")
        try {
            f.writeBytes(bytes)
            val ok = if (isAccess) checkAccess(f, names, counts) else SqliteSource.check(f, names, counts)
            if (ok) null else R.string.error_save_check_format
        } finally {
            f.delete()
        }
    }

    override fun markSaved() {
        dirtyState = false
    }

    override fun onCleared() {
        runCatching { source?.close() }
        copy?.delete()
        beforeAi?.first?.delete()
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { DatabaseViewModel(app, file) } }
    }
}

@Composable
fun DatabaseViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: DatabaseViewModel = viewModel(key = "db-${file.recent.id}", factory = DatabaseViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    LaunchedEffect(vm.message) {
        vm.message?.let { onMessage(it); vm.message = null }
    }
    BackHandler(enabled = vm.table != null && !vm.isEditing) { vm.open(null) }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.table == null -> LazyColumn(Modifier.fillMaxSize()) {
            if (vm.isEditing) item {
                var creating by remember { mutableStateOf(false) }
                TextButton(onClick = { creating = true }, enabled = !vm.busy, modifier = Modifier.padding(horizontal = 8.dp)) { Icon(Icons.Filled.Add, null); Text(" " + stringResource(R.string.db_new_table)) }
                if (creating) NewTableDialog(vm.tables, onDismiss = { creating = false }) { name, cols -> vm.createTable(name, cols).also { if (it == null) creating = false } }
            }
            item { Column(Modifier.padding(12.dp)) { ViewOnlyNote(if (vm.isEditing) R.string.db_edit_note else R.string.db_read_only) } }
            if (vm.tables.isEmpty()) item { Text(stringResource(R.string.db_no_tables), Modifier.padding(16.dp)) }
            items(vm.tables) { t ->
                ListItem(
                    headlineContent = { Text(t, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) },
                    leadingContent = { Icon(Icons.Filled.TableChart, null) },
                    modifier = Modifier.clickable { vm.open(t) },
                )
            }
        }
        else -> TableView(vm)
    }
}

private val COL_W = 150.dp
private val ACTION_W = 48.dp

@Composable
private fun TableView(vm: DatabaseViewModel) {
    val h = rememberScrollState()
    val editing = vm.isEditing && vm.tableEdit.editable
    var cell by remember { mutableStateOf<Pair<DbRow, Int>?>(null) }
    var deleting by remember { mutableStateOf<DbRow?>(null) }
    var adding by remember { mutableStateOf(false) }
    var addingColumn by remember { mutableStateOf(false) }
    if (addingColumn) NewColumnDialog(vm.columns, onDismiss = { addingColumn = false }) { c -> vm.addColumn(c).also { if (it == null) addingColumn = false } }
    Column(Modifier.fillMaxSize()) {
        ListItem(
            headlineContent = { Text(vm.table ?: "", fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text(stringResource(R.string.db_rows, vm.rows.size, vm.total)) },
            leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
            trailingContent = if (editing) {
                {
                    Row {
                        TextButton(onClick = { addingColumn = true }) { Text(stringResource(R.string.db_add_column)) }
                        TextButton(onClick = { adding = true }) { Icon(Icons.Filled.Add, null); Text(" " + stringResource(R.string.db_add_row)) }
                    }
                }
            } else null,
            modifier = Modifier.clickable { vm.open(null) },
        )
        if (vm.isEditing && !vm.tableEdit.editable && vm.tableEdit.reasonRes != null) {
            Column(Modifier.padding(horizontal = 12.dp)) { ViewOnlyNote(vm.tableEdit.reasonRes!!) }
        }
        HorizontalDivider()
        Row(Modifier.background(MaterialTheme.colorScheme.secondaryContainer).horizontalScroll(h)) {
            if (editing) Box(Modifier.width(ACTION_W))
            vm.columns.forEach { c ->
                Box(Modifier.width(COL_W).heightIn(min = 36.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(6.dp)) {
                    Text(c, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            items(vm.rows.size) { i ->
                if (i >= vm.rows.size - 20 && vm.rows.size < vm.total) {
                    LaunchedEffect(vm.rows.size) { vm.more() }
                }
                val row = vm.rows[i]
                Row(Modifier.horizontalScroll(h), verticalAlignment = Alignment.CenterVertically) {
                    if (editing) {
                        IconButton(onClick = { deleting = row }, enabled = row.id != null && !vm.busy, modifier = Modifier.width(ACTION_W)) {
                            Icon(Icons.Filled.Delete, stringResource(R.string.db_delete_row), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    row.cells.forEachIndexed { c, v ->
                        val col = vm.tableEdit.columns.getOrNull(c)
                        val canType = editing && row.id != null && col?.editable == true && c !in row.blobs
                        Box(
                            Modifier.width(COL_W).heightIn(min = 34.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                .clickable(enabled = canType) { cell = row to c }
                                .padding(6.dp),
                        ) {
                            Text(
                                v, maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                                fontStyle = if (c in row.blobs) FontStyle.Italic else FontStyle.Normal,
                            )
                        }
                    }
                }
            }
            if (vm.rows.size < vm.total) {
                item { TextButton(onClick = { vm.more() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.db_load_more)) } }
            }
        }
    }

    cell?.let { (row, c) ->
        val col = vm.tableEdit.columns.getOrNull(c)
        if (col == null) { cell = null; return@let }
        CellDialog(
            column = col.name,
            type = col.typeLabel,
            initial = row.cells.getOrNull(c) ?: "",
            initialNull = c in row.nulls,
            onCancel = { cell = null },
            onSave = { value -> vm.updateCell(row, col.name, value).also { if (it == null) cell = null } },
        )
    }
    deleting?.let { row ->
        var problem by remember { mutableStateOf<String?>(null) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.db_delete_row)) },
            text = { Text(problem ?: stringResource(R.string.db_delete_row_confirm, row.cells.firstOrNull().orEmpty())) },
            confirmButton = {
                TextButton(onClick = { scope.launch { problem = vm.deleteRow(row); if (problem == null) deleting = null } }, enabled = problem == null) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (adding) {
        AddRowDialog(vm, onDone = { adding = false })
    }
}

@Composable
private fun CellDialog(column: String, type: String, initial: String, initialNull: Boolean, onCancel: () -> Unit, onSave: suspend (String?) -> String?) {
    var text by remember { mutableStateOf(if (initialNull) "" else initial) }
    var empty by remember { mutableStateOf(initialNull) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(column, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (type.isNotBlank()) Text(stringResource(R.string.db_column_type, type), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = text, onValueChange = { text = it; empty = false; problem = null },
                    enabled = !empty,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { empty = !empty; problem = null }) {
                    Checkbox(checked = empty, onCheckedChange = { empty = it; problem = null })
                    Text(stringResource(R.string.db_empty_value))
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                saving = true
                scope.launch { problem = onSave(if (empty) null else text); saving = false }
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun AddRowDialog(vm: DatabaseViewModel, onDone: () -> Unit) {
    val values = remember { mutableStateMapOf<String, String>() }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.db_add_row)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.db_add_row_hint), style = MaterialTheme.typography.bodySmall)
                vm.tableEdit.columns.filter { it.editable }.forEach { c ->
                    OutlinedTextField(
                        value = values[c.name] ?: "",
                        onValueChange = { values[c.name] = it; problem = null },
                        label = { Text(c.name + if (c.typeLabel.isNotBlank()) " (${c.typeLabel})" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                saving = true
                scope.launch {
                    problem = vm.insertRow(values.toMap())
                    saving = false
                    if (problem == null) onDone()
                }
            }) { Text(stringResource(R.string.db_add_row)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.action_cancel)) } },
    )
}
