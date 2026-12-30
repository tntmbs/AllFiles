package com.allfiles.app.ui.viewers.office

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatColorFill
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.office.CellAlign
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.ui.viewers.UndoRedoButtons

/** What can be done with the picked cells. */
@Composable
internal fun SheetToolbar(vm: SheetDocViewModel, onFind: () -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val clipboard = remember { context.getSystemService(android.content.ClipboardManager::class.java) }
    val sel = vm.selection
    val on = sel != null && !vm.busy
    val look = remember(vm.sheets, sel, vm.selected, vm.busy) { vm.look }
    fun act(ok: Boolean) { if (!ok) onMessage(R.string.error_generic) }
    fun copy(): Boolean {
        val text = vm.copy() ?: return false
        return runCatching { clipboard.setPrimaryClip(ClipData.newPlainText("cells", text)) }.isSuccess
    }

    @Composable
    fun mark(icon: ImageVector, label: Int, checked: Boolean, onClick: () -> Unit) =
        FilledIconToggleButton(checked = checked, enabled = on, onCheckedChange = { onClick() }) { Icon(icon, contentDescription = stringResource(label)) }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        UndoRedoButtons(vm.canUndo, vm.canRedo, vm::undo, vm::redo)
        mark(Icons.Filled.FormatBold, R.string.format_bold, look.bold) { act(vm.format { it.copy(bold = !look.bold) }) }
        mark(Icons.Filled.FormatItalic, R.string.format_italic, look.italic) { act(vm.format { it.copy(italic = !look.italic) }) }
        mark(Icons.Filled.FormatUnderlined, R.string.format_underline, look.underline) { act(vm.format { it.copy(underline = !look.underline) }) }
        SizeButton(look.size, enabled = on) { size -> act(vm.format { it.copy(size = size) }) }
        ColorButton(Icons.Filled.FormatColorText, R.string.format_color, look.color, enabled = on) { c -> act(vm.format { it.copy(color = c) }) }
        ColorButton(Icons.Filled.FormatColorFill, R.string.sheet_fill_color, look.fill, enabled = on) { c -> act(vm.format { it.copy(fill = c) }) }
        Menu(
            icon = when (look.align) { CellAlign.CENTER -> Icons.Filled.FormatAlignCenter; CellAlign.RIGHT -> Icons.AutoMirrored.Filled.FormatAlignRight; else -> Icons.AutoMirrored.Filled.FormatAlignLeft },
            label = R.string.format_align, enabled = on,
            choices = listOf(null to R.string.align_auto, CellAlign.LEFT to R.string.align_left, CellAlign.CENTER to R.string.align_center, CellAlign.RIGHT to R.string.align_right)
                .map { (a, name) -> name to { act(vm.format { it.copy(align = a) }) } },
        )
        var numbers by remember { mutableStateOf(false) }
        Box {
            TextButton(enabled = on, onClick = { numbers = true }) { Text("123") }
            DropdownMenu(expanded = numbers, onDismissRequest = { numbers = false }) {
                for ((format, name) in FORMATS) DropdownMenuItem(text = { Text(name?.let { stringResource(it) } ?: format) }, onClick = { numbers = false; act(vm.format { it.copy(format = format) }) })
                for ((format, sign) in MONEY) DropdownMenuItem(text = { Text(sign) }, onClick = { numbers = false; act(vm.format { it.copy(format = format) }) })
            }
        }
        IconButton(enabled = on, onClick = { act(copy()) }) { Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.sheet_copy)) }
        IconButton(enabled = on, onClick = { act(copy() && vm.clearCells()) }) { Icon(Icons.Filled.ContentCut, contentDescription = stringResource(R.string.sheet_cut)) }
        IconButton(enabled = on, onClick = {
            val text = runCatching { clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() }.getOrNull()
            if (!text.isNullOrEmpty()) act(vm.paste(text))
        }) { Icon(Icons.Filled.ContentPaste, contentDescription = stringResource(R.string.sheet_paste)) }
        IconButton(onClick = onFind) { Icon(Icons.Filled.FindReplace, contentDescription = stringResource(R.string.doc_find_replace)) }
        Menu(
            Icons.Filled.MoreVert, R.string.sheet_more, enabled = !vm.busy,
            choices = buildList {
                add(R.string.sheet_select_all to { vm.selectAll() })
                if (sel != null) {
                    if (sel.row2 > sel.row1) add(R.string.sheet_fill_down to { act(vm.fill(down = true)) })
                    if (sel.col2 > sel.col1) add(R.string.sheet_fill_across to { act(vm.fill(down = false)) })
                    if (vm.selectionMerged) add(R.string.sheet_unmerge to { act(vm.unmerge()) })
                    else if (!sel.single) add(R.string.sheet_merge to { if (vm.merge()) onMessage(R.string.sheet_merge_note) else act(false) })
                    add(R.string.sheet_clear to { act(vm.clearCells()) })
                }
            },
        )
    }
}

