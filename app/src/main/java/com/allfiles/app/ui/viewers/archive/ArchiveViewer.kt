package com.allfiles.app.ui.viewers.archive

import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Edit
import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.allfiles.app.files.archive.ArchivePlan
import com.allfiles.app.files.archive.ArchiveReader
import com.allfiles.app.files.archive.ArchiveWriter
import com.allfiles.app.files.archive.PasswordNeededException
import com.allfiles.app.files.archive.PlanProblem
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.iconFor
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.viewers.office.CenteredMessage
import com.allfiles.app.ui.viewers.office.CenteredProgress
import com.allfiles.app.ui.viewers.office.ViewOnlyNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** Archives up to this size (all files, uncompressed) can be edited; the new ZIP is built in memory. */
const val MAX_ARCHIVE_EDIT_BYTES = 150L * 1024 * 1024

class ArchiveViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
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

    // ------------------------------------------------------------------ editing

    /** The archive with the user's changes while editing, else null. */
    var plan by mutableStateOf<ArchivePlan?>(null)
        private set
    private var history by mutableStateOf<List<ArchivePlan>>(emptyList())
    private val addedFiles = ArrayList<File>()

    /** Password-protected archives stay view-only: a rebuilt archive would lose its protection. */
    val isProtected: Boolean get() = password != null || items.any { it.encrypted }
    val tooLarge: Boolean get() = items.sumOf { it.size } > MAX_ARCHIVE_EDIT_BYTES

    override val canEdit: Boolean get() = !loading && errorRes == null && !needPassword && !isProtected && !tooLarge
    override val isEditing: Boolean get() = plan != null
    override val isDirty: Boolean get() = history.isNotEmpty()

    /** ZIP files are saved as ZIP; any other kind of archive is saved as a new .zip copy. */
    val savesAsZip: Boolean get() = file.type.extension in OVERWRITE_EXTENSIONS
    override val canOverwrite: Boolean get() = savesAsZip

    override fun copyTarget(name: String, mime: String?): Pair<String, String> {
        if (savesAsZip) return name to (mime ?: "application/zip")
        val base = name.replace(Regex("(?i)(\\.tar)?\\.[a-z0-9]{1,5}$"), "")
        return "$base.zip" to "application/zip"
    }

    // The AI chat can answer questions about the list of files (not about what is inside them).
    override val supportsAiChat: Boolean get() = !loading && errorRes == null && items.isNotEmpty()
    override suspend fun aiRead(): com.allfiles.app.ai.AiPayload {
        val list = plan?.entries?.map { it.asItem() } ?: items
        return withContext(Dispatchers.Default) {
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
            val files = list.filter { !it.isDirectory }
            val text = buildString {
                append("An archive with ${files.size} files, ${files.sumOf { it.size.coerceAtLeast(0) }} bytes unpacked. Only the list is known, not the files' content.\n")
                append("path | bytes | changed on\n")
                list.forEach { i ->
                    append(i.path).append(if (i.isDirectory) "/ (folder)" else " | ${i.size}")
                    if (i.modified > 0) append(" | ").append(day.format(java.util.Date(i.modified)))
                    append('\n')
                }
            }
            com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TEXT, text = text)
        }
    }

    override fun startEditing() {
        if (!canEdit) return
        plan = ArchivePlan.of(items)
        history = emptyList()
        selected = emptySet()
    }

    override fun discardChanges() {
        plan = null
        openText = null
        history = emptyList()
        dropAddedFiles()
    }

    private fun change(new: ArchivePlan?) {
        val old = plan ?: return
        if (new == null || new === old) return
        history = (history + old).takeLast(30)
        plan = new
    }

    fun undo() {
        val last = history.lastOrNull() ?: return
        plan = last
        history = history.dropLast(1)
    }

    fun delete(path: String) = change(plan?.delete(path))

    /** Returns a problem to show, or null when done. */
    fun rename(path: String, name: String): Int? {
        val r = plan?.rename(path, name) ?: return null
        r.plan?.let(::change)
        return problemText(r.problem)
    }

    fun newFolder(name: String): Int? {
        val r = plan?.newFolder(dir, name) ?: return null
        r.plan?.let(::change)
        return problemText(r.problem)
    }

    /** Copies the picked files into our cache and adds them to the current folder. */
    fun addFiles(uris: List<Uri>, onMessage: (Int) -> Unit) {
        if (uris.isEmpty()) return
        busy = 0
        viewModelScope.launch {
            try {
                for (uri in uris) {
                    val name = withContext(Dispatchers.IO) { displayName(uri) } ?: "file"
                    val local = File(getApplication<Application>().cacheDir, "zipadd-${System.nanoTime()}")
                    addedFiles.add(local)
                    withContext(Dispatchers.IO) {
                        getApplication<Application>().appContainer.fileAccess.copyToFile(uri, local, MAX_ARCHIVE_EDIT_BYTES)
                    }
                    val r = plan?.addFile(dir, name, local, MAX_ARCHIVE_EDIT_BYTES) ?: break
                    if (r.problem != null) { onMessage(problemText(r.problem)!!); break }
                    change(r.plan)
                }
            } catch (e: com.allfiles.app.files.FileTooLargeException) {
                onMessage(R.string.archive_too_large_to_edit)
            } catch (e: Throwable) {
                onMessage(R.string.archive_add_failed)
            } finally {
                busy = null
            }
        }
    }

    /** Puts the file at [uri] in place of the one at [path], under the same name. */
    fun replaceFile(path: String, uri: Uri, onMessage: (Int) -> Unit) = replaceWith(path, onMessage) { local ->
        getApplication<Application>().appContainer.fileAccess.copyToFile(uri, local, MAX_ARCHIVE_EDIT_BYTES)
    }

    private fun replaceWith(path: String, onMessage: (Int) -> Unit, fill: (File) -> Unit) {
        busy = 0
        viewModelScope.launch {
            try {
                val local = File(getApplication<Application>().cacheDir, "zipadd-${System.nanoTime()}")
                addedFiles.add(local)
                withContext(Dispatchers.IO) { fill(local) }
                val r = plan?.replace(path, local, MAX_ARCHIVE_EDIT_BYTES) ?: return@launch
                r.plan?.let(::change)
                problemText(r.problem)?.let(onMessage)
            } catch (e: com.allfiles.app.files.FileTooLargeException) {
                onMessage(R.string.archive_too_large_to_edit)
            } catch (e: Throwable) {
                onMessage(R.string.archive_add_failed)
            } finally {
                busy = null
            }
        }
    }

    /** A text file from inside the archive, open for editing. */
    class OpenText(val path: String, val text: com.allfiles.app.files.DecodedText)
    var openText by mutableStateOf<OpenText?>(null)

    fun canEditText(item: ArchiveItem): Boolean = !item.isDirectory && item.size <= MAX_ENTRY_TEXT &&
        com.allfiles.app.files.FileTypeDetector.byExtension(item.name.substringAfterLast('.', "").lowercase()).let { it != null && (it.isSvg || it.kind.group == com.allfiles.app.files.Group.TEXT || it.kind.group == com.allfiles.app.files.Group.TABLE) }

    fun editText(item: ArchiveItem, onMessage: (Int) -> Unit) {
        val entry = plan?.entries?.firstOrNull { it.path == item.path } ?: return
        busy = 0
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    entry.added?.readBytes() ?: ByteArrayOutputStream().also { out ->
                        ArchiveReader.extract(::openFd, password, { it == entry.original }, all = false, sink = { out })
                    }.toByteArray()
                }
                openText = OpenText(item.path, com.allfiles.app.files.TextCodec.decode(bytes))
            } catch (e: Throwable) {
                onMessage(R.string.error_archive_extract)
            } finally {
                busy = null
            }
        }
    }

    /** Puts the edited text into the archive, in the file's own encoding. Returns a problem, or null. */
    fun saveText(text: String, onMessage: (Int) -> Unit): Int? {
        val o = openText ?: return null
        if (!com.allfiles.app.files.TextCodec.canEncode(text, o.text.charset)) return R.string.error_encoding_lossy
        openText = null
        if (text != o.text.text) replaceWith(o.path, onMessage) { it.writeBytes(com.allfiles.app.files.TextCodec.encode(text, o.text)) }
        return null
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun problemText(p: PlanProblem?): Int? = when (p) {
        null -> null
        PlanProblem.NAME_TAKEN -> R.string.archive_name_taken
        PlanProblem.BAD_NAME -> R.string.archive_bad_name
        PlanProblem.TOO_LARGE -> R.string.archive_too_large_to_edit
    }

    override suspend fun serialize(): ByteArray {
        val p = plan ?: throw IllegalStateException("not editing")
        return withContext(Dispatchers.IO) {
            val out = ByteArrayOutputStream()
            ArchiveWriter.writeZip(p, out) { want, sink ->
                ArchiveReader.extract(::openFd, password, { it in want }, all = true, sink = sink)
            }
            out.toByteArray()
        }
    }

    /** Reads the new ZIP back: every file must be there, with the size it should have. */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.IO) {
        val p = plan ?: return@withContext R.string.error_save_failed
        val got = runCatching { ArchiveWriter.zipFiles(bytes.inputStream()) }.getOrNull() ?: return@withContext R.string.error_save_check_format
        val expected = p.entries.filter { !it.isDirectory }
        val ok = got.size == expected.size && expected.all { e ->
            val size = got[e.path] ?: return@all false
            e.size <= 0 || size == e.size
        }
        if (ok) null else R.string.error_save_check_format
    }

    override fun markSaved() {
        // The archive on disk changed: read it again (the added files are inside it now).
        plan = null
        history = emptyList()
        dropAddedFiles()
        localCopy?.delete()
        localCopy = null
        dir = ""
        load()
    }

    private fun dropAddedFiles() {
        addedFiles.forEach { it.delete() }
        addedFiles.clear()
    }

    /** What the list shows: the edited plan while editing, else the archive as it is. */
    fun children(): List<ArchiveItem> {
        val p = plan
        val list = if (p != null) p.children(dir).map { it.asItem() } else items.filter { it.parent == dir }
        return list.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
    }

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
        dropAddedFiles()
    }

    companion object {
        private const val MAX_ENTRY_TEXT = 1L * 1024 * 1024
        val OVERWRITE_EXTENSIONS = setOf("zip", "cbz")
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { ArchiveViewModel(app, file) } }
    }
}

