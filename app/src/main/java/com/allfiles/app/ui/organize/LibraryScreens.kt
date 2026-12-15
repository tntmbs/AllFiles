package com.allfiles.app.ui.organize

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.IndexedFile
import com.allfiles.app.data.LibraryRoot
import com.allfiles.app.files.FileCategory
import com.allfiles.app.files.FileTypeDetector
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.AppListItem
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.common.kindLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The kind of a file the system picker returned, read from its name, type and first bytes. */
suspend fun detectKind(context: Context, uri: Uri): Kind = withContext(Dispatchers.IO) {
    val access = context.appContainer.fileAccess
    runCatching {
        val facts = access.facts(uri)
        FileTypeDetector.detect(facts.name, facts.mimeType, runCatching { access.readHeader(uri) }.getOrDefault(ByteArray(0))).kind
    }.getOrDefault(Kind.UNKNOWN)
}

/** "Choose a folder" launcher that adds the folder to the library. */
@Composable
fun rememberAddFolder(onAdded: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) scope.launch { runCatching { context.appContainer.library.addRoot(tree) }; onAdded() }
    }
    return { runCatching { launcher.launch(null) } }
}

/**
 * The files of one type (PDF, documents…). Files in the user's library folders are listed by the app itself, so
 * only that type shows, whatever picker the phone has. The system picker is still there, and what it returns is
 * checked too.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryScreen(category: FileCategory, onBack: () -> Unit, onOpen: (Long) -> Unit, onManageFolders: () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val roots by c.library.observeRoots().collectAsState(initial = null)
    val files by remember(category) { c.library.observeOfKinds(category.kinds) }.collectAsState(initial = emptyList())
    val progress by c.library.progress.collectAsState()
    var filter by remember { mutableStateOf("") }
    var wrongType by remember { mutableStateOf<Pair<Uri, Kind>?>(null) }
    val addFolder = rememberAddFolder()

    fun openUri(uri: Uri) = scope.launch {
        val id = runCatching { c.recents.addPicked(uri, hidden = c.settings.privateModeNow()) }.getOrNull()
        if (id != null) onOpen(id) else snackbar.showSnackbar(context.getString(R.string.error_open_failed))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val kind = detectKind(context, uri)
            // Some pickers show every file whatever was asked for: check what came back.
            if (category.matches(kind)) openUri(uri) else wrongType = uri to kind
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(category.label)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = onManageFolders) { Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.library_folders_title)) }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { runCatching { picker.launch(category.mimeTypes) } },
                icon = { Icon(Icons.Filled.FolderOpen, null) },
                text = { Text(stringResource(R.string.category_browse_phone)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (progress.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.library_scanning, progress.files),
                    style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            when {
                roots == null -> {}
                roots!!.isEmpty() -> NoFoldersCard(
                    message = stringResource(R.string.category_no_folders, stringResource(category.label)),
                    onAdd = addFolder,
                    onPicker = { runCatching { picker.launch(category.mimeTypes) } },
                )
                else -> {
                    OutlinedTextField(
                        value = filter, onValueChange = { filter = it }, singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        placeholder = { Text(stringResource(R.string.category_filter_hint)) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    val shown = files.filter { filter.isBlank() || it.name.contains(filter.trim(), ignoreCase = true) }
                    if (shown.isEmpty() && !progress.running) {
                        Text(
                            stringResource(if (filter.isBlank()) R.string.category_empty else R.string.recents_no_match),
                            modifier = Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                        items(shown, key = { it.id }) { f ->
                            LibraryFileRow(f) { scope.launch { onOpen(openLibraryFile(context, f.uri)) } }
                        }
                    }
                }
            }
        }
    }

    wrongType?.let { (uri, kind) ->
        AlertDialog(
            onDismissRequest = { wrongType = null },
            title = { Text(stringResource(R.string.category_wrong_type_title)) },
            text = { Text(stringResource(R.string.category_wrong_type, kindLabel(context, kind), stringResource(category.label))) },
            confirmButton = { TextButton(onClick = { wrongType = null; openUri(uri) }) { Text(stringResource(R.string.category_open_anyway)) } },
            dismissButton = {
                TextButton(onClick = { wrongType = null; runCatching { picker.launch(category.mimeTypes) } }) { Text(stringResource(R.string.category_pick_another)) }
            },
        )
    }
}

@Composable
fun LibraryFileRow(f: IndexedFile, selected: Boolean? = null, onLongClick: (() -> Unit)? = null, extra: String? = null, onClick: () -> Unit) {
    val context = LocalContext.current
    val where = f.folder.ifBlank { stringResource(R.string.library_top_folder) }
    FileRow(
        name = f.name,
        kind = kindFromName(f.kind),
        details = formatSize(context, f.size) + "  ·  " + formatDate(context, f.modified) + "  ·  " + where,
        onClick = onClick, selected = selected, onLongClick = onLongClick, extra = extra,
    )
}

/** Explains why folders are needed, with "Choose folders" and an alternative. */
@Composable
fun NoFoldersCard(message: String, onAdd: () -> Unit, onPicker: (() -> Unit)? = null) {
    Card(
        Modifier.fillMaxWidth().padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.CreateNewFolder, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(message, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.library_privacy_note), style = MaterialTheme.typography.bodySmall)
            Button(onClick = onAdd) { Icon(Icons.Filled.Add, null); Spacer(Modifier.padding(4.dp)); Text(stringResource(R.string.library_add_folder)) }
            if (onPicker != null) OutlinedButton(onClick = onPicker) { Text(stringResource(R.string.category_use_picker)) }
        }
    }
}

/** The folders AllFiles may read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryFoldersScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val roots by c.library.observeRoots().collectAsState(initial = emptyList())
    val count by c.library.observeCount().collectAsState(initial = 0)
    val total by c.library.observeTotalSize().collectAsState(initial = 0L)
    val progress by c.library.progress.collectAsState()
    var removing by remember { mutableStateOf<LibraryRoot?>(null) }
    val addFolder = rememberAddFolder()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.library_folders_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    IconButton(onClick = { com.allfiles.app.data.LibraryIndexWorker.runNow(context) }, enabled = !progress.running) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.library_rescan))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = addFolder, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.library_add_folder)) })
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.library_explain), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.library_privacy_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (roots.isNotEmpty()) Text(countLine(context, count, total), style = MaterialTheme.typography.labelLarge)
                    if (progress.running) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.library_scanning_words, progress.files, progress.read), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            items(roots, key = { it.uri }) { r ->
                AppListItem(
                    leadingContent = { Icon(Icons.Filled.Folder, null) },
                    headlineContent = { Text(r.name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) },
                    trailingContent = {
                        IconButton(onClick = { removing = r }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.library_remove_folder)) }
                    },
                )
            }
            if (roots.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(stringResource(R.string.library_none)) } }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    removing?.let { r ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.library_remove_folder)) },
            text = { Text(stringResource(R.string.library_remove_confirm, r.name)) },
            confirmButton = { TextButton(onClick = { removing = null; scope.launch { c.library.removeRoot(r) } }) { Text(stringResource(R.string.action_remove)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
