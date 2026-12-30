package com.allfiles.app.ui.viewers.office

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** The colours the Word, Excel and PowerPoint editors offer ("RRGGBB" and their names). */
val OFFICE_COLORS = listOf(
    "000000" to R.string.color_black, "7F7F7F" to R.string.color_gray, "C00000" to R.string.color_dark_red, "FF0000" to R.string.color_red,
    "ED7D31" to R.string.color_orange, "FFC000" to R.string.color_gold, "FFFF00" to R.string.color_yellow, "92D050" to R.string.color_light_green,
    "00B050" to R.string.color_green, "00B0F0" to R.string.color_light_blue, "0070C0" to R.string.color_blue, "7030A0" to R.string.color_purple,
    "F4B6D2" to R.string.color_pink, "DDEBF7" to R.string.color_pale_blue, "E2EFDA" to R.string.color_pale_green, "FFFFFF" to R.string.color_white,
)

val OFFICE_SIZES = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 32, 36, 48, 60, 72)

/** A toolbar button that opens a grid of colours; the first choice takes the colour away. */
@Composable
fun ColorButton(icon: ImageVector, label: Int, current: String?, enabled: Boolean = true, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { open = true }) {
            Icon(icon, contentDescription = stringResource(label), tint = colorOf(current) ?: androidx.compose.material3.LocalContentColor.current)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.color_default)) }, onClick = { onPick(null); open = false })
            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in OFFICE_COLORS.chunked(4)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((hex, name) in row) {
                        val description = stringResource(name)
                        Box(
                            Modifier.size(44.dp).background(Color(0xFF000000 or hex.toLong(16)), CircleShape)
                                .border(if (hex == current) 3.dp else 1.dp, if (hex == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                                .semantics { contentDescription = description }
                                .clickable { onPick(hex); open = false },
                        )
                    }
                }
            }
        }
    }
}

/** A toolbar button that opens a list of font sizes. */
@Composable
fun SizeButton(current: Float?, enabled: Boolean = true, onPick: (Float?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(enabled = enabled, onClick = { open = true }) {
            Text(current?.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() } ?: stringResource(R.string.format_size))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.format_size_default)) }, onClick = { onPick(null); open = false })
            for (s in OFFICE_SIZES) DropdownMenuItem(text = { Text(s.toString()) }, onClick = { onPick(s.toFloat()); open = false })
        }
    }
}

/** Asks for the number of rows and columns of a new table. */
@Composable
fun TableSizeDialog(onDismiss: () -> Unit, onOk: (Int, Int) -> Unit) {
    var rows by remember { mutableStateOf("3") }
    var cols by remember { mutableStateOf("3") }
    val r = rows.toIntOrNull()?.takeIf { it in 1..100 }
    val c = cols.toIntOrNull()?.takeIf { it in 1..20 }
    val keys = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.insert_table)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(rows, { rows = it }, label = { Text(stringResource(R.string.table_rows)) }, isError = r == null, singleLine = true, keyboardOptions = keys)
                OutlinedTextField(cols, { cols = it }, label = { Text(stringResource(R.string.table_columns)) }, isError = c == null, singleLine = true, keyboardOptions = keys)
            }
        },
        confirmButton = { TextButton(enabled = r != null && c != null, onClick = { onOk(r!!, c!!) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Returns a function that lets the user pick a photo and hands it over ready for an Office file. */
@Composable
fun rememberPicturePicker(onPicture: (ByteArray, String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current = androidx.compose.runtime.rememberUpdatedState(onPicture)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { officePicture(context, uri) } }
                .onSuccess { (bytes, mime) -> current.value(bytes, mime) }
                .onFailure { Toast.makeText(context, R.string.error_image_open, Toast.LENGTH_LONG).show() }
        }
    }
    return { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

/** The picture as PNG (when it has see-through parts) or JPEG: Office can't show HEIC or WebP. Turned upright, at most 2000 pixels wide. */
private fun officePicture(context: Context, uri: Uri): Pair<ByteArray, String> {
    val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > 2000) {
            val s = 2000f / longest
            decoder.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
        }
    }
    val out = ByteArrayOutputStream()
    val png = bmp.hasAlpha()
    bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
    return out.toByteArray() to if (png) "image/png" else "image/jpeg"
}
