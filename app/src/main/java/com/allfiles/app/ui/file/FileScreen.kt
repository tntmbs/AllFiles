package com.allfiles.app.ui.file

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.runtime.LaunchedEffect
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.FileActions
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.KindTile
import com.allfiles.app.ui.common.colorFor
import com.allfiles.app.ui.common.kindLabel
import com.allfiles.app.ui.viewers.CantOpenScreen
import com.allfiles.app.ui.viewers.HexViewer
import com.allfiles.app.ui.viewers.csv.CsvViewer
import com.allfiles.app.ui.viewers.archive.ArchiveViewer
import com.allfiles.app.ui.viewers.db.DatabaseViewer
import com.allfiles.app.ui.viewers.image.ImageViewer
import com.allfiles.app.ui.viewers.media.MediaViewer
import com.allfiles.app.ui.viewers.misc.CalendarViewer
import com.allfiles.app.ui.viewers.misc.ContactsViewer
import com.allfiles.app.ui.viewers.misc.EpubViewer
import com.allfiles.app.ui.viewers.misc.FontViewer
import com.allfiles.app.ui.viewers.office.DocViewer
import com.allfiles.app.ui.viewers.office.SheetViewer
import com.allfiles.app.ui.viewers.office.SlidesViewer
import com.allfiles.app.ui.viewers.pdf.PdfViewer
import com.allfiles.app.ui.viewers.text.TextViewer
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileScreen(
    recentId: Long,
    mode: OpenMode,
    onBack: () -> Unit,
    onOpenAs: (OpenMode) -> Unit,
    onOpenFile: (Long) -> Unit = {},
    onSignIn: () -> Unit = {},
    onConvert: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: FileViewModel = viewModel(key = "file-$recentId-$mode", factory = FileViewModel.factory(app, recentId, mode))
    val state by vm.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var host by remember { mutableStateOf<DocumentHost?>(null) }
    var menu by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // Bytes waiting to be written by "Save as copy" (null = copy the unchanged original).
    var pendingCopyBytes by remember { mutableStateOf<ByteArray?>(null) }

    val file = (state as? FileState.Ready)?.file
    val h = host
    val editing = h?.isEditing == true
    val dirty = h?.isDirty == true

    val ai = rememberAiChatGate(recentId, scope, snackbar, onSignIn)
    val chat = remember(recentId) { ChatSessions.get(context, recentId) }

    fun message(res: Int) = scope.launch { snackbar.showSnackbar(context.getString(res)) }

    // Locked files: the lock can be changed here, and the AI asks first before reading one.
    val organize = context.appContainer.organize
    val locked by remember(file?.recent?.uri) { file?.recent?.uri?.let { organize.observeIsLocked(it) } ?: kotlinx.coroutines.flow.flowOf(0) }
        .collectAsState(initial = 0)
    var confirmAiLocked by remember { mutableStateOf(false) }
    var aiLockedOk by remember { mutableStateOf(false) }
    // Password on PDF / ZIP: null = unknown / not possible.
    var isProtected by remember(file?.readUri) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(file?.readUri) { if (file != null) isProtected = ProtectActions.isProtected(context, file) }
    var passwordAdd by remember { mutableStateOf<Boolean?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var passwordBusy by remember { mutableStateOf(false) }

    val createDocument = rememberLauncherForActivityResult(
        CreateDocumentAs(),
    ) { target ->
        val bytes = pendingCopyBytes
        pendingCopyBytes = null
        if (target != null) scope.launch { message(vm.saveAsCopy(target, bytes)) }
    }

    fun saveAsCopy() {
        val f = file ?: return
        scope.launch {
            pendingCopyBytes = if (editing && dirty) runCatching { h.serialize() }.getOrNull() else null
            if (editing && dirty) {
                val bytes = pendingCopyBytes
                val problem = if (bytes == null) R.string.error_save_failed else h!!.verify(bytes)
                if (problem != null) { pendingCopyBytes = null; message(problem); return@launch }
            }
            val target = if (editing && dirty && h != null) h.copyTarget(f.facts.name, f.facts.mimeType)
                else f.facts.name to (f.facts.mimeType ?: "application/octet-stream")
            createDocument.launch(target)
        }
    }

    fun save(thenLeave: Boolean = false) {
        val current = host ?: return
        if (saving) return
        saving = true
        scope.launch {
            val bytes = runCatching { current.serialize() }.getOrNull()
            val problem = if (bytes == null) R.string.error_save_failed else runCatching { current.verify(bytes) }.getOrElse { R.string.error_save_failed }
            val result = problem ?: vm.save(bytes!!)
            saving = false
            if (result == R.string.saved || result == R.string.saved_copy_only) {
                current.markSaved()
                if (thenLeave) onBack() else message(result)
            } else {
                message(result)
            }
        }
    }

    BackHandler(enabled = editing) {
        if (dirty) confirmLeave = true else h?.discardChanges()
    }
    // Registered after the editor's handler, so Back closes the chat first.
    BackHandler(enabled = ai.chatOpen) { ai.chatOpen = false }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    BackButton {
                        when {
                            editing && dirty -> confirmLeave = true
                            editing -> h.discardChanges()
                            else -> onBack()
                        }
                    }
                },
                title = {
                    // The file name gets the full width; the coloured type icon sits small next to the type name.
                    Column {
                        Text(
                            file?.facts?.name ?: "",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                        )
                        if (file != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                KindTile(file.type.kind, size = 18.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    kindLabel(context, file.type.kind),
                                    maxLines = 1,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colorFor(file.type.kind),
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (file != null) {
                        if (h?.supportsAiChat == true) {
                            if (locked > 0 && !aiLockedOk && !ai.chatOpen) {
                                IconButton(onClick = { confirmAiLocked = true }, enabled = !saving) {
                                    Icon(Icons.Filled.AutoAwesome, contentDescription = stringResource(R.string.ai_chat_title))
                                }
                            } else AiButton(ai, enabled = !saving, busy = chat.streaming)
                        }
                        if (editing) {
                            EditActions(
                                saveMode = if (h.canOverwrite) file.saveMode else SaveMode.NONE,
                                enabled = !saving,
                                onSave = { save() },
                                onSaveAsCopy = { saveAsCopy() },
                            )
                        } else {
                            IconButton(onClick = {
                                if (!FileActions.share(context, file.readUri, file.facts.mimeType, file.facts.name)) message(R.string.error_no_app)
                            }) { Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.action_share)) }
                            if (canPrint(file, h)) {
                                IconButton(onClick = { print(context, file, h) { message(it) } }) {
                                    Icon(Icons.Filled.Print, contentDescription = stringResource(R.string.action_print))
                                }
                            }
                            if ((file.type.canEdit || file.viewer == Viewer.HEX) && h?.canEdit == true) {
                                IconButton(onClick = { h.startEditing() }) {
                                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (!editing) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.action_save_to_device)) }, onClick = { menu = false; saveAsCopy() })
                                }
                                if (!editing && com.allfiles.app.files.convert.Converter.targets(file.type.kind, file.type.extension).isNotEmpty()) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.action_convert)) }, onClick = { menu = false; onConvert() })
                                }
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_open_with)) }, onClick = {
                                    menu = false
                                    if (!FileActions.openWith(context, file.readUri, file.facts.mimeType)) message(R.string.error_no_app)
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_file_info)) }, onClick = { menu = false; showInfo = true })
                                if (!editing && isProtected != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (isProtected == true) R.string.password_remove else R.string.password_add)) },
                                        onClick = { menu = false; passwordError = null; passwordAdd = isProtected != true },
                                    )
                                }
                                if (!editing && file.recent.source == com.allfiles.app.data.RecentSource.PICKED && !file.recent.hidden) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (locked > 0) R.string.unlock_action else R.string.lock_action)) },
                                        onClick = {
                                            menu = false
                                            val uri = file.recent.uri
                                            scope.launch {
                                                if (locked > 0) { organize.unlock(uri); message(R.string.unlock_done) }
                                                else if (!com.allfiles.app.ui.common.AppLock.available(context)) message(R.string.lock_no_screen_lock)
                                                else {
                                                    organize.lock(com.allfiles.app.data.LockedFile(uri, System.currentTimeMillis()))
                                                    com.allfiles.app.ui.organize.LockSession.unlock(uri) // stays open until the app is left
                                                    message(R.string.lock_done)
                                                }
                                            }
                                        },
                                    )
                                }
                                if (!editing && file.viewer != Viewer.HEX) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.action_open_hex)) }, onClick = { menu = false; onOpenAs(OpenMode.HEX) })
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            // Tablets: the chat sits beside the file. Phones: it slides over the file from the end side
            // (right in English, left in Hebrew).
            val wide = maxWidth >= 720.dp
            val showChat = ai.chatOpen && file != null && h?.supportsAiChat == true
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (val s = state) {
                        FileState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        is FileState.Failed -> ErrorBox(stringResource(s.messageRes), onRetry = { vm.load() })
                        is FileState.Ready -> {
                            val f = s.file
                            when (f.viewer) {
                                Viewer.TEXT -> TextViewer(f, forcedText = mode == OpenMode.TEXT, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.TABLE -> CsvViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.HEX -> HexViewer(f, onHost = { host = it })
                                Viewer.PDF -> PdfViewer(f, onHost = { host = it })
                                Viewer.DOCUMENT -> DocViewer(f, onHost = { host = it })
                                Viewer.SHEET -> SheetViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.SLIDES -> SlidesViewer(f, onHost = { host = it })
                                Viewer.IMAGE -> ImageViewer(f, onHost = { host = it })
                                Viewer.MEDIA -> MediaViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.ARCHIVE -> ArchiveViewer(f, onHost = { host = it }, onOpenFile = onOpenFile, onMessage = { message(it) })
                                Viewer.DATABASE -> DatabaseViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.EPUB -> EpubViewer(f, onHost = { host = it })
                                Viewer.CONTACTS -> ContactsViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.CALENDAR -> CalendarViewer(f, onHost = { host = it }, onMessage = { message(it) })
                                Viewer.FONT -> FontViewer(f)
                                Viewer.CANT_OPEN, Viewer.COMING_SOON -> CantOpenScreen(
                                    file = f,
                                    onOpenWith = { if (!FileActions.openWith(context, f.readUri, f.facts.mimeType)) message(R.string.error_no_app) },
                                    onShare = { if (!FileActions.share(context, f.readUri, f.facts.mimeType, f.facts.name)) message(R.string.error_no_app) },
                                    onOpenAsText = { onOpenAs(OpenMode.TEXT) },
                                    onOpenHex = { onOpenAs(OpenMode.HEX) },
                                )
                            }
                        }
                    }
                }
                if (showChat && wide) {
                    VerticalDivider()
                    AiChatPanel(chat, h, file!!.facts.name, onClose = { ai.chatOpen = false }, onMessage = { message(it) }, modifier = Modifier.width(400.dp).fillMaxHeight())
                }
            }
            if (!wide) {
                AnimatedVisibility(visible = showChat, enter = fadeIn(), exit = fadeOut()) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)).clickable(interactionSource = null, indication = null) { ai.chatOpen = false })
                }
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                AnimatedVisibility(
                    visible = showChat,
                    enter = slideInHorizontally { if (rtl) -it else it },
                    exit = slideOutHorizontally { if (rtl) -it else it },
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    if (file != null) {
                        AiChatPanel(chat, h, file.facts.name, onClose = { ai.chatOpen = false }, onMessage = { message(it) }, modifier = Modifier.fillMaxHeight().width(minOf(maxWidth * 0.94f, 440.dp)))
                    }
                }
            }
        }
    }
    if (confirmAiLocked) {
        AlertDialog(
            onDismissRequest = { confirmAiLocked = false },
            title = { Text(stringResource(R.string.ai_locked_title)) },
            text = { Text(stringResource(R.string.ai_locked_text)) },
            confirmButton = { TextButton(onClick = { confirmAiLocked = false; aiLockedOk = true; ai.onButton() }) { Text(stringResource(R.string.action_continue)) } },
            dismissButton = { TextButton(onClick = { confirmAiLocked = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    passwordAdd?.let { add ->
        val f = file
        com.allfiles.app.ui.organize.PasswordDialog(
            title = stringResource(if (add) R.string.password_add else R.string.password_remove),
            message = stringResource(if (add) R.string.password_add_explain else R.string.password_remove_explain),
            confirmTwice = add,
            error = passwordError,
            onDismiss = { if (!passwordBusy) passwordAdd = null },
        ) { pw ->
            if (f == null || passwordBusy) return@PasswordDialog
            passwordBusy = true
            scope.launch {
                val result = runCatching { ProtectActions.apply(context, f, add, pw) }
                passwordBusy = false
                result.onSuccess { bytes ->
                    passwordAdd = null
                    pendingCopyBytes = bytes
                    runCatching { createDocument.launch(f.facts.name to (f.facts.mimeType ?: "application/octet-stream")) }
                    message(R.string.password_pick_place)
                }.onFailure { e ->
                    passwordError = context.getString(if (e is com.allfiles.app.files.WrongPasswordException) R.string.password_wrong else R.string.password_failed)
                }
            }
        }
    }


    AiDialogs(ai)
    if (showInfo && file != null) {
        FileInfoDialog(file) { showInfo = false }
    }
    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.unsaved_title)) },
            text = { Text(stringResource(R.string.unsaved_message)) },
            confirmButton = {
                if (file != null && file.saveMode != SaveMode.NONE && h?.canOverwrite != false) {
                    TextButton(onClick = { confirmLeave = false; save() }) { Text(stringResource(R.string.action_save)) }
                } else {
                    TextButton(onClick = { confirmLeave = false; saveAsCopy() }) { Text(stringResource(R.string.action_save_as_copy)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false; h?.discardChanges(); chat.forgetUndo() }) { Text(stringResource(R.string.action_discard)) }
            },
        )
    }
}

