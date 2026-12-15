package com.allfiles.app.ui.organize

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.KindTile

/** Colours offered for tags and folders. */
val ORGANIZE_COLORS = listOf(
    0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5, 0xFF5E35B1, 0xFFD81B60, 0xFF6D4C41, 0xFF757575,
).map { it.toInt() }

/**
 * Locked files and the secret folder stay unlocked until the app goes to the background (screen off, another
 * app, Home): then everything locks again.
 */
object LockSession {
    private val unlocked = HashSet<String>()

    @Volatile var vaultOpen = false

    fun isUnlocked(uri: String) = synchronized(unlocked) { uri in unlocked }
    fun unlock(uri: String) = synchronized(unlocked) { unlocked.add(uri) }

    fun lockAll() {
        synchronized(unlocked) { unlocked.clear() }
        vaultOpen = false
    }

    /** Call once at start-up. */
    fun install() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = lockAll()
        })
    }
}

/** Adds a file from a library folder to Recents (privately in private mode) and returns its recent id. */
suspend fun openLibraryFile(context: Context, uri: String): Long {
    val c = context.appContainer
    return c.recents.addPicked(uri.toUri(), hidden = c.settings.privateModeNow())
}

/** One file in a list: type icon, name, a line of details; selectable in selection mode. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileRow(
    name: String,
    kind: Kind,
    details: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    extra: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (selected != null) {
                Checkbox(checked = selected, onCheckedChange = { onClick() })
            }
            KindTile(kind, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
                )
                Text(
                    details, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (extra != null) {
                    Text(
                        extra, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            trailing?.invoke()
        }
    }
}

/** A small coloured label. */
@Composable
fun ColorDot(color: Int, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(color)))
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ColorChooser(selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ORGANIZE_COLORS.forEach { c ->
            Box(
                Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                    .then(if (c == selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                    .clickable { onSelect(c) },
                contentAlignment = Alignment.Center,
            ) { if (c == selected) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) }
        }
    }
}

/** Asks for a name (and optionally a colour). [validate] returns an error message resource or null. */
@Composable
fun NameDialog(
    title: String,
    initial: String = "",
    initialColor: Int? = null,
    confirm: String,
    validate: (String) -> Int? = { if (it.isBlank()) R.string.name_empty else null },
    onDismiss: () -> Unit,
    onDone: (name: String, color: Int) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    var color by remember { mutableStateOf(initialColor ?: ORGANIZE_COLORS[5]) }
    val error = if (name == initial && initial.isEmpty()) null else validate(name.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(120) }, singleLine = true,
                    isError = error != null,
                    supportingText = error?.let { { Text(stringResource(it)) } },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (initialColor != null) ColorChooser(color) { color = it }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && validate(name.trim()) == null, onClick = { onDone(name.trim(), color) }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Asks for a password, twice when [confirmTwice] (when adding one). */
@Composable
fun PasswordDialog(title: String, message: String, confirmTwice: Boolean, error: String?, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val mismatch = confirmTwice && pw2.isNotEmpty() && pw != pw2
    val tooShort = confirmTwice && pw.isNotEmpty() && pw.length < 4
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, style = MaterialTheme.typography.bodyMedium)
                val transform = if (show) VisualTransformation.None else PasswordVisualTransformation()
                val eye: @Composable () -> Unit = {
                    IconButton(onClick = { show = !show }) {
                        Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, contentDescription = stringResource(if (show) R.string.password_hide else R.string.password_show))
                    }
                }
                OutlinedTextField(
                    value = pw, onValueChange = { pw = it }, singleLine = true, label = { Text(stringResource(R.string.password_label)) },
                    visualTransformation = transform, trailingIcon = eye,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = tooShort || error != null,
                    supportingText = when {
                        tooShort -> { { Text(stringResource(R.string.password_too_short)) } }
                        error != null -> { { Text(error) } }
                        else -> null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (confirmTwice) {
                    OutlinedTextField(
                        value = pw2, onValueChange = { pw2 = it }, singleLine = true, label = { Text(stringResource(R.string.password_again)) },
                        visualTransformation = transform,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        isError = mismatch,
                        supportingText = if (mismatch) { { Text(stringResource(R.string.password_mismatch)) } } else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(R.string.password_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = pw.isNotEmpty() && (!confirmTwice || (pw == pw2 && pw.length >= 4)),
                onClick = { onDone(pw) },
            ) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** A short "N files" style line with sizes. */
fun countLine(context: Context, count: Int, bytes: Long): String =
    context.resources.getQuantityString(R.plurals.files_count, count, count) + " · " + com.allfiles.app.ui.common.formatSize(context, bytes)

/** For choosing several things at once. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(items: List<T>, label: (T) -> String, color: (T) -> Int?, selected: (T) -> Boolean, onToggle: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { item ->
            androidx.compose.material3.FilterChip(
                selected = selected(item),
                onClick = { onToggle(item) },
                label = { Text(label(item), style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content)) },
                leadingIcon = color(item)?.let { c -> { ColorDot(c) } },
            )
        }
    }
}