private val FORMATS = listOf(
    "General" to R.string.number_general, "0" to R.string.number_plain, "#,##0.00" to R.string.number_two, "0%" to R.string.number_percent,
    "dd/mm/yyyy" to R.string.number_date, "hh:mm" to R.string.number_time, "@" to R.string.number_text,
)
private val MONEY = listOf("[\$₪-40D]\\ #,##0.00" to "₪ 1,234.50", "[\$$-409]#,##0.00" to "$1,234.50", "[\$€-2]\\ #,##0.00" to "€ 1,234.50")

@Composable
private fun Menu(icon: ImageVector, label: Int, enabled: Boolean, choices: List<Pair<Int, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { open = true }) { Icon(icon, contentDescription = stringResource(label)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((name, run) in choices) DropdownMenuItem(text = { Text(stringResource(name)) }, onClick = { open = false; run() })
        }
    }
}

/** Finds text in the open sheet and jumps from cell to cell; replaces it in all of them. */
@Composable
internal fun SheetFindBar(vm: SheetDocViewModel, onClose: () -> Unit, onGo: (Int, Int) -> Unit) {
    var find by remember { mutableStateOf("") }
    var with by remember { mutableStateOf("") }
    var matchCase by remember { mutableStateOf(false) }
    var at by remember { mutableIntStateOf(-1) }
    var replaced by remember { mutableStateOf<Int?>(null) }
    val hits = remember(vm.sheets, vm.selected, find, matchCase) { vm.find(find, matchCase) }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(find, { find = it; at = -1; replaced = null }, label = { Text(stringResource(R.string.doc_find)) }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(enabled = hits.isNotEmpty(), onClick = { at = (at + 1) % hits.size; hits[at].let { (r, c) -> onGo(r, c) } }) { Text(stringResource(R.string.sheet_find_next)) }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(with, { with = it }, label = { Text(stringResource(R.string.doc_replace_with)) }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(enabled = find.isNotEmpty() && !vm.busy, onClick = { replaced = vm.replaceAll(find, with, matchCase); at = -1 }) { Text(stringResource(R.string.doc_replace_all)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(matchCase, { matchCase = it; at = -1 })
            Text(stringResource(R.string.doc_match_case), modifier = Modifier.weight(1f))
            val status = when {
                replaced != null -> if (replaced == 0) stringResource(R.string.doc_not_found) else stringResource(R.string.doc_replaced_count, replaced!!)
                find.isEmpty() -> ""
                hits.isEmpty() -> stringResource(R.string.doc_not_found)
                else -> stringResource(R.string.sheet_find_count, at + 1, hits.size)
            }
            Text(status, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun SortDialog(col: Int, vm: SheetDocViewModel, onDismiss: () -> Unit, onMessage: (Int) -> Unit) {
    var up by remember { mutableStateOf(true) }
    var header by remember { mutableStateOf(vm.looksLikeHeader()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sheet_sort) + " · " + SheetIO.columnName(col)) },
        text = {
            Column {
                for ((value, name) in listOf(true to R.string.sheet_sort_up, false to R.string.sheet_sort_down)) {
                    Row(Modifier.fillMaxWidth().selectable(up == value, role = Role.RadioButton) { up = value }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = up == value, onClick = null)
                        Text(stringResource(name), modifier = Modifier.padding(start = 12.dp))
                    }
                }
                Check(header, stringResource(R.string.sheet_sort_header)) { header = it }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val merged = vm.sheets.getOrNull(vm.selected)?.merged?.isNotEmpty() == true
                if (!vm.sort(col, up, header)) onMessage(if (merged) R.string.sheet_sort_merged else R.string.error_generic)
                onDismiss()
            }) { Text(stringResource(R.string.sheet_sort)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
internal fun FilterDialog(col: Int, vm: SheetDocViewModel, onDismiss: () -> Unit, onMessage: (Int) -> Unit) {
    val values = remember { vm.valuesOf(col) }
    var picked by remember { mutableStateOf(vm.shownValuesOf(col).intersect(values.toSet())) }
    fun set(allowed: Set<String>?) { if (!vm.filter(col, allowed)) onMessage(R.string.error_generic); onDismiss() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sheet_filter) + " · " + SheetIO.columnName(col)) },
        text = {
            Column {
                Check(picked.size == values.size, stringResource(R.string.sheet_filter_all)) { picked = if (it) values.toSet() else emptySet() }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(values) { v -> Check(v in picked, v.ifEmpty { stringResource(R.string.sheet_filter_empty) }) { picked = if (it) picked + v else picked - v } }
                }
                TextButton(onClick = { set(null) }) { Text(stringResource(R.string.sheet_filter_clear)) }
            }
        },
        confirmButton = { TextButton(enabled = picked.isNotEmpty(), onClick = { set(picked.takeIf { it.size < values.size }) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun Check(on: Boolean, label: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = on, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 12.dp))
    }
}
