package com.allfiles.app.ui.viewers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.allfiles.app.R
import com.allfiles.app.files.HexBuffer
import kotlinx.coroutines.launch

private val HEX_DIGITS = "0123456789ABCDEF".toCharArray()

private fun hex2(b: Byte): String {
    val v = b.toInt() and 0xFF
    return "${HEX_DIGITS[v shr 4]}${HEX_DIGITS[v and 0xF]}"
}

private fun printable(b: Byte): Char {
    val v = b.toInt() and 0xFF
    return if (v in 0x20..0x7E) v.toChar() else '.'
}

/** The hex editor: tap a byte to change, insert or delete bytes; changed bytes are highlighted. */
@Composable
fun HexEditor(vm: HexViewModel) {
    val buf = vm.buffer ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val list = rememberLazyListState()
    var selected by remember { mutableIntStateOf(-1) }
    var editAt by remember { mutableIntStateOf(-1) }
    var gotoOpen by remember { mutableStateOf(false) }
    var findOpen by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val perRow = if (maxWidth < 600.dp) 8 else 16
        val size = buf.size
        val rowCount = size / perRow + 1 // one more row so bytes can be added at the end

        fun jumpTo(offset: Int) {
            selected = offset
            scope.launch { list.animateScrollToItem((offset / perRow).coerceAtLeast(0)) }
        }

        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::undo, enabled = buf.canUndo) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.action_undo))
                }
                IconButton(onClick = vm::redo, enabled = buf.canRedo) {
                    Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.action_redo))
                }
                Text(
                    stringResource(R.string.hex_size, size.toLong()),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                IconButton(onClick = { gotoOpen = true }) {
                    Icon(Icons.Filled.Pin, contentDescription = stringResource(R.string.hex_go_to))
                }
                IconButton(onClick = { findOpen = true }) {
                    Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.action_find))
                }
            }
            Text(
                stringResource(R.string.hex_edit_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            HorizontalDivider()
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
                items(rowCount) { row ->
                    vm.version // redraw this row after every change
                    val start = row * perRow
                    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Integer.toHexString(start).uppercase().padStart(8, '0'),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(64.dp),
                        )
                        for (k in 0 until perRow) {
                            val i = start + k
                            when {
                                i < size -> ByteCell(
                                    text = hex2(buf[i]),
                                    changed = buf.isChanged(i),
                                    selected = i == selected,
                                    onClick = { selected = i; editAt = i },
                                )
                                i == size -> Box(
                                    Modifier.width(26.dp).height(28.dp).clickable { selected = i; editAt = i },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.hex_add_at_end), modifier = Modifier.padding(2.dp)) }
                                else -> Box(Modifier.width(26.dp))
                            }
                        }
                        val ascii = buildString { for (k in 0 until perRow) { val i = start + k; if (i < size) append(printable(buf[i])) } }
                        Text(ascii, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
                    }
                }
            }
        }

        if (editAt >= 0) {
            ByteDialog(
                offset = editAt,
                current = if (editAt < size) buf[editAt] else null,
                onDismiss = { editAt = -1 },
                onOverwrite = { bytes -> vm.overwrite(editAt, bytes); editAt = -1 },
                onInsert = { bytes -> vm.insert(editAt, bytes); editAt = -1 },
                onDelete = { count -> vm.delete(editAt, count); editAt = -1 },
            )
        }
        if (gotoOpen) {
            OffsetDialog(size, onDismiss = { gotoOpen = false }) { gotoOpen = false; jumpTo(it) }
        }
        if (findOpen) {
            FindBytesDialog(onDismiss = { findOpen = false }) { pattern ->
                findOpen = false
                val from = if (selected >= 0) selected + 1 else 0
                var at = buf.find(pattern, from)
                if (at < 0 && from > 0) at = buf.find(pattern, 0)
                if (at < 0) android.widget.Toast.makeText(context, R.string.find_none, android.widget.Toast.LENGTH_SHORT).show()
                else jumpTo(at)
            }
        }
    }
}

