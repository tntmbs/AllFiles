package com.allfiles.app.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.data.AppFolder
import com.allfiles.app.data.RecentFile
import com.allfiles.app.data.Tag
import com.allfiles.app.ui.organize.ColorDot
import com.allfiles.app.ui.organize.NameDialog
import com.allfiles.app.ui.theme.LocalIsDark

/** Search inside files, the cleaner, the Trash and the secret folder. */
@Composable
fun ToolsRow(onSearch: () -> Unit, onClean: () -> Unit, onTrash: () -> Unit, onVault: () -> Unit) {
    Column(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp)) {
        Text(stringResource(R.string.home_tools_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 6.dp, bottom = 10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolTile(Icons.Filled.ManageSearch, R.string.tool_search, Color(0xFF1E88E5), Modifier.weight(1f), onSearch)
            ToolTile(Icons.Filled.CleaningServices, R.string.tool_clean, Color(0xFF43A047), Modifier.weight(1f), onClean)
            ToolTile(Icons.Filled.Delete, R.string.tool_trash, Color(0xFF757575), Modifier.weight(1f), onTrash)
            ToolTile(Icons.Filled.Shield, R.string.tool_vault, Color(0xFF5E35B1), Modifier.weight(1f), onVault)
        }
    }
}

/** The big Scan button, with New file and Convert below it. */
@Composable
fun CreateRow(onScan: () -> Unit, onNew: () -> Unit, onConvert: () -> Unit) {
    Column(Modifier.padding(horizontal = 14.dp).padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            onClick = onScan, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF00796B), contentColor = Color.White),
        ) {
            Row(Modifier.padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DocumentScanner, null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.size(16.dp))
                Column {
                    Text(stringResource(R.string.home_scan), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.home_scan_body), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToolTile(Icons.Filled.NoteAdd, R.string.new_file_title, Color(0xFFFB8C00), Modifier.weight(1f), onNew)
            ToolTile(Icons.Filled.SwapHoriz, R.string.convert_title, Color(0xFFD81B60), Modifier.weight(1f), onConvert)
        }
    }
}

@Composable
private fun ToolTile(icon: ImageVector, label: Int, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick, modifier = modifier.heightIn(min = 84.dp), shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = if (LocalIsDark.current) 0.22f else 0.12f)),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = color, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Banner shown while private mode is on. */
@Composable
fun PrivateModeBanner(onTurnOff: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.VisibilityOff, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.size(10.dp))
            Text(stringResource(R.string.private_mode_on), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onTertiaryContainer)
            TextButton(onClick = onTurnOff) { Text(stringResource(R.string.private_mode_turn_off)) }
        }
    }
}

/** All / Favorites / in-app folders / tags, to filter the recents. Long-press a folder or tag to change it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CollectionsRow(
    filter: RecentFilter,
    folders: List<AppFolder>,
    tags: List<Tag>,
    onFilter: (RecentFilter) -> Unit,
    onNewFolder: () -> Unit,
    onNewTag: () -> Unit,
    onEditFolder: (AppFolder) -> Unit,
    onEditTag: (Tag) -> Unit,
) {
    var addMenu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(selected = filter == RecentFilter.All, onClick = { onFilter(RecentFilter.All) }, label = { Text(stringResource(R.string.filter_all)) })
        FilterChip(
            selected = filter == RecentFilter.Favorites, onClick = { onFilter(RecentFilter.Favorites) },
            label = { Text(stringResource(R.string.filter_favorites)) },
            leadingIcon = { Icon(Icons.Filled.Star, null, tint = Color(0xFFFFB300), modifier = Modifier.size(18.dp)) },
        )
        folders.forEach { f ->
            val sel = filter == RecentFilter.InFolder(f.id)
            FilterChip(
                selected = sel, onClick = { onFilter(if (sel) RecentFilter.All else RecentFilter.InFolder(f.id)) },
                label = { Text(f.name, style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content)) },
                leadingIcon = { Icon(Icons.Filled.Folder, null, tint = Color(f.color), modifier = Modifier.size(18.dp)) },
                trailingIcon = if (sel) { { EditIcon { onEditFolder(f) } } } else null,
            )
        }
        tags.forEach { t ->
            val sel = filter == RecentFilter.WithTag(t.id)
            FilterChip(
                selected = sel, onClick = { onFilter(if (sel) RecentFilter.All else RecentFilter.WithTag(t.id)) },
                label = { Text(t.name, style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content)) },
                leadingIcon = { ColorDot(t.color) },
                trailingIcon = if (sel) { { EditIcon { onEditTag(t) } } } else null,
            )
        }
        Box {
            IconButton(onClick = { addMenu = true }) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.organize_new)) }
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.folder_new)) }, leadingIcon = { Icon(Icons.Filled.Folder, null) }, onClick = { addMenu = false; onNewFolder() })
                DropdownMenuItem(text = { Text(stringResource(R.string.tag_new)) }, leadingIcon = { Icon(Icons.Filled.Label, null) }, onClick = { addMenu = false; onNewTag() })
            }
        }
    }
}

/** A small pencil inside a selected chip, to rename / recolour / delete it. */
@Composable
private fun EditIcon(onClick: () -> Unit) {
    Icon(
        Icons.Filled.Edit, stringResource(R.string.filter_edit),
        modifier = Modifier.size(18.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable(onClick = onClick),
    )
}

/** Top bar while several recents are selected. */
@Composable
fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onFolder: () -> Unit,
    onTags: () -> Unit,
    onRename: () -> Unit,
    onLock: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel)) }
            Text(stringResource(R.string.selected_count, count), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onFolder) { Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.folder_move)) }
            IconButton(onClick = onTags) { Icon(Icons.Filled.Label, contentDescription = stringResource(R.string.tags_title)) }
            IconButton(onClick = onRename) { Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = stringResource(R.string.rename_many)) }
            IconButton(onClick = onLock) { Icon(Icons.Filled.Lock, contentDescription = stringResource(R.string.lock_action)) }
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.recent_remove)) }
        }
    }
}

