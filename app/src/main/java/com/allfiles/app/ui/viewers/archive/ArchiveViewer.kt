package com.allfiles.app.ui.viewers.archive

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.RecentsRepository
import com.allfiles.app.files.archive.ArchiveItem
import com.allfiles.app.files.archive.ArchiveReader
import com.allfiles.app.files.archive.PasswordNeededException
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.iconFor
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.viewers.office.CenteredMessage
import com.allfiles.app.ui.viewers.office.CenteredProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class ArchiveViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app) {
    private val resolver = app.contentResolver
    private val recents = app.appContainer.recents

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var items by mutableStateOf<List<ArchiveItem>>(emptyList())
        private set
    var needPassword by mutableStateOf(false)
        private set
    var wrongPassword by mutableStateOf(false)
        private set
    var dir by mutableStateOf("")
    var selected by mutableStateOf<Set<String>>(emptySet())
    var busy by mutableStateOf<Long?>(null) // bytes written while extracting, null when idle

    private var password: String? = null

    /** A copy in our cache, used when the original can't be read twice or seeked (some providers stream). */
    private var localCopy: File? = null

    init { load() }

    private fun openFd(): ParcelFileDescriptor {
        localCopy?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
        return resolver.openFileDescriptor(file.readUri, "r") ?: throw java.io.FileNotFoundException()
    }

    private fun load() {
        loading = true
        viewModelScope.launch {
            try {
                items = withContext(Dispatchers.IO) {
                    try {
                        ArchiveReader.list(::openFd, password)
                    } catch (e: PasswordNeededException) {
                        throw e
                    } catch (e: Exception) {
                        if (localCopy != null) throw e
                        // Retry from a local copy (non-seekable sources).
                        val copy = File(getApplication<Application>().cacheDir, "archive-${System.nanoTime()}")
                        getApplication<Application>().appContainer.fileAccess.copyToFile(file.readUri, copy, RecentsRepository.MAX_TOTAL_COPY_BYTES)
                        localCopy = copy
                        ArchiveReader.list(::openFd, password)
                    }
                }
                needPassword = false
                errorRes = if (items.isEmpty()) R.string.archive_empty else null
            } catch (e: PasswordNeededException) {
                needPassword = true
                wrongPassword = e.wrong
            } catch (e: Throwable) {
                errorRes = R.string.error_archive_open
            } finally {
                loading = false
            }
        }
    }

    fun cancelPassword() {
        needPassword = false
        errorRes = R.string.archive_password_needed
    }

    fun submitPassword(p: String) {
        password = p
        needPassword = false
        load()
    }

    fun children(): List<ArchiveItem> = items.filter { it.parent == dir }
        .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))

    fun toggle(path: String) {
        selected = if (path in selected) selected - path else selected + path
    }

    private fun wanted(paths: Set<String>): (String) -> Boolean =
        if (paths.isEmpty()) { _ -> true } else { p -> paths.any { p == it || p.startsWith("$it/") } }

    /** Extracts one file to our storage and returns its Recents id so it can be opened. */
    fun openEntry(item: ArchiveItem, onOpen: (Long) -> Unit, onMessage: (Int) -> Unit) {
        if (item.size > RecentsRepository.MAX_COPY_BYTES) { onMessage(R.string.archive_entry_too_large); return }
        busy = 0
        viewModelScope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    val folder = File(getApplication<Application>().filesDir, "copies/archive-${System.currentTimeMillis()}").apply { mkdirs() }
                    val out = File(folder, item.name)
                    ArchiveReader.extract(::openFd, password, { it == item.path }, all = false, sink = { FileOutputStream(out) }) { busy = it }
                    out
                }
                onOpen(recents.addOwnFile(target))
            } catch (e: PasswordNeededException) {
                needPassword = true
                wrongPassword = e.wrong
            } catch (e: Throwable) {
                onMessage(R.string.error_archive_extract)
            } finally {
                busy = null
            }
        }
    }

    /** Extracts the selected entries (or everything) into a folder the user picked. */
    fun extractTo(tree: Uri, onMessage: (Int) -> Unit) {
        val root = DocumentFile.fromTreeUri(getApplication(), tree) ?: run { onMessage(R.string.error_archive_extract); return }
        val want = wanted(selected)
        busy = 0
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val dirs = HashMap<String, DocumentFile>()
                    fun folder(path: String): DocumentFile {
                        if (path.isEmpty()) return root
                        dirs[path]?.let { return it }
                        val parent = folder(if ('/' in path) path.substringBeforeLast('/') else "")
                        val name = path.substringAfterLast('/')
                        val d = parent.findFile(name)?.takeIf { it.isDirectory } ?: parent.createDirectory(name)
                            ?: throw java.io.IOException("can't create folder")
                        dirs[path] = d
                        return d
                    }
                    ArchiveReader.extract(::openFd, password, want, all = true, sink = { path ->
                        val parent = folder(if ('/' in path) path.substringBeforeLast('/') else "")
                        val name = path.substringAfterLast('/')
                        val doc = parent.createFile("application/octet-stream", name) ?: return@extract null
                        resolver.openOutputStream(doc.uri, "w")
                    }) { busy = it }
                }
                selected = emptySet()
                onMessage(R.string.archive_extracted)
            } catch (e: PasswordNeededException) {
                needPassword = true
                wrongPassword = e.wrong
            } catch (e: Throwable) {
                onMessage(R.string.error_archive_extract)
            } finally {
                busy = null
            }
        }
    }

    override fun onCleared() {
        localCopy?.delete()
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { ArchiveViewModel(app, file) } }
    }
}

