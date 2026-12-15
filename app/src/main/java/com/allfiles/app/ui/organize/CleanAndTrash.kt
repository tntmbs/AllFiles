package com.allfiles.app.ui.organize

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.IndexedFile
import com.allfiles.app.data.TrashException
import com.allfiles.app.data.TrashItem
import com.allfiles.app.data.TrashProblem
import com.allfiles.app.data.TrashSource
import com.allfiles.app.files.FileCategory
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.file.CreateDocumentAs
import kotlinx.coroutines.launch

fun IndexedFile.toTrashSource(context: Context) = TrashSource(
    uri = uri.toUri(), name = name, mime = mime, kind = kind, size = size, parentUri = parentUri.toUri(),
    location = folder.ifBlank { context.getString(R.string.library_top_folder) },
)

/**
 * Moves library files to the Trash, one by one. Returns (moved, problems). A file that can't go to the Trash is
 * left where it is and counted as a problem.
 */
suspend fun moveFilesToTrash(context: Context, files: List<IndexedFile>, forGood: Boolean): Pair<Int, Int> {
    val c = context.appContainer
    var moved = 0
    var failed = 0
    for (f in files) {
        val ok = if (forGood) c.trash.deleteForGood(f.uri.toUri()) else runCatching { c.trash.moveToTrash(f.toTrashSource(context)); true }.getOrElse { false }
        if (ok) {
            moved++
            c.library.forget(f.id)
            c.database.recentDao().findByUri(f.uri)?.let { c.recents.remove(it) }
        } else failed++
    }
    return moved to failed
}

