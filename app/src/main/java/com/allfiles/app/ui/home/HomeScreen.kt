package com.allfiles.app.ui.home

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.Availability
import com.allfiles.app.data.RecentFile
import com.allfiles.app.data.RecentSource
import com.allfiles.app.files.FileActions
import com.allfiles.app.files.FileCategory
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.KindTile
import com.allfiles.app.ui.common.colorFor
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.kindFromName
import com.allfiles.app.ui.theme.LocalIsDark
import kotlinx.coroutines.launch

/** The hero gradient: brand indigo → violet → coral. Fixed colours so it looks the same in light and dark. */
private val HeroBrush = Brush.linearGradient(listOf(Color(0xFF4F3FD0), Color(0xFF8A4BD8), Color(0xFFFF6B4A)))

@Composable
fun HomeScreen(
    snackbar: SnackbarHostState,
    onOpenRecent: (Long) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCategory: (FileCategory) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onOpenCleaner: () -> Unit = {},
    onOpenTrash: () -> Unit = {},
    onOpenVault: () -> Unit = {},
    onNewFile: () -> Unit = {},
    onScan: () -> Unit = {},
    onConvert: () -> Unit = {},
    vm: HomeViewModel = viewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by vm.items.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    var locationOf by remember { mutableStateOf<RecentFile?>(null) }
    val filter by vm.filter.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val privateMode by vm.privateMode.collectAsStateWithLifecycle()
    // Selection mode: long-press "Select" or several files.
    val selected = remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    var folderFor by remember { mutableStateOf<List<Long>?>(null) }
    var tagsFor by remember { mutableStateOf<List<Long>?>(null) }
    var renameFor by remember { mutableStateOf<List<RecentFile>?>(null) }
    var newFolderFor by remember { mutableStateOf<List<Long>?>(null) }
    var newTagFor by remember { mutableStateOf<List<Long>?>(null) }
    var editFolder by remember { mutableStateOf<com.allfiles.app.data.AppFolder?>(null) }
    var editTag by remember { mutableStateOf<com.allfiles.app.data.Tag?>(null) }
    var trashing by remember { mutableStateOf<RecentFile?>(null) }
    val activity = LocalActivity.current as? androidx.fragment.app.FragmentActivity
    val all by vm.all.collectAsStateWithLifecycle()
    fun selectedRecents() = all.map { it.recent }.filter { it.id in selected }
    /** Unlocking needs the fingerprint / PIN; locking doesn't. */
    fun setLocked(list: List<RecentFile>, lock: Boolean) {
        if (lock || activity == null) { vm.setLocked(list, lock); return }
        com.allfiles.app.ui.common.AppLock.unlock(activity, context.getString(R.string.unlock_action), onUnavailable = { vm.setLocked(list, false) }) { ok ->
            if (ok) vm.setLocked(list, false)
        }
    }
    fun lockAllowed(): Boolean {
        if (com.allfiles.app.ui.common.AppLock.available(context)) return true
        scope.launch { snackbar.showSnackbar(context.getString(R.string.lock_no_screen_lock)) }
        return false
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onPicked(uri)
    }
    val openPicker: (Array<String>) -> Unit = { types ->
        try {
            picker.launch(types)
        } catch (_: Exception) {
            scope.launch { snackbar.showSnackbar(context.getString(R.string.error_no_app)) }
        }
    }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is HomeViewModel.Event.Open -> onOpenRecent(e.id)
                HomeViewModel.Event.OpenFailed -> snackbar.showSnackbar(context.getString(R.string.error_open_failed))
                is HomeViewModel.Event.Message -> snackbar.showSnackbar(context.getString(e.res, *e.args.toTypedArray()))
            }
        }
    }
    LifecycleResumeEffect(Unit) {
        vm.recheck()
        onPauseOrDispose { }
    }
    LightStatusBarIcons()

    val onOpen: (RecentItem) -> Unit = { item ->
        when (item.availability) {
            Availability.MISSING -> scope.launch { snackbar.showSnackbar(context.getString(R.string.recent_file_not_found)) }
            Availability.REOPEN_FROM_ORIGINAL_APP ->
                scope.launch { snackbar.showSnackbar(context.getString(R.string.recent_reopen_from_app)) }
            else -> onOpenRecent(item.recent.id)
        }
    }

    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty()) { selected.clear() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (selected.isNotEmpty()) {
                SelectionBar(
                    count = selected.size,
                    onClose = { selected.clear() },
                    onFolder = { folderFor = selected.toList() },
                    onTags = { tagsFor = selected.toList() },
                    onRename = { renameFor = selectedRecents() },
                    onLock = {
                        val list = selectedRecents()
                        val anyUnlocked = all.any { it.recent.id in selected && !it.locked }
                        if (!anyUnlocked) setLocked(list, false) else if (lockAllowed()) vm.setLocked(list, true)
                        selected.clear()
                    },
                    onRemove = { selectedRecents().forEach { vm.remove(it) }; selected.clear() },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.navigationBarsPadding()) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { openPicker(arrayOf("*/*")) },
                modifier = Modifier.navigationBarsPadding(),
                containerColor = Color(0xFFFF6B4A),
                contentColor = Color.White,
                shape = RoundedCornerShape(20.dp),
                icon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                text = { Text(stringResource(R.string.action_open_file)) },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 112.dp),
        ) {
            item(key = "hero") {
                Hero(
                    query = query, onQuery = { vm.query.value = it }, onOpenSettings = onOpenSettings,
                    privateMode = privateMode, onPrivateMode = { vm.setPrivateMode(!privateMode) },
                )
            }
            if (privateMode) item(key = "private") { PrivateModeBanner { vm.setPrivateMode(false) } }
            if (query.isBlank()) {
                item(key = "create") { CreateRow(onScan = onScan, onNew = onNewFile, onConvert = onConvert) }
                item(key = "categories") {
                    Categories(onPick = onOpenCategory)
                }
                item(key = "tools") {
                    ToolsRow(onSearch = onOpenSearch, onClean = onOpenCleaner, onTrash = onOpenTrash, onVault = onOpenVault)
                }
            }
            item(key = "recent-title") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 20.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.home_recent_title),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (!items.isNullOrEmpty()) {
                        IconButton(onClick = { confirmClear = true }) {
                            Icon(
                                Icons.Filled.DeleteSweep,
                                contentDescription = stringResource(R.string.recents_clear_all),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            val list = items
            when {
                list == null -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                else -> {
                    if (folders.isNotEmpty() || tags.isNotEmpty() || filter != RecentFilter.All || list.isNotEmpty()) {
                        item(key = "collections") {
                            CollectionsRow(
                                filter = filter, folders = folders, tags = tags,
                                onFilter = { vm.filter.value = it },
                                onNewFolder = { newFolderFor = emptyList() },
                                onNewTag = { newTagFor = emptyList() },
                                onEditFolder = { editFolder = it },
                                onEditTag = { editTag = it },
                            )
                        }
                    }
                    if (list.isEmpty()) item(key = "empty") { EmptyRecents(searching = query.isNotBlank() || filter != RecentFilter.All) }
                    items(list, key = { it.recent.id }) { item ->
                        val r = item.recent
                        RecentCard(
                            item = item,
                            selected = if (selected.isEmpty()) null else r.id in selected,
                            onOpen = { if (selected.isNotEmpty()) { if (r.id in selected) selected.remove(r.id) else selected.add(r.id) } else onOpen(item) },
                            onSelect = { if (r.id !in selected) selected.add(r.id) },
                            onFavorite = { vm.toggleFavorite(r) },
                            onRemove = { vm.remove(r) },
                            onTrash = { trashing = r },
                            onFolder = { folderFor = listOf(r.id) },
                            onTags = { tagsFor = listOf(r.id) },
                            onLock = { if (item.locked) setLocked(listOf(r), false) else if (lockAllowed()) vm.setLocked(listOf(r), true) },
                            onShareFailed = { scope.launch { snackbar.showSnackbar(context.getString(R.string.error_no_app)) } },
                            onShowLocation = { locationOf = r },
                        )
                    }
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

    folderFor?.let { ids ->
        FolderPickDialog(folders, onDismiss = { folderFor = null }, onNew = { folderFor = null; newFolderFor = ids }) { id ->
            folderFor = null; vm.moveToFolder(ids, id); selected.clear()
        }
    }
    tagsFor?.let { ids ->
        val current = all.filter { it.recent.id in ids }
        TagsDialog(
            tags = tags,
            has = { t -> current.isNotEmpty() && current.all { ri -> ri.tags.any { it.id == t.id } } },
            onToggle = { t, on -> vm.setTag(ids, t, on) },
            onNew = { tagsFor = null; newTagFor = ids },
            onDismiss = { tagsFor = null; selected.clear() },
        )
    }
    newFolderFor?.let { ids ->
        com.allfiles.app.ui.organize.NameDialog(
            title = stringResource(R.string.folder_new), initialColor = com.allfiles.app.ui.organize.ORGANIZE_COLORS[5],
            confirm = stringResource(R.string.action_create), onDismiss = { newFolderFor = null },
        ) { name, color -> newFolderFor = null; vm.createFolder(name, color, ids); selected.clear() }
    }
    newTagFor?.let { ids ->
        com.allfiles.app.ui.organize.NameDialog(
            title = stringResource(R.string.tag_new), initialColor = com.allfiles.app.ui.organize.ORGANIZE_COLORS[0],
            confirm = stringResource(R.string.action_create), onDismiss = { newTagFor = null },
        ) { name, color -> newTagFor = null; vm.createTag(name, color, ids); selected.clear() }
    }
    editFolder?.let { f ->
        EditGroupDialog(stringResource(R.string.folder_edit), f.name, f.color, onDismiss = { editFolder = null },
            onSave = { n, c -> editFolder = null; vm.updateFolder(f, n, c) }, onDelete = { editFolder = null; vm.deleteFolder(f) })
    }
    editTag?.let { t ->
        EditGroupDialog(stringResource(R.string.tag_edit), t.name, t.color, onDismiss = { editTag = null },
            onSave = { n, c -> editTag = null; vm.updateTag(t, n, c) }, onDelete = { editTag = null; vm.deleteTag(t) })
    }
    renameFor?.let { list ->
        BulkRenameDialog(list, onDismiss = { renameFor = null }) { pattern, start ->
            renameFor = null; vm.bulkRename(list, pattern, start); selected.clear()
        }
    }
    trashing?.let { r ->
        AlertDialog(
            onDismissRequest = { trashing = null },
            title = { Text(stringResource(R.string.trash_move_title)) },
            text = { Text(stringResource(R.string.trash_move_confirm, r.name, com.allfiles.app.data.TrashRepository.KEEP_DAYS)) },
            confirmButton = { TextButton(onClick = { trashing = null; vm.trash(r) }) { Text(stringResource(R.string.trash_move)) } },
            dismissButton = { TextButton(onClick = { trashing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** While the home screen shows, the status bar sits on the dark gradient, so its icons must be white. */
@Composable
private fun LightStatusBarIcons() {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current
    val dark = LocalIsDark.current
    DisposableEffect(activity, dark) {
        val controller = WindowCompat.getInsetsController(activity.window, view)
        controller.isAppearanceLightStatusBars = false
        onDispose { controller.isAppearanceLightStatusBars = !dark }
    }
}

@Composable
private fun Hero(query: String, onQuery: (String) -> Unit, onOpenSettings: () -> Unit, privateMode: Boolean, onPrivateMode: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp))
            .background(HeroBrush),
    ) {
        // Soft decorative circles for depth.
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = 60.dp, y = (-40).dp).size(200.dp)
                .clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
        )
        Box(
            Modifier.align(Alignment.BottomStart).offset(x = (-50).dp, y = 50.dp).size(160.dp)
                .clip(CircleShape).background(Color.White.copy(alpha = 0.07f)),
        )
        Column(Modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onPrivateMode) {
                    Icon(
                        if (privateMode) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = stringResource(if (privateMode) R.string.private_mode_turn_off else R.string.private_mode_turn_on),
                        tint = Color.White,
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings_title), tint = Color.White)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.home_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.88f),
                modifier = Modifier.padding(end = 12.dp),
            )
            Spacer(Modifier.height(18.dp))
            TextField(
                value = query,
                onValueChange = onQuery,
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.recents_search_hint)) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) {
                        Icon(Icons.Filled.Clear, contentDescription = stringResource(R.string.action_clear_search))
                    }
                },
                shape = RoundedCornerShape(18.dp),
                // "Frosted glass" on the gradient, the same in light and dark mode.
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.White.copy(alpha = 0.26f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.20f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedPlaceholderColor = Color.White.copy(alpha = 0.8f),
                    unfocusedPlaceholderColor = Color.White.copy(alpha = 0.8f),
                    focusedLeadingIconColor = Color.White,
                    unfocusedLeadingIconColor = Color.White,
                    focusedTrailingIconColor = Color.White,
                    unfocusedTrailingIconColor = Color.White,
                    cursorColor = Color.White,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }
    }
}

