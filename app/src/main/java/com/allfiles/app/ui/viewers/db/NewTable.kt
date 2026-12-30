package com.allfiles.app.ui.viewers.db

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.db.DbShape
import com.allfiles.app.files.db.NewColumn
import com.allfiles.app.files.db.NewColumnType
import kotlinx.coroutines.launch

private val TYPES = listOf(
    NewColumnType.TEXT to R.string.db_type_text, NewColumnType.LONG_TEXT to R.string.db_type_long_text, NewColumnType.NUMBER to R.string.db_type_number,
    NewColumnType.DECIMAL to R.string.db_type_decimal, NewColumnType.DATE to R.string.db_type_date, NewColumnType.YES_NO to R.string.db_type_yes_no,
)

@Composable
private fun NameField(label: Int, value: String, bad: Boolean, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, singleLine = true, label = { Text(stringResource(label)) }, isError = bad,
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun TypeChips(type: NewColumnType, onPick: (NewColumnType) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TYPES.forEach { (t, label) -> FilterChip(selected = type == t, onClick = { onPick(t) }, label = { Text(stringResource(label)) }) }
    }
}

/** [onDone] returns the problem to show, or null when the database took the change. */
@Composable
private fun ShapeDialog(title: Int, ready: Boolean, typed: Boolean, onDismiss: () -> Unit, onDone: suspend () -> String?, content: @Composable () -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                content()
                val shown = problem ?: if (typed && !ready) stringResource(R.string.db_name_bad) else null
                if (shown != null) Text(shown, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = ready && !working, onClick = { working = true; scope.launch { problem = onDone(); working = false } }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(enabled = !working, onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
internal fun NewColumnDialog(taken: List<String>, onDismiss: () -> Unit, onDone: suspend (NewColumn) -> String?) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(NewColumnType.TEXT) }
    val good = DbShape.goodName(name, taken)
    ShapeDialog(R.string.db_add_column, good, name.isNotEmpty(), onDismiss, { onDone(NewColumn(name.trim(), type)) }) {
        NameField(R.string.db_column_name, name, name.isNotEmpty() && !good) { name = it }
        TypeChips(type) { type = it }
    }
}

@Composable
internal fun NewTableDialog(taken: List<String>, onDismiss: () -> Unit, onDone: suspend (String, List<NewColumn>) -> String?) {
    var name by remember { mutableStateOf("") }
    val columns = remember { mutableStateListOf(NewColumn("", NewColumnType.TEXT)) }
    val nameGood = DbShape.goodName(name, taken)
    fun good(i: Int) = DbShape.goodName(columns[i].name, columns.filterIndexed { k, _ -> k != i }.map { it.name.trim() })
    val ready = nameGood && columns.indices.all(::good)
    ShapeDialog(
        R.string.db_new_table, ready, name.isNotEmpty() && columns.all { it.name.isNotEmpty() }, onDismiss,
        { onDone(name.trim(), columns.map { it.copy(name = it.name.trim()) }) },
    ) {
        NameField(R.string.db_table_name, name, name.isNotEmpty() && !nameGood) { name = it }
        columns.forEachIndexed { i, c ->
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                NameField(R.string.db_column_name, c.name, c.name.isNotEmpty() && !good(i), Modifier.weight(1f)) { columns[i] = c.copy(name = it) }
                if (columns.size > 1) IconButton(onClick = { columns.removeAt(i) }) { Icon(Icons.Filled.Delete, stringResource(R.string.action_remove)) }
            }
            TypeChips(c.type) { columns[i] = columns[i].copy(type = it) }
        }
        TextButton(onClick = { columns.add(NewColumn("", NewColumnType.TEXT)) }) { Text(stringResource(R.string.db_add_column)) }
    }
}
