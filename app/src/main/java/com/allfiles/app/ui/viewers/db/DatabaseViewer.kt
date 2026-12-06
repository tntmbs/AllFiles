package com.allfiles.app.ui.viewers.db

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.allfiles.app.files.db.DbSource
import com.allfiles.app.files.db.SqliteSource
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
private const val MAX_DB_BYTES = 300L * 1024 * 1024

/** Access and SQLite databases, read only: list of tables, then a table's rows 200 at a time. */
class DatabaseViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app) {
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
    var rows by mutableStateOf<List<List<String>>>(emptyList())
        private set
    var total by mutableStateOf(0L)
        private set
    var loadingRows by mutableStateOf(false)
        private set

    private var source: DbSource? = null
    private var copy: File? = null
    private val lock = Mutex() // database objects aren't thread-safe

    init {
        viewModelScope.launch {
            try {
                tables = withContext(Dispatchers.IO) {
                    val ext = if (file.type.kind == Kind.ACCESS_DB) (file.type.extension.ifEmpty { "mdb" }) else "db"
                    val f = File(getApplication<Application>().cacheDir, "db-${System.nanoTime()}.$ext")
                    getApplication<Application>().appContainer.fileAccess.copyToFile(file.readUri, f, MAX_DB_BYTES)
                    copy = f
                    val s = if (file.type.kind == Kind.ACCESS_DB) AccessSource(f) else SqliteSource(f)
                    source = s
                    s.tables()
                }
            } catch (e: FileTooLargeException) {
                errorRes = R.string.error_db_too_large
            } catch (e: Throwable) {
                errorRes = R.string.error_db_open
            } finally {
                loading = false
            }
        }
    }

    fun open(name: String?) {
        table = name
        rows = emptyList()
        columns = emptyList()
        total = 0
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
                val (cols, page, count) = withContext(Dispatchers.IO) {
                    lock.withLock {
                        Triple(
                            if (offset == 0) s.columns(name) else columns,
                            s.rows(name, offset, PAGE),
                            if (offset == 0) s.rowCount(name) else total,
                        )
                    }
                }
                if (table == name) {
                    columns = cols
                    rows = rows + page
                    total = count
                }
            } catch (e: Throwable) {
                errorRes = R.string.error_db_open
            } finally {
                loadingRows = false
            }
        }
    }

    override fun onCleared() {
        runCatching { source?.close() }
        copy?.delete()
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { DatabaseViewModel(app, file) } }
    }
}

@Composable
fun DatabaseViewer(file: OpenedFile) {
    val app = LocalContext.current.applicationContext as Application
    val vm: DatabaseViewModel = viewModel(key = "db-${file.recent.id}", factory = DatabaseViewModel.factory(app, file))
    BackHandler(enabled = vm.table != null) { vm.open(null) }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.table == null -> LazyColumn(Modifier.fillMaxSize()) {
            item { Column(Modifier.padding(12.dp)) { ViewOnlyNote(R.string.db_read_only) } }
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

@Composable
private fun TableView(vm: DatabaseViewModel) {
    val h = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        ListItem(
            headlineContent = { Text(vm.table ?: "", fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text(stringResource(R.string.db_rows, vm.rows.size, vm.total)) },
            leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
            modifier = Modifier.clickable { vm.open(null) },
        )
        HorizontalDivider()
        Row(Modifier.background(MaterialTheme.colorScheme.secondaryContainer).horizontalScroll(h)) {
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
                Row(Modifier.horizontalScroll(h)) {
                    vm.rows[i].forEach { v ->
                        Box(Modifier.width(COL_W).heightIn(min = 34.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(6.dp)) {
                            Text(v, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content))
                        }
                    }
                }
            }
            if (vm.rows.size < vm.total) {
                item { TextButton(onClick = { vm.more() }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.db_load_more)) } }
            }
        }
    }
}
