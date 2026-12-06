package com.allfiles.app.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.allfiles.app.R
import com.allfiles.app.ui.common.AppListItem
import com.allfiles.app.appContainer
import com.allfiles.app.data.Availability
import com.allfiles.app.data.RecentFile
import com.allfiles.app.data.RecentSource
import com.allfiles.app.files.FileActions
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.iconFor
import com.allfiles.app.ui.common.kindFromName
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    snackbar: SnackbarHostState,
    onOpenRecent: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    vm: HomeViewModel = viewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onPicked(uri)
    }
    val openPicker = { picker.launch(arrayOf("*/*")) }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is HomeViewModel.Event.Open -> onOpenRecent(e.id)
                HomeViewModel.Event.OpenFailed -> snackbar.showSnackbar(context.getString(R.string.error_open_failed))
            }
        }
    }
    LifecycleResumeEffect(Unit) {
        vm.recheck()
        onPauseOrDispose { }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (tab == 0) {
                ExtendedFloatingActionButton(
                    onClick = openPicker,
                    icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                    text = { Text(stringResource(R.string.action_open_file)) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.tab_recents)) },
                    icon = { Icon(Icons.Filled.History, contentDescription = null) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.tab_browse)) },
                    icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) })
            }
            when (tab) {
                0 -> RecentsTab(
                    vm = vm,
                    onOpen = { item ->
                        when (item.availability) {
                            Availability.MISSING -> scope.launch { snackbar.showSnackbar(context.getString(R.string.recent_file_not_found)) }
                            Availability.REOPEN_FROM_ORIGINAL_APP ->
                                scope.launch { snackbar.showSnackbar(context.getString(R.string.recent_reopen_from_app)) }
                            else -> onOpenRecent(item.recent.id)
                        }
                    },
                    onShareFailed = { scope.launch { snackbar.showSnackbar(context.getString(R.string.error_no_app)) } },
                )
                else -> BrowseTab(onOpenFile = openPicker)
            }
        }
    }
}

@Composable
private fun BrowseTab(onOpenFile: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.browse_explain), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onOpenFile,
            modifier = Modifier.fillMaxWidth().height(64.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null)
            Spacer(Modifier.size(12.dp))
            Text(stringResource(R.string.action_open_file), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun RecentsTab(vm: HomeViewModel, onOpen: (RecentItem) -> Unit, onShareFailed: () -> Unit) {
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    var locationOf by remember { mutableStateOf<RecentFile?>(null) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { vm.query.value = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.recents_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { vm.query.value = "" }) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.action_clear_search))
                    }
                },
                shape = RoundedCornerShape(28.dp),
            )
            if (!items.isNullOrEmpty()) {
                IconButton(onClick = { confirmClear = true }) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = stringResource(R.string.recents_clear_all))
                }
            }
        }
        val list = items
        when {
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(if (query.isBlank()) R.string.recents_empty else R.string.recents_no_match),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
                items(list, key = { it.recent.id }) { item ->
                    RecentRow(
                        item = item,
                        onOpen = { onOpen(item) },
                        onRemove = { vm.remove(item.recent) },
                        onShareFailed = onShareFailed,
                        onShowLocation = { locationOf = item.recent },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.recents_clear_all)) },
            text = { Text(stringResource(R.string.recents_clear_all_confirm)) },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearAll() }) { Text(stringResource(R.string.action_clear)) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    locationOf?.let { r -> LocationDialog(r) { locationOf = null } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentRow(
    item: RecentItem,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    onShareFailed: () -> Unit,
    onShowLocation: () -> Unit,
) {
    val context = LocalContext.current
    val r = item.recent
    val kind = kindFromName(r.kind)
    val available = item.availability == null || item.availability == Availability.AVAILABLE
    var menu by remember { mutableStateOf(false) }

    Box {
        AppListItem(
            modifier = Modifier
                .combinedClickable(onClick = onOpen, onLongClick = { menu = true })
                .alpha(if (available) 1f else 0.45f),
            leadingContent = {
                Surface(
                    modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(iconFor(kind), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                        if (kind == Kind.IMAGE && available && r.extension != "svg") {
                            AsyncImage(
                                model = r.uri.toUri(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            },
            headlineContent = {
                Text(
                    r.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                )
            },
            supportingContent = {
                val status = when (item.availability) {
                    Availability.MISSING -> stringResource(R.string.recent_file_not_found)
                    Availability.REOPEN_FROM_ORIGINAL_APP -> stringResource(R.string.recent_reopen_from_app)
                    else -> formatSize(context, r.size) + "  ·  " + formatDate(context, r.lastOpened)
                }
                Text(status, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.recent_remove)) }, onClick = { menu = false; onRemove() })
            if (available) {
                DropdownMenuItem(text = { Text(stringResource(R.string.action_share)) }, onClick = {
                    menu = false
                    if (!FileActions.share(context, r.uri.toUri(), r.mimeType, r.name)) onShareFailed()
                })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.recent_show_location)) }, onClick = { menu = false; onShowLocation() })
        }
    }
}

@Composable
private fun LocationDialog(recent: RecentFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val access = context.appContainer.fileAccess
    val text = when (recent.source) {
        RecentSource.PICKED -> access.describeLocation(recent.uri.toUri(), stringResource(R.string.internal_storage))
            ?: stringResource(R.string.location_unknown_provider, recent.uri.toUri().authority ?: "?")
        RecentSource.INCOMING_COPY -> stringResource(R.string.location_copy)
        RecentSource.INCOMING_NO_COPY -> stringResource(R.string.location_other_app)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recent_show_location)) },
        text = { Text(text, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}