@Composable
fun ArchiveViewer(file: OpenedFile, onOpenFile: (Long) -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: ArchiveViewModel = viewModel(key = "zip-${file.recent.id}", factory = ArchiveViewModel.factory(app, file))
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) vm.extractTo(tree, onMessage)
    }

    BackHandler(enabled = vm.dir.isNotEmpty()) {
        vm.dir = if ('/' in vm.dir) vm.dir.substringBeforeLast('/') else ""
    }

    when {
        vm.loading -> CenteredProgress()
        vm.needPassword -> PasswordDialog(vm.wrongPassword, onCancel = vm::cancelPassword, onOk = vm::submitPassword)
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        else -> Column(Modifier.fillMaxSize()) {
            if (vm.busy != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    stringResource(R.string.archive_working, formatSize(context, vm.busy!!)),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            if (vm.dir.isNotEmpty()) {
                ListItem(
                    headlineContent = { Text("/" + vm.dir, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                    modifier = Modifier.clickable { vm.dir = if ('/' in vm.dir) vm.dir.substringBeforeLast('/') else "" },
                )
                HorizontalDivider()
            }
            LazyColumn(Modifier.weight(1f)) {
                items(vm.children(), key = { it.path }) { item ->
                    ListItem(
                        headlineContent = {
                            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
                        },
                        supportingContent = if (item.isDirectory) null else {
                            { Text(formatSize(context, item.size)) }
                        },
                        leadingContent = {
                            Icon(if (item.isDirectory) Icons.Filled.Folder else iconFor(kindFromName(item.name)), null)
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (item.encrypted) Icon(Icons.Filled.Lock, stringResource(R.string.archive_encrypted))
                                Checkbox(checked = item.path in vm.selected, onCheckedChange = { vm.toggle(item.path) })
                            }
                        },
                        modifier = Modifier.clickable(enabled = vm.busy == null) {
                            if (item.isDirectory) vm.dir = item.path else vm.openEntry(item, onOpenFile, onMessage)
                        },
                    )
                }
            }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (vm.selected.isNotEmpty()) {
                    Button(onClick = { pickFolder.launch(null) }, enabled = vm.busy == null, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Unarchive, null)
                        Text(" " + stringResource(R.string.archive_extract_selected, vm.selected.size))
                    }
                    OutlinedButton(onClick = { vm.selected = emptySet() }) { Text(stringResource(R.string.action_cancel)) }
                } else {
                    Button(onClick = { pickFolder.launch(null) }, enabled = vm.busy == null, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.Unarchive, null)
                        Text(" " + stringResource(R.string.archive_extract_all))
                    }
                }
            }
        }
    }
}

@Composable
private fun PasswordDialog(wrong: Boolean, onCancel: () -> Unit, onOk: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.archive_password_title)) },
        text = {
            Column {
                Text(stringResource(if (wrong) R.string.archive_password_wrong else R.string.archive_password_body))
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onOk(text) }, enabled = text.isNotEmpty()) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}
