package com.allfiles.app.ui.file

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.ai.ChatInfo
import com.allfiles.app.ui.common.formatDate

/** The file's earlier conversations: tap one to go on with it, or rename / delete it. */
@Composable
internal fun EarlierChatsDialog(session: ChatSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var renaming by remember { mutableStateOf<ChatInfo?>(null) }
    var deleting by remember { mutableStateOf<ChatInfo?>(null) }
    val untitled = stringResource(R.string.ai_chat_untitled)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_chat_earlier)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(session.earlier, key = { it.id }) { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { session.openChat(c.id); onDismiss() }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.title.ifEmpty { untitled }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content))
                            Text(formatDate(context, c.time), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { renaming = c }) { Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.ai_chat_rename)) }
                        IconButton(onClick = { deleting = c }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.ai_chat_delete)) }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
    renaming?.let { c ->
        var name by remember(c.id) { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.ai_chat_rename)) },
            text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) },
            confirmButton = { TextButton(onClick = { session.renameChat(c.id, name); renaming = null }, enabled = name.isNotBlank()) { Text(stringResource(R.string.action_ok)) } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.ai_chat_delete)) },
            text = { Text(stringResource(R.string.ai_chat_delete_confirm, c.title.ifEmpty { untitled })) },
            confirmButton = { TextButton(onClick = { session.deleteChat(c.id); deleting = null; if (session.earlier.size <= 1) onDismiss() }) { Text(stringResource(R.string.ai_chat_delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