@Composable
fun ArchiveViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onOpenFile: (Long) -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: ArchiveViewModel = viewModel(key = "zip-${file.recent.id}", factory = ArchiveViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) vm.extractTo(tree, onMessage)
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        vm.addFiles(uris, onMessage)
    }
    val editing = vm.plan != null
    var replacing by remember { mutableStateOf<String?>(null) }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val path = replacing
        if (uri != null && path != null) vm.replaceFile(path, uri, onMessage)
    }
    vm.openText?.let { o -> EntryTextDialog(o, onCancel = { vm.openText = null }, onSave = { vm.saveText(it, onMessage) }) }
    var renaming by remember { mutableStateOf<ArchiveItem?>(null) }
    var deleting by remember { mutableStateOf<ArchiveItem?>(null) }
    var newFolder by remember { mutableStateOf(false) }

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
            if (editing) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ViewOnlyNote(if (vm.savesAsZip) R.string.archive_edit_note else R.string.archive_edit_copy_note)
                }
            } else if (vm.isProtected || vm.tooLarge) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    ViewOnlyNote(if (vm.isProtected) R.string.archive_protected_view_only else R.string.archive_too_large_to_edit)
                }
            }
            if (vm.dir.isNotEmpty()) {
                ListItem(
                    headlineContent = { Text("/" + vm.dir, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) },
                    modifier = Modifier.clickable { vm.dir = if ('/' in vm.dir) vm.dir.substringBeforeLast('/') else "" },
                )
                HorizontalDivider()
            }
            val children = vm.children()
            LazyColumn(Modifier.weight(1f)) {
                if (editing && children.isEmpty()) {
                    item { Text(stringResource(R.string.archive_folder_empty), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium) }
                }
                items(children, key = { it.path }) { item ->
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
                                if (editing) {
                                    var menu by remember { mutableStateOf(false) }
                                    Box {
                                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.action_more)) }
                                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                            if (vm.canEditText(item)) DropdownMenuItem(
                                                text = { Text(stringResource(R.string.archive_edit_text)) },
                                                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                                onClick = { menu = false; vm.editText(item, onMessage) },
                                            )
                                            if (!item.isDirectory) DropdownMenuItem(
                                                text = { Text(stringResource(R.string.archive_replace)) },
                                                leadingIcon = { Icon(Icons.Filled.SwapHoriz, null) },
                                                onClick = { menu = false; replacing = item.path; pickReplacement.launch("*/*") },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.archive_rename)) },
                                                leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null) },
                                                onClick = { menu = false; renaming = item },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.action_delete)) },
                                                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                                onClick = { menu = false; deleting = item },
                                            )
                                        }
                                    }
                                } else {
                                    Checkbox(checked = item.path in vm.selected, onCheckedChange = { vm.toggle(item.path) })
                                }
                            }
                        },
                        modifier = Modifier.clickable(enabled = vm.busy == null) {
                            when {
                                item.isDirectory -> vm.dir = item.path
                                !editing -> vm.openEntry(item, onOpenFile, onMessage)
                                vm.canEditText(item) -> vm.editText(item, onMessage)
                            }
                        },
                    )
                }
            }
            HorizontalDivider()
            if (editing) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = vm::undo, enabled = vm.isDirty && vm.busy == null) {
                        Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.action_undo))
                    }
                    TextButton(onClick = { pickFiles.launch("*/*") }, enabled = vm.busy == null, modifier = Modifier.weight(1f)) {
                        Icon(Icons.AutoMirrored.Filled.NoteAdd, null)
                        Text(" " + stringResource(R.string.archive_add_files), maxLines = 1)
                    }
                    TextButton(onClick = { newFolder = true }, enabled = vm.busy == null, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Filled.CreateNewFolder, null)
                        Text(" " + stringResource(R.string.archive_new_folder), maxLines = 1)
                    }
                }
            } else {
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

    renaming?.let { item ->
        NameDialog(
            title = R.string.archive_rename,
            initial = item.name,
            onCancel = { renaming = null },
            onOk = { name -> vm.rename(item.path, name).also { if (it == null) renaming = null } },
        )
    }
    if (newFolder) {
        NameDialog(
            title = R.string.archive_new_folder,
            initial = "",
            onCancel = { newFolder = false },
            onOk = { name -> vm.newFolder(name).also { if (it == null) newFolder = false } },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(stringResource(if (item.isDirectory) R.string.archive_delete_folder_confirm else R.string.archive_delete_confirm, item.name)) },
            confirmButton = { TextButton(onClick = { vm.delete(item.path); deleting = null }) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Edits a text file of the archive on the whole screen. */
@Composable
private fun EntryTextDialog(open: ArchiveViewModel.OpenText, onCancel: () -> Unit, onSave: (String) -> Int?) {
    var text by remember(open) { mutableStateOf(open.text.text) }
    var problem by remember(open) { mutableStateOf<Int?>(null) }
    var leaving by remember(open) { mutableStateOf(false) }
    val close = { if (text == open.text.text) onCancel() else leaving = true }
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(12.dp)) {
                Text(open.path.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content), maxLines = 1, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = text, onValueChange = { text = it; problem = null },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp),
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(onClick = { problem = onSave(text) }) { Text(stringResource(R.string.action_ok)) }
                }
            }
        }
    }
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false },
        text = { Text(stringResource(R.string.archive_drop_text)) },
        confirmButton = { TextButton(onClick = { leaving = false; onCancel() }) { Text(stringResource(R.string.action_discard)) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Asks for a file or folder name; [onOk] returns a problem to show, or null when it was accepted. */
@Composable
private fun NameDialog(title: Int, initial: String, onCancel: () -> Unit, onOk: (String) -> Int?) {
    var text by remember { mutableStateOf(initial) }
    var problem by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text, onValueChange = { text = it; problem = null }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    modifier = Modifier.fillMaxWidth(),
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
            }
        },
        confirmButton = { TextButton(onClick = { problem = onOk(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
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