/** Save actions in edit mode. When only our own copy can be saved, "Save as copy" is the main action. */
@Composable
private fun EditActions(saveMode: SaveMode, enabled: Boolean, onSave: () -> Unit, onSaveAsCopy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    when (saveMode) {
        SaveMode.ORIGINAL, SaveMode.ORIGINAL_AND_COPY -> {
            TextButton(onClick = onSave, enabled = enabled) { Text(stringResource(R.string.action_save)) }
            Box {
                IconButton(onClick = { menu = true }, enabled = enabled) {
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.action_more_save_options))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_save_as_copy)) }, onClick = { menu = false; onSaveAsCopy() })
                }
            }
        }
        SaveMode.COPY_ONLY -> {
            TextButton(onClick = onSaveAsCopy, enabled = enabled) { Text(stringResource(R.string.action_save_as_copy)) }
            Box {
                IconButton(onClick = { menu = true }, enabled = enabled) {
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.action_more_save_options))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_save_allfiles_copy)) }, onClick = { menu = false; onSave() })
                }
            }
        }
        SaveMode.NONE -> TextButton(onClick = onSaveAsCopy, enabled = enabled) { Text(stringResource(R.string.action_save_as_copy)) }
    }
}

private fun canPrint(file: OpenedFile, host: DocumentHost?): Boolean {
    if (!file.type.canPrint) return false
    return when (file.type.kind) {
        Kind.PDF -> true
        Kind.IMAGE -> file.type.extension != "svg"
        else -> host?.canPrintHtml == true
    }
}