@Composable
private fun ByteCell(text: String, changed: Boolean, selected: Boolean, onClick: () -> Unit) {
    val bg = when {
        selected -> MaterialTheme.colorScheme.primary
        changed -> MaterialTheme.colorScheme.tertiaryContainer
        else -> androidx.compose.ui.graphics.Color.Transparent
    }
    val fg = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        changed -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Box(
        Modifier.width(26.dp).height(28.dp).background(bg, MaterialTheme.shapes.extraSmall).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = fg) }
}

/** Change / insert / delete bytes at one offset. The value can be typed as hex ("41 42") or as text. */
@Composable
private fun ByteDialog(
    offset: Int, current: Byte?, onDismiss: () -> Unit,
    onOverwrite: (ByteArray) -> Unit, onInsert: (ByteArray) -> Unit, onDelete: (Int) -> Unit,
) {
    var asText by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(current?.let { hex2(it) } ?: "") }
    var deleteCount by remember { mutableStateOf("1") }
    val bytes: ByteArray? = if (asText) value.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8) else HexBuffer.parseHex(value)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hex_offset_title, Integer.toHexString(offset).uppercase(), offset)) },
        text = {
            Column {
                current?.let {
                    val v = it.toInt() and 0xFF
                    Text(stringResource(R.string.hex_current, hex2(it), v, printable(it).toString()), style = MaterialTheme.typography.bodyMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = !asText, onClick = { asText = false; value = "" }, label = { Text("HEX") })
                    Box(Modifier.width(8.dp))
                    FilterChip(selected = asText, onClick = { asText = true; value = "" }, label = { Text(stringResource(R.string.hex_as_text)) })
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    isError = value.isNotEmpty() && bytes == null,
                    label = { Text(stringResource(if (asText) R.string.hex_value_text else R.string.hex_value_hex)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    TextButton(enabled = bytes != null, onClick = { bytes?.let(onOverwrite) }) { Text(stringResource(R.string.hex_overwrite)) }
                    TextButton(enabled = bytes != null, onClick = { bytes?.let(onInsert) }) { Text(stringResource(R.string.hex_insert_before)) }
                }
                if (current != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = deleteCount,
                            onValueChange = { v -> deleteCount = v.filter { it.isDigit() }.take(8) },
                            singleLine = true,
                            label = { Text(stringResource(R.string.hex_count)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(110.dp),
                        )
                        TextButton(
                            enabled = (deleteCount.toIntOrNull() ?: 0) > 0,
                            onClick = { onDelete(deleteCount.toIntOrNull() ?: 1) },
                        ) { Text(stringResource(R.string.hex_delete_bytes), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun OffsetDialog(size: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    // Accepts hex ("0x1F", "1F") or decimal with a leading "#" ("#31").
    val offset = text.trim().let { t ->
        when {
            t.startsWith("#") -> t.drop(1).toIntOrNull()
            else -> t.removePrefix("0x").removePrefix("0X").toIntOrNull(16)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.hex_go_to)) },
        text = {
            Column {
                Text(stringResource(R.string.hex_go_to_hint), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
            }
        },
        confirmButton = { TextButton(enabled = offset != null && offset in 0..size, onClick = { onGo(offset!!) }) { Text(stringResource(R.string.action_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun FindBytesDialog(onDismiss: () -> Unit, onFind: (ByteArray) -> Unit) {
    var asText by remember { mutableStateOf(true) }
    var value by remember { mutableStateOf("") }
    val bytes = if (asText) value.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8) else HexBuffer.parseHex(value)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.action_find)) },
        text = {
            Column {
                Row {
                    FilterChip(selected = asText, onClick = { asText = true }, label = { Text(stringResource(R.string.hex_as_text)) })
                    Box(Modifier.width(8.dp))
                    FilterChip(selected = !asText, onClick = { asText = false }, label = { Text("HEX") })
                }
                OutlinedTextField(
                    value = value, onValueChange = { value = it }, singleLine = true,
                    isError = value.isNotEmpty() && bytes == null,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Start),
                )
            }
        },
        confirmButton = { TextButton(enabled = bytes != null, onClick = { bytes?.let(onFind) }) { Text(stringResource(R.string.find_next)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