/** Shows what takes the most space in the library folders and lets the user delete it (to the Trash). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanerScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, onManageFolders: () -> Unit, onOpenTrash: () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val roots by c.library.observeRoots().collectAsState(initial = null)
    val biggest by remember { c.library.observeBiggest(400) }.collectAsState(initial = emptyList())
    val total by c.library.observeTotalSize().collectAsState(initial = 0L)
    val progress by c.library.progress.collectAsState()
    var filter by remember { mutableStateOf<FileCategory?>(null) }
    val selected = remember { mutableStateListOf<Long>() }
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    val addFolder = rememberAddFolder()

    val shown = biggest.filter { f -> filter?.matches(kindFromName(f.kind)) ?: true }
    val chosen = biggest.filter { it.id in selected }
    val chosenBytes = chosen.sumOf { it.size }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cleaner_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = { IconButton(onClick = onOpenTrash) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.trash_title)) } },
            )
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                BottomAppBar {
                    Text(countLine(context, chosen.size, chosenBytes), modifier = Modifier.weight(1f).padding(start = 16.dp))
                    Button(onClick = { confirm = true }, enabled = !working, modifier = Modifier.padding(end = 12.dp)) { Text(stringResource(R.string.cleaner_delete)) }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (progress.running || working) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (roots?.isEmpty() == true) {
                NoFoldersCard(stringResource(R.string.cleaner_no_folders), onAdd = addFolder)
                return@Column
            }
            Text(
                stringResource(R.string.cleaner_total, formatSize(context, total)),
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = filter == null, onClick = { filter = null }, label = { Text(stringResource(R.string.filter_all)) })
                FileCategory.entries.forEach { cat ->
                    val bytes = biggest.filter { cat.matches(kindFromName(it.kind)) }.sumOf { it.size }
                    FilterChip(
                        selected = filter == cat, onClick = { filter = if (filter == cat) null else cat },
                        label = { Text(stringResource(cat.label) + " · " + formatSize(context, bytes)) },
                    )
                }
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.id }) { f ->
                    LibraryFileRow(
                        f, selected = f.id in selected,
                        onLongClick = { scope.launch { onOpen(openLibraryFile(context, f.uri)) } },
                    ) { if (f.id in selected) selected.remove(f.id) else selected.add(f.id) }
                }
                item { Text(stringResource(R.string.cleaner_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
            }
        }
    }

    if (confirm) {
        val room = c.trash.hasRoomFor(chosenBytes)
        val notDeletable = chosen.count { !it.canDelete }
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(androidx.compose.ui.res.pluralStringResource(R.plurals.cleaner_confirm_title, chosen.size, chosen.size)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (room) R.string.cleaner_confirm_trash else R.string.cleaner_confirm_no_room, formatSize(context, chosenBytes)))
                    if (notDeletable > 0) Text(stringResource(R.string.cleaner_some_locked, notDeletable), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    if (room) {
                        TextButton(onClick = {
                            confirm = false; working = true
                            scope.launch {
                                val (moved, failed) = moveFilesToTrash(context, chosen, forGood = false)
                                working = false; selected.clear()
                                snackbar.showSnackbar(context.getString(if (failed == 0) R.string.cleaner_moved else R.string.cleaner_moved_some, moved, failed))
                            }
                        }) { Text(stringResource(R.string.cleaner_to_trash)) }
                    }
                    TextButton(onClick = {
                        confirm = false; working = true
                        scope.launch {
                            val (moved, failed) = moveFilesToTrash(context, chosen, forGood = true)
                            working = false; selected.clear()
                            snackbar.showSnackbar(context.getString(if (failed == 0) R.string.cleaner_deleted else R.string.cleaner_moved_some, moved, failed))
                        }
                    }) { Text(stringResource(R.string.cleaner_delete_forever), color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Deleted files, kept for 30 days. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val items by c.trash.observe().collectAsState(initial = emptyList())
    var confirmEmpty by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<TrashItem?>(null) }
    var saveAs by remember { mutableStateOf<TrashItem?>(null) }
    fun say(res: Int) = scope.launch { snackbar.showSnackbar(context.getString(res)) }

    val chooser = rememberLauncherForActivityResult(CreateDocumentAs()) { target ->
        val item = saveAs; saveAs = null
        if (target != null && item != null) scope.launch {
            runCatching { c.trash.restoreTo(item, target) }
                .onSuccess { say(R.string.trash_restored); com.allfiles.app.data.LibraryIndexWorker.runNow(context) }
                .onFailure { say(R.string.trash_restore_failed) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.trash_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    if (items.isNotEmpty()) IconButton(onClick = { confirmEmpty = true }) { Icon(Icons.Filled.DeleteForever, contentDescription = stringResource(R.string.trash_empty)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    stringResource(R.string.trash_explain, com.allfiles.app.data.TrashRepository.KEEP_DAYS) +
                        if (items.isNotEmpty()) "\n" + countLine(context, items.size, items.sumOf { it.size }) else "",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp),
                )
            }
            if (items.isEmpty()) item { Text(stringResource(R.string.trash_none), modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(items, key = { it.id }) { t ->
                FileRow(
                    name = t.name, kind = kindFromName(t.kind),
                    details = formatSize(context, t.size) + "  ·  " + t.location + "  ·  " +
                        context.resources.getQuantityString(R.plurals.trash_days_left, c.trash.daysLeft(t), c.trash.daysLeft(t)),
                    onClick = {},
                    trailing = {
                        Row {
                            IconButton(onClick = {
                                scope.launch {
                                    val back = runCatching { c.trash.restore(t) }.getOrNull()
                                    if (back != null) { say(R.string.trash_restored); com.allfiles.app.data.LibraryIndexWorker.runNow(context) } else { saveAs = t; runCatching { chooser.launch(t.name to (t.mime ?: "application/octet-stream")) } }
                                }
                            }) { Icon(Icons.Filled.Restore, contentDescription = stringResource(R.string.trash_restore)) }
                            IconButton(onClick = { deleting = t }) { Icon(Icons.Filled.DeleteForever, contentDescription = stringResource(R.string.trash_delete_forever)) }
                        }
                    },
                )
            }
        }
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.trash_empty)) },
            text = { Text(stringResource(R.string.trash_empty_confirm, items.size)) },
            confirmButton = { TextButton(onClick = { confirmEmpty = false; scope.launch { c.trash.emptyTrash() } }) { Text(stringResource(R.string.trash_empty), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmEmpty = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    deleting?.let { t ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.trash_delete_forever)) },
            text = { Text(stringResource(R.string.trash_delete_confirm, t.name)) },
            confirmButton = { TextButton(onClick = { deleting = null; scope.launch { c.trash.purge(t) } }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Moves one recent's file to the Trash. Returns a message resource. */
suspend fun trashRecent(context: Context, recent: com.allfiles.app.data.RecentFile): Int {
    val c = context.appContainer
    val indexed = c.library.fileByUri(recent.uri)
    val src = indexed?.toTrashSource(context) ?: TrashSource(
        uri = recent.uri.toUri(), name = recent.name, mime = recent.mimeType, kind = recent.kind, size = recent.size, parentUri = null,
        location = c.fileAccess.describeLocation(recent.uri.toUri(), context.getString(R.string.internal_storage)) ?: "",
    )
    return try {
        c.trash.moveToTrash(src)
        indexed?.let { c.library.forget(it.id) }
        c.recents.remove(recent)
        R.string.trash_moved_one
    } catch (e: TrashException) {
        when (e.problem) {
            TrashProblem.NO_SPACE -> R.string.trash_no_space
            TrashProblem.CANT_DELETE -> R.string.trash_cant_delete
            TrashProblem.FAILED -> R.string.trash_failed
        }
    }
}