/** Choose an in-app folder for the selected files (or none). */
@Composable
fun FolderPickDialog(folders: List<AppFolder>, onDismiss: () -> Unit, onNew: () -> Unit, onPick: (Long?) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_move)) },
        text = {
            LazyColumn {
                item {
                    TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.folder_none)) }
                }
                items(folders, key = { it.id }) { f ->
                    TextButton(onClick = { onPick(f.id) }) {
                        Icon(Icons.Filled.Folder, null, tint = Color(f.color)); Spacer(Modifier.size(8.dp))
                        Text(f.name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onNew) { Text(stringResource(R.string.folder_new)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Tick the tags the selected files should have. */
@Composable
fun TagsDialog(tags: List<Tag>, has: (Tag) -> Boolean, onToggle: (Tag, Boolean) -> Unit, onNew: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tags_title)) },
        text = {
            if (tags.isEmpty()) Text(stringResource(R.string.tags_none))
            LazyColumn {
                items(tags, key = { it.id }) { t ->
                    var on by remember(t.id) { mutableStateOf(has(t)) }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(checked = on, onCheckedChange = { on = it; onToggle(t, it) })
                        ColorDot(t.color, 14); Spacer(Modifier.size(8.dp))
                        Text(t.name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) } },
        dismissButton = { TextButton(onClick = onNew) { Text(stringResource(R.string.tag_new)) } },
    )
}

/** "Bio_#" → Bio_1, Bio_2… with a preview of the new names. */
@Composable
fun BulkRenameDialog(recents: List<RecentFile>, onDismiss: () -> Unit, onRename: (String, Int) -> Unit) {
    var pattern by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("1") }
    val startNum = start.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 1
    val renamable = recents.filter { HomeViewModel.canRename(it) }
    val preview = if (pattern.isBlank()) emptyList() else BulkRename.names(pattern, startNum, renamable.map { it.name })
    val bad = pattern.contains('/') || pattern.contains('\\')
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_many)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.rename_explain), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = pattern, onValueChange = { pattern = it.take(100) }, singleLine = true,
                    label = { Text(stringResource(R.string.rename_pattern)) }, placeholder = { Text("Bio_#") },
                    isError = bad, supportingText = if (bad) { { Text(stringResource(R.string.name_bad)) } } else null,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = start, onValueChange = { start = it.filter(Char::isDigit).take(6) }, singleLine = true,
                    label = { Text(stringResource(R.string.rename_start)) }, modifier = Modifier.fillMaxWidth(),
                )
                if (renamable.size < recents.size) {
                    Text(stringResource(R.string.rename_some_cant, recents.size - renamable.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                preview.take(4).zip(renamable).forEach { (new, r) ->
                    Text("${r.name} → $new", style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (preview.size > 4) Text("…", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = pattern.isNotBlank() && !bad && renamable.isNotEmpty(), onClick = { onRename(pattern, startNum) }) { Text(stringResource(R.string.action_rename)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Edit or delete an in-app folder / tag (the files themselves are never touched). */
@Composable
fun EditGroupDialog(title: String, name: String, color: Int, onDismiss: () -> Unit, onSave: (String, Int) -> Unit, onDelete: () -> Unit) {
    var newName by remember { mutableStateOf(name) }
    var newColor by remember { mutableStateOf(color) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(stringResource(R.string.group_delete_confirm, name)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = newName, onValueChange = { newName = it.take(60) }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    modifier = Modifier.fillMaxWidth(),
                )
                com.allfiles.app.ui.organize.ColorChooser(newColor) { newColor = it }
            }
        },
        confirmButton = { TextButton(enabled = newName.isNotBlank(), onClick = { onSave(newName.trim(), newColor) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
    )
}
