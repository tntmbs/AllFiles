package com.allfiles.app.ui.viewers.csv

import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allfiles.app.R
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile

private val CELL_WIDTH = 140.dp
private val NUMBER_WIDTH = 52.dp

@Composable
fun CsvViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: CsvDocViewModel = viewModel(key = "csv-${file.recent.id}", factory = CsvDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }

    when {
        vm.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        vm.errorRes != null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(vm.errorRes!!), textAlign = TextAlign.Center)
        }
        else -> Table(vm, onMessage)
    }
}

/** Which cell / row / column the user is acting on. */
private sealed interface CsvAction {
    data class EditCell(val row: Int, val col: Int) : CsvAction
    data class RowMenu(val row: Int) : CsvAction
    data class ColumnMenu(val col: Int) : CsvAction
}

@Composable
private fun Table(vm: CsvDocViewModel, onMessage: (Int) -> Unit) {
    val hScroll = rememberScrollState()
    var action by remember { mutableStateOf<CsvAction?>(null) }
    val rows = vm.rows
    val columns = vm.columnCount

    Column(Modifier.fillMaxSize()) {
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.csv_empty))
            }
        } else {
            // Sticky header row (row 0), sharing the horizontal scroll with the body.
            HeaderRow(rows[0], columns, hScroll, onColumnClick = { col -> if (vm.isEditing) action = CsvAction.ColumnMenu(col) },
                onRowLongClick = { if (vm.isEditing) action = CsvAction.RowMenu(0) })
            HorizontalDivider(thickness = 2.dp)
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(rows.drop(1)) { index, row ->
                val rowIndex = index + 1
                BodyRow(
                    number = rowIndex,
                    row = row,
                    columns = columns,
                    hScroll = hScroll,
                    onCellClick = { col -> if (vm.isEditing) action = CsvAction.EditCell(rowIndex, col) },
                    onRowLongClick = { if (vm.isEditing) action = CsvAction.RowMenu(rowIndex) },
                )
            }
            if (vm.isEditing) {
                item {
                    TextButton(onClick = { vm.insertRow(rows.size) }, modifier = Modifier.padding(8.dp)) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(stringResource(R.string.csv_add_row))
                    }
                }
            }
        }
        if (vm.isEditing) {
            Text(
                stringResource(R.string.csv_edit_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }

    when (val a = action) {
        is CsvAction.EditCell -> CellDialog(
            initial = rows.getOrNull(a.row)?.getOrNull(a.col) ?: "",
            onDismiss = { action = null },
            onSave = { vm.setCell(a.row, a.col, it); action = null },
        )
        is CsvAction.RowMenu -> RowMenuDialog(
            onDismiss = { action = null },
            onInsertAbove = { vm.insertRow(a.row); action = null },
            onInsertBelow = { vm.insertRow(a.row + 1); action = null },
            onDelete = {
                if (vm.rows.size <= 1) onMessage(R.string.csv_cant_delete_last) else vm.deleteRow(a.row)
                action = null
            },
        )
        is CsvAction.ColumnMenu -> ColumnMenuDialog(
            name = rows.getOrNull(0)?.getOrNull(a.col) ?: "",
            onDismiss = { action = null },
            onRename = { vm.setCell(0, a.col, it); action = null },
            onInsertBefore = { vm.insertColumn(a.col); action = null },
            onInsertAfter = { vm.insertColumn(a.col + 1); action = null },
            onDelete = {
                if (columns <= 1) onMessage(R.string.csv_cant_delete_last) else vm.deleteColumn(a.col)
                action = null
            },
        )
        null -> {}
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HeaderRow(
    row: List<String>, columns: Int, hScroll: ScrollState,
    onColumnClick: (Int) -> Unit, onRowLongClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer)) {
        Box(
            Modifier.width(NUMBER_WIDTH).height(44.dp).combinedClickable(onClick = {}, onLongClick = onRowLongClick),
            contentAlignment = Alignment.Center,
        ) { Text("1", style = MaterialTheme.typography.labelSmall) }
        Row(Modifier.horizontalScroll(hScroll)) {
            for (col in 0 until columns) {
                Box(
                    Modifier.width(CELL_WIDTH).heightIn(min = 44.dp)
                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                        .combinedClickable(onClick = { onColumnClick(col) })
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Text(
                        row.getOrNull(col) ?: "",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BodyRow(
    number: Int, row: List<String>, columns: Int, hScroll: ScrollState,
    onCellClick: (Int) -> Unit, onRowLongClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth()) {
        Box(
            Modifier.width(NUMBER_WIDTH).heightIn(min = 40.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .combinedClickable(onClick = {}, onLongClick = onRowLongClick),
            contentAlignment = Alignment.Center,
        ) { Text((number + 1).toString(), style = MaterialTheme.typography.labelSmall) }
        Row(Modifier.horizontalScroll(hScroll)) {
            for (col in 0 until columns) {
                Box(
                    Modifier.width(CELL_WIDTH).heightIn(min = 40.dp)
                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                        .combinedClickable(onClick = { onCellClick(col) }, onLongClick = onRowLongClick)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                ) {
                    Text(
                        row.getOrNull(col) ?: "",
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    )
                }
            }
        }
    }
}

@Composable
private fun CellDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.csv_edit_cell)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun RowMenuDialog(onDismiss: () -> Unit, onInsertAbove: () -> Unit, onInsertBelow: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.csv_row)) },
        text = {
            Column {
                MenuLine(stringResource(R.string.csv_insert_row_above), onInsertAbove)
                MenuLine(stringResource(R.string.csv_insert_row_below), onInsertBelow)
                MenuLine(stringResource(R.string.csv_delete_row), onDelete)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun ColumnMenuDialog(
    name: String, onDismiss: () -> Unit, onRename: (String) -> Unit,
    onInsertBefore: () -> Unit, onInsertAfter: () -> Unit, onDelete: () -> Unit,
) {
    var renaming by remember { mutableStateOf(false) }
    if (renaming) {
        CellDialog(initial = name, onDismiss = onDismiss, onSave = onRename)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.csv_column)) },
        text = {
            Column {
                MenuLine(stringResource(R.string.csv_rename_column), { renaming = true })
                MenuLine(stringResource(R.string.csv_insert_column_before), onInsertBefore)
                MenuLine(stringResource(R.string.csv_insert_column_after), onInsertAfter)
                MenuLine(stringResource(R.string.csv_delete_column), onDelete)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun MenuLine(text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, onClick = onClick)
}
