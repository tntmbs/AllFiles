package com.allfiles.app.ui.organize

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.VaultItem
import com.allfiles.app.ui.common.AppLock
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.file.CreateDocumentAs
import kotlinx.coroutines.launch

/** A secret file that's open right now (decrypted into private storage until the user comes back). */
private data class OpenSecret(val itemId: Long, val recentId: Long, val openedAt: Long)

private var openSecret: OpenSecret? = null

/** Shows [content] only after the fingerprint / phone PIN, until the app goes to the background. */
@Composable
fun UnlockGate(title: String, isUnlocked: () -> Boolean, onUnlocked: () -> Unit, onBack: () -> Unit, content: @Composable () -> Unit) {
    val activity = LocalActivity.current as? FragmentActivity
    var open by remember { mutableStateOf(isUnlocked()) }
    var noLock by remember { mutableStateOf(false) }
    fun ask() {
        if (activity == null) return
        AppLock.unlock(activity, title, onUnavailable = { noLock = true }) { ok -> if (ok) { onUnlocked(); open = true } }
    }
    LifecycleResumeEffect(Unit) {
        if (!isUnlocked()) open = false
        onPauseOrDispose { }
    }
    if (open) { content(); return }
    LaunchedEffect(Unit) { ask() }
    Scaffold(topBar = { TopAppBar(title = { Text(title) }, navigationIcon = { BackButton(onBack) }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Icon(Icons.Filled.Lock, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(if (noLock) R.string.lock_no_screen_lock else R.string.lock_locked), textAlign = TextAlign.Center)
            if (!noLock) Button(onClick = ::ask) { Text(stringResource(R.string.lock_unlock)) }
        }
    }
}

/** The secret folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val title = stringResource(R.string.vault_title)
    UnlockGate(title, isUnlocked = { LockSession.vaultOpen }, onUnlocked = { LockSession.vaultOpen = true }, onBack = onBack) {
        VaultContent(onBack, onOpen)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultContent(onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val items by c.vault.observe().collectAsState(initial = emptyList())
    var working by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    var exporting by remember { mutableStateOf<Pair<VaultItem, Boolean>?>(null) }
    var deleting by remember { mutableStateOf<VaultItem?>(null) }
    var renaming by remember { mutableStateOf<VaultItem?>(null) }
    fun say(res: Int) = scope.launch { snackbar.showSnackbar(context.getString(res)) }

    // Coming back from a secret file: save its changes into the folder and delete the plain copy.
    LifecycleResumeEffect(Unit) {
        openSecret?.let { s ->
            openSecret = null
            c.appScope.launch {
                runCatching { c.vault.close(s.itemId, s.openedAt) }
                c.database.recentDao().get(s.recentId)?.let { c.recents.remove(it) }
            }
        }
        onPauseOrDispose { }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        working = true
        scope.launch {
            val ok = mutableListOf<android.net.Uri>()
            for (u in uris) {
                val facts = runCatching { c.fileAccess.facts(u) }.getOrNull() ?: continue
                if (runCatching { c.vault.add(u, facts.name, facts.mimeType) }.isSuccess) ok.add(u)
            }
            working = false
            if (ok.size < uris.size) say(R.string.vault_add_failed)
            added = ok // ask whether to delete the originals
        }
    }
    val exportTarget = rememberLauncherForActivityResult(CreateDocumentAs()) { target ->
        val (item, remove) = exporting ?: return@rememberLauncherForActivityResult
        exporting = null
        if (target != null) scope.launch {
            runCatching { c.vault.export(item, target, remove) }
                .onSuccess { say(if (remove) R.string.vault_moved_out else R.string.vault_exported) }
                .onFailure { say(R.string.vault_export_failed) }
        }
    }

    fun open(item: VaultItem) = scope.launch {
        working = true
        val result = runCatching {
            val file = c.vault.open(item)
            val recentId = c.recents.addOwnFile(file, hidden = true)
            openSecret = OpenSecret(item.id, recentId, file.lastModified())
            recentId
        }
        working = false
        result.onSuccess { onOpen(it) }.onFailure { say(R.string.vault_open_failed) }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.vault_title)) }, navigationIcon = { BackButton(onBack) }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { runCatching { picker.launch(arrayOf("*/*")) } }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.vault_add)) })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.vault_explain), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
            }
            if (items.isEmpty()) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Text(stringResource(R.string.vault_empty)) } }
            items(items, key = { it.id }) { item ->
                var menu by remember { mutableStateOf(false) }
                FileRow(
                    name = item.name, kind = kindFromName(item.kind),
                    details = formatSize(context, item.size) + "  ·  " + formatDate(context, item.addedAt),
                    onClick = { open(item) },
                    trailing = {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more)) }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.vault_move_out)) }, onClick = {
                                    menu = false; exporting = item to true; runCatching { exportTarget.launch(item.name to (item.mime ?: "application/octet-stream")) }
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.vault_export_copy)) }, onClick = {
                                    menu = false; exporting = item to false; runCatching { exportTarget.launch(item.name to (item.mime ?: "application/octet-stream")) }
                                })
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_rename)) }, onClick = { menu = false; renaming = item })
                                DropdownMenuItem(text = { Text(stringResource(R.string.action_delete)) }, onClick = { menu = false; deleting = item })
                            }
                        }
                    },
                )
            }
        }
    }

    if (added.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { added = emptyList() },
            title = { Text(stringResource(R.string.vault_added_title, added.size)) },
            text = { Text(stringResource(R.string.vault_delete_originals)) },
            confirmButton = {
                TextButton(onClick = {
                    val list = added; added = emptyList()
                    scope.launch {
                        val failed = list.count { !c.trash.deleteForGood(it) }
                        if (failed > 0) say(R.string.vault_originals_some_left)
                        list.forEach { u -> c.database.recentDao().findByUri(u.toString())?.let { c.recents.remove(it) } }
                    }
                }) { Text(stringResource(R.string.vault_delete_originals_yes), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { added = emptyList() }) { Text(stringResource(R.string.vault_keep_originals)) } },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(stringResource(R.string.vault_delete_confirm, item.name)) },
            confirmButton = { TextButton(onClick = { deleting = null; scope.launch { c.vault.delete(item) } }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    renaming?.let { item ->
        NameDialog(
            title = stringResource(R.string.action_rename), initial = item.name, confirm = stringResource(R.string.action_rename),
            validate = { if (it.isBlank()) R.string.name_empty else if (it.contains('/')) R.string.name_bad else null },
            onDismiss = { renaming = null },
        ) { name, _ -> renaming = null; scope.launch { c.vault.rename(item, name) } }
    }
}

/** Asks for the fingerprint / PIN before showing a locked file. */
@Composable
fun FileLockGate(recentId: Long, onBack: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    var uri by remember(recentId) { mutableStateOf<String?>(null) }
    var locked by remember(recentId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(recentId) {
        val r = c.database.recentDao().get(recentId)
        uri = r?.uri
        locked = r != null && c.organize.isLocked(r.uri) > 0
    }
    when (locked) {
        null -> Box(Modifier.fillMaxSize())
        false -> content()
        true -> {
            val u = uri ?: return
            UnlockGate(
                stringResource(R.string.lock_file_title),
                isUnlocked = { LockSession.isUnlocked(u) },
                onUnlocked = { LockSession.unlock(u) },
                onBack = onBack,
                content = content,
            )
        }
    }
}