@Composable
private fun Categories(onPick: (FileCategory) -> Unit) {
    Column(Modifier.padding(horizontal = 14.dp).padding(top = 20.dp)) {
        Text(
            stringResource(R.string.home_categories_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 6.dp, bottom = 10.dp),
        )
        FileCategory.entries.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { cat -> CategoryTile(cat, Modifier.weight(1f)) { onPick(cat) } }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun CategoryTile(cat: FileCategory, modifier: Modifier, onClick: () -> Unit) {
    val c = colorFor(cat.icon)
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = 100.dp),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = c.copy(alpha = if (LocalIsDark.current) 0.22f else 0.12f)),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            KindTile(cat.icon, size = 40.dp)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(cat.label),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun EmptyRecents(searching: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (!searching) {
            Box(
                Modifier.size(88.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.History, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Spacer(Modifier.height(16.dp))
        }
        Text(
            stringResource(if (searching) R.string.recents_no_match else R.string.recents_empty),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentCard(
    item: RecentItem,
    selected: Boolean?,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    onFavorite: () -> Unit,
    onRemove: () -> Unit,
    onTrash: () -> Unit,
    onFolder: () -> Unit,
    onTags: () -> Unit,
    onLock: () -> Unit,
    onShareFailed: () -> Unit,
    onShowLocation: () -> Unit,
) {
    val context = LocalContext.current
    val r = item.recent
    val kind = kindFromName(r.kind)
    val available = item.availability == null || item.availability == Availability.AVAILABLE
    var menu by remember { mutableStateOf(false) }

    Box(Modifier.padding(horizontal = 14.dp, vertical = 5.dp)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            shadowElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .combinedClickable(onClick = onOpen, onLongClick = { if (selected != null) onSelect() else menu = true })
                .alpha(if (available) 1f else 0.45f),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selected != null) androidx.compose.material3.Checkbox(checked = selected, onCheckedChange = { onOpen() })
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(16.dp))) {
                    KindTile(kind, size = 52.dp)
                    // A locked file shows no picture of its content.
                    if (kind == Kind.IMAGE && available && r.extension != "svg" && !item.locked) {
                        AsyncImage(
                            model = r.uri.toUri(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (item.locked) {
                            Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.locked), modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            r.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    val status = when (item.availability) {
                        Availability.MISSING -> stringResource(R.string.recent_file_not_found)
                        Availability.REOPEN_FROM_ORIGINAL_APP -> stringResource(R.string.recent_reopen_from_app)
                        else -> formatSize(context, r.size) + "  ·  " + formatDate(context, r.lastOpened)
                    }
                    Text(
                        status,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (item.tags.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                            item.tags.take(4).forEach { t ->
                                com.allfiles.app.ui.organize.ColorDot(t.color, 8)
                                Text(t.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
                IconButton(onClick = onFavorite) {
                    Icon(
                        if (r.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                        contentDescription = stringResource(if (r.favorite) R.string.favorite_remove else R.string.favorite_add),
                        tint = if (r.favorite) Color(0xFFFFB300) else MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.select)) }, onClick = { menu = false; onSelect() })
            DropdownMenuItem(text = { Text(stringResource(R.string.folder_move)) }, onClick = { menu = false; onFolder() })
            DropdownMenuItem(text = { Text(stringResource(R.string.tags_title)) }, onClick = { menu = false; onTags() })
            DropdownMenuItem(text = { Text(stringResource(if (item.locked) R.string.unlock_action else R.string.lock_action)) }, onClick = { menu = false; onLock() })
            DropdownMenuItem(text = { Text(stringResource(R.string.recent_remove)) }, onClick = { menu = false; onRemove() })
            if (available && r.source == RecentSource.PICKED) {
                DropdownMenuItem(text = { Text(stringResource(R.string.trash_move)) }, onClick = { menu = false; onTrash() })
            }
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
