package com.allfiles.app.ui.viewers.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.convert.Blocks
import com.allfiles.app.files.pdf.PdfPages

private fun path(points: List<Offset>) = Path().apply {
    points.forEachIndexed { i, p ->
        if (i == 0) moveTo(p.x, p.y)
        else { val q = points[i - 1]; quadraticTo(q.x, q.y, (p.x + q.x) / 2, (p.y + q.y) / 2) }
    }
    points.last().let { lineTo(it.x + 0.1f, it.y) }
}

/** A white pad to sign on. Gives the signature as a see-through picture, cut to its size. */
@Composable
internal fun SignatureDialog(onDismiss: () -> Unit, onDone: (Bitmap) -> Unit) {
    val lines = remember { mutableStateListOf<List<Offset>>() }
    var color by remember { mutableIntStateOf(TEXT_COLORS[0]) }
    val pen = with(LocalDensity.current) { 3.dp.toPx() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_sign)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pdf_sign_hint), style = MaterialTheme.typography.bodySmall)
                Canvas(
                    Modifier.fillMaxWidth().height(180.dp).background(Color.White).border(1.dp, MaterialTheme.colorScheme.outline).pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            lines.add(listOf(down.position))
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val p = Offset(change.position.x.coerceIn(0f, size.width.toFloat()), change.position.y.coerceIn(0f, size.height.toFloat()))
                                lines[lines.lastIndex] = lines.last() + p
                            }
                        }
                    },
                ) { for (l in lines) drawPath(path(l), Color(color), style = Stroke(pen, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Colors(color) { color = it }
                    TextButton(enabled = lines.isNotEmpty(), onClick = { lines.clear() }) { Text(stringResource(R.string.action_clear)) }
                }
            }
        },
        confirmButton = { TextButton(enabled = lines.isNotEmpty(), onClick = { onDone(signature(lines.toList(), color, pen)) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun signature(lines: List<List<Offset>>, color: Int, pen: Float): Bitmap {
    val all = lines.flatten()
    val left = all.minOf { it.x } - pen
    val top = all.minOf { it.y } - pen
    val w = all.maxOf { it.x } + pen - left
    val h = all.maxOf { it.y } + pen - top
    val k = (1200f / maxOf(w, h)).coerceIn(1f, 3f)
    val bmp = Bitmap.createBitmap((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.scale(k, k)
    canvas.translate(-left, -top)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeWidth = pen; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    for (l in lines) canvas.drawPath(path(l).asAndroidPath(), paint)
    return bmp
}

@Composable
private fun Colors(current: Int, onPick: (Int) -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    TEXT_COLORS.forEach { c ->
        Box(
            Modifier.size(32.dp).background(Color(c), CircleShape)
                .border(if (c == current) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape).clickable { onPick(c) },
        )
    }
}

/** Which pages go into a new PDF. */
@Composable
internal fun PagesDialog(pages: Int, selected: Int, onDismiss: () -> Unit, onDone: (List<IntRange>, String) -> Unit) {
    var text by remember { mutableStateOf((selected + 1).toString()) }
    val ranges = Blocks.parseRanges(text, pages)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_save_pages)) },
        text = {
            OutlinedTextField(text, { text = it }, singleLine = true, isError = ranges.isNullOrEmpty(), label = { Text(stringResource(R.string.pdf_save_pages_hint)) }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = { TextButton(enabled = !ranges.isNullOrEmpty(), onClick = { onDone(ranges!!, "pages " + text.filter { it.isDigit() || it in "-, " }.trim()) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
internal fun NumbersDialog(pages: Int, onDismiss: () -> Unit, onDone: (PdfPages.NumberPlace, Int, Int, Boolean) -> Unit) {
    var top by remember { mutableStateOf(false) }
    var side by remember { mutableStateOf(0.5f) }
    var first by remember { mutableStateOf("1") }
    var start by remember { mutableStateOf("1") }
    var total by remember { mutableStateOf(false) }
    val f = first.toIntOrNull()?.takeIf { it in 1..pages }
    val s = start.toIntOrNull()?.takeIf { it in 0..99999 }
    val keys = KeyboardOptions(keyboardType = KeyboardType.Number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_number_pages)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!top, { top = false }, label = { Text(stringResource(R.string.pdf_number_bottom)) })
                    FilterChip(top, { top = true }, label = { Text(stringResource(R.string.pdf_number_top)) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((v, name) in listOf(0f to R.string.align_left, 0.5f to R.string.align_center, 1f to R.string.align_right)) FilterChip(side == v, { side = v }, label = { Text(stringResource(name)) })
                }
                OutlinedTextField(first, { first = it }, label = { Text(stringResource(R.string.pdf_number_first)) }, isError = f == null, singleLine = true, keyboardOptions = keys)
                OutlinedTextField(start, { start = it }, label = { Text(stringResource(R.string.pdf_number_start)) }, isError = s == null, singleLine = true, keyboardOptions = keys)
                Check(total, stringResource(R.string.pdf_number_total)) { total = it }
            }
        },
        confirmButton = { TextButton(enabled = f != null && s != null, onClick = { onDone(PdfPages.NumberPlace(top, side), f!! - 1, s!!, total) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
internal fun WatermarkDialog(onDismiss: () -> Unit, onDone: (String, Int, Boolean) -> Unit) {
    var text by remember { mutableStateOf("") }
    var color by remember { mutableIntStateOf(TEXT_COLORS[0]) }
    var diagonal by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_watermark)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it }, label = { Text(stringResource(R.string.pdf_text_label)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), modifier = Modifier.fillMaxWidth(),
                )
                Colors(color) { color = it }
                Check(diagonal, stringResource(R.string.pdf_watermark_diagonal)) { diagonal = it }
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onDone(text.trim(), color, diagonal) }) { Text(stringResource(R.string.action_ok)) } },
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