private fun print(context: android.content.Context, file: OpenedFile, host: DocumentHost?, onError: (Int) -> Unit) {
    try {
        when (file.type.kind) {
            Kind.PDF -> FileActions.printPdf(context, file.readUri, file.facts.name)
            Kind.IMAGE -> if (!FileActions.printImage(context, file.readUri, file.facts.name)) onError(R.string.error_print_failed)
            else -> {
                val html = host?.printHtml()
                if (html == null) onError(R.string.error_print_failed) else FileActions.printHtml(context, html, file.facts.name)
            }
        }
    } catch (e: Exception) {
        onError(R.string.error_print_failed)
    }
}

@Composable
private fun ErrorBox(text: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.ErrorOutline, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
    }
}

@Composable
private fun FileInfoDialog(file: OpenedFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val access = context.appContainer.fileAccess
    val ext = file.type.extension.takeIf { it.isNotEmpty() }?.let { " (.$it)" } ?: ""
    val location = when {
        file.recent.copyPath != null && file.recent.originalUri != null -> stringResource(R.string.location_copy)
        else -> access.describeLocation(file.readUri, stringResource(R.string.internal_storage))
            ?: stringResource(R.string.location_unknown_provider, file.readUri.authority ?: "?")
    }
    val rows = listOf(
        stringResource(R.string.info_name) to file.facts.name,
        stringResource(R.string.info_type) to kindLabel(context, file.type.kind) + ext,
        stringResource(R.string.info_mime) to (file.facts.mimeType ?: "—"),
        stringResource(R.string.info_size) to formatSize(context, file.facts.size),
        stringResource(R.string.info_modified) to formatDate(context, file.facts.modifiedAt),
        stringResource(R.string.info_location) to location,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_file_info)) },
        text = {
            Column {
                rows.forEach { (label, value) ->
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(value, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
                    Spacer(Modifier.height(8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

/** "Create document" where the name and the MIME type are both chosen when launching. */
class CreateDocumentAs : androidx.activity.result.contract.ActivityResultContract<Pair<String, String>, android.net.Uri?>() {
    override fun createIntent(context: android.content.Context, input: Pair<String, String>) =
        android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .setType(input.second)
            .putExtra(android.content.Intent.EXTRA_TITLE, input.first)

    override fun parseResult(resultCode: Int, intent: android.content.Intent?): android.net.Uri? =
        if (resultCode == android.app.Activity.RESULT_OK) intent?.data else null
}
