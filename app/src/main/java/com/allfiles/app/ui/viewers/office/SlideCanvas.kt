package com.allfiles.app.ui.viewers.office

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.allfiles.app.R
import com.allfiles.app.files.office.CellAlign
import com.allfiles.app.files.office.DocLook
import com.allfiles.app.files.office.ImageSize
import com.allfiles.app.files.office.SlideRect
import com.allfiles.app.files.office.SlideShapeModel
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.files.office.TextLook
import com.allfiles.app.ui.viewers.UndoRedoButtons

/** One slide as a drawing: its texts, pictures and tables can be moved, resized, formatted, added and removed. */
@Composable
internal fun SlideCanvas(vm: SlidesDocViewModel, s: Int, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val slide = vm.slides[s]
    var picked by remember(s) { mutableStateOf<Int?>(null) }
    var addText by remember { mutableStateOf(false) }
    val item = picked?.let { slide.shapes.getOrNull(it) }
    fun op(op: SlidesIO.ShapeOp, after: () -> Unit = {}) =
        vm.shapeOp(s, op) { ok -> if (ok) after() else Toast.makeText(context, R.string.slide_op_failed, Toast.LENGTH_LONG).show() }
    fun format(change: (TextLook) -> TextLook) { picked?.let { op(SlidesIO.ShapeOp.Format(it, change)) } }
    val pick = rememberPicturePicker { bytes, mime ->
        // In the middle, half as wide or high as the slide.
        val (w, h) = ImageSize.of(bytes) ?: (4 to 3)
        val k = minOf(slide.width / 2 / w, slide.height / 2 / h)
        val rect = SlideRect((slide.width - w * k) / 2, (slide.height - h * k) / 2, w * k, h * k)
        op(SlidesIO.ShapeOp.AddPicture(bytes, mime, rect)) { picked = vm.slides[s].shapes.lastIndex }
    }

    Column(Modifier.fillMaxSize()) {
        val on = !vm.busy
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) }
            UndoRedoButtons(vm.steps.canUndo && on, vm.steps.canRedo && on, { picked = null; vm.steps.undo() }, { picked = null; vm.steps.redo() })
            IconButton(enabled = on, onClick = { addText = true }) { Icon(Icons.Filled.TextFields, contentDescription = stringResource(R.string.slide_add_text)) }
            IconButton(enabled = on, onClick = pick) { Icon(Icons.Filled.Image, contentDescription = stringResource(R.string.insert_picture)) }
            IconButton(enabled = on && item != null, onClick = { picked?.let { i -> picked = null; op(SlidesIO.ShapeOp.Delete(i)) } }) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.slide_remove_item))
            }
        }
        val look = item?.look
        if (look != null) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun toggle(icon: ImageVector, label: Int, checked: Boolean, change: (TextLook) -> TextLook) =
                FilledIconToggleButton(checked = checked, enabled = on, onCheckedChange = { format(change) }) { Icon(icon, contentDescription = stringResource(label)) }
            toggle(Icons.Filled.FormatBold, R.string.format_bold, look.bold) { it.copy(bold = !it.bold) }
            toggle(Icons.Filled.FormatItalic, R.string.format_italic, look.italic) { it.copy(italic = !it.italic) }
            toggle(Icons.Filled.FormatUnderlined, R.string.format_underline, look.underline) { it.copy(underline = !it.underline) }
            SizeButton(look.size, enabled = on) { size -> format { it.copy(size = size) } }
            ColorButton(Icons.Filled.FormatColorText, R.string.format_color, look.color, enabled = on) { c -> format { it.copy(color = c) } }
            toggle(Icons.AutoMirrored.Filled.FormatAlignLeft, R.string.align_left, look.align == CellAlign.LEFT) { it.copy(align = CellAlign.LEFT) }
            toggle(Icons.Filled.FormatAlignCenter, R.string.align_center, look.align == CellAlign.CENTER) { it.copy(align = CellAlign.CENTER) }
            toggle(Icons.AutoMirrored.Filled.FormatAlignRight, R.string.align_right, look.align == CellAlign.RIGHT) { it.copy(align = CellAlign.RIGHT) }
        }
        if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.slide_arrange_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        // Places are counted from the left, whatever the app's language is.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                val scale = minOf(maxWidth.value / slide.width, maxHeight.value / slide.height) // dp for each point
                Box(
                    Modifier.size((slide.width * scale).dp, (slide.height * scale).dp).clipToBounds()
                        .background(MaterialTheme.colorScheme.surface).border(1.dp, MaterialTheme.colorScheme.outline)
                        .clickable(remember { MutableInteractionSource() }, indication = null) { picked = null },
                ) {
                    slide.shapes.forEachIndexed { i, shape ->
                        if (shape.rect != null) Item(vm, s, i, shape, scale, picked == i, onPick = { picked = i }) { rect -> op(SlidesIO.ShapeOp.Place(i, rect)) }
                    }
                }
            }
        }
    }

    if (addText) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addText = false },
            title = { Text(stringResource(R.string.slide_add_text)) },
            text = { OutlinedTextField(text, { text = it }, textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(enabled = text.isNotBlank() && !vm.busy, onClick = {
                    addText = false
                    val rect = SlideRect(slide.width * 0.2f, slide.height * 0.4f, slide.width * 0.6f, 28f * (text.count { it == '\n' } + 1) + 8)
                    op(SlidesIO.ShapeOp.AddText(text, rect)) { picked = vm.slides[s].shapes.lastIndex }
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { addText = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun Item(vm: SlidesDocViewModel, s: Int, i: Int, shape: SlideShapeModel, scale: Float, picked: Boolean, onPick: () -> Unit, onPlace: (SlideRect) -> Unit) {
    val file = shape.rect ?: return
    // While dragging, and until the changed file is read back, the place on screen is this one.
    var place by remember(vm.slides, i) { mutableStateOf(file) }
    val density = LocalDensity.current.density
    val drop by rememberUpdatedState { if (place != file) onPlace(place) }
    val color = MaterialTheme.colorScheme.primary
    val name = stringResource(when (shape.kind) {
        SlideShapeModel.Kind.TEXT -> R.string.slide_item_text
        SlideShapeModel.Kind.PICTURE -> R.string.slide_item_picture
        SlideShapeModel.Kind.TABLE -> R.string.slide_item_table
        SlideShapeModel.Kind.OTHER -> R.string.slide_item_other
    })
    Box(
        Modifier.offset((place.x * scale).dp, (place.y * scale).dp).size((place.w * scale).coerceAtLeast(12f).dp, (place.h * scale).coerceAtLeast(12f).dp)
            .rotate(shape.rotation)
            .border(if (picked) 2.dp else 0.5.dp, if (picked) color else MaterialTheme.colorScheme.outlineVariant)
            .semantics { contentDescription = name }
            .clickable(onClick = onPick)
            .then(if (!picked || vm.busy) Modifier else Modifier.pointerInput(vm.slides, i, scale) {
                // The drag comes in the turned shape's own directions.
                val turn = Math.toRadians(shape.rotation.toDouble())
                detectDragGestures(onDragEnd = { drop() }) { change, d ->
                    change.consume()
                    val dx = (d.x * kotlin.math.cos(turn) - d.y * kotlin.math.sin(turn)).toFloat()
                    val dy = (d.x * kotlin.math.sin(turn) + d.y * kotlin.math.cos(turn)).toFloat()
                    place = place.copy(x = place.x + dx / density / scale, y = place.y + dy / density / scale)
                }
            }),
    ) {
        when (shape.kind) {
            SlideShapeModel.Kind.TEXT -> {
                val look = shape.look ?: TextLook()
                val text = shape.box?.let { vm.textOf(s, it) }.orEmpty()
                val size = ((look.size ?: 18f) * scale).coerceIn(4f, 200f)
                Text(
                    text.ifEmpty { stringResource(R.string.slide_text_hint) },
                    color = colorOf(look.color) ?: if (text.isEmpty()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content).merge(DocLook(look.bold, look.italic, look.underline).span())
                        .copy(fontSize = with(LocalDensity.current) { size.dp.toSp() }, lineHeight = with(LocalDensity.current) { (size * 1.2f).dp.toSp() }),
                    textAlign = when (look.align) { CellAlign.LEFT -> TextAlign.Left; CellAlign.CENTER -> TextAlign.Center; CellAlign.RIGHT -> TextAlign.Right; null -> null },
                    modifier = Modifier.fillMaxWidth().padding((4 * scale).dp),
                )
            }
            SlideShapeModel.Kind.PICTURE -> shape.picture?.let { AsyncImage(it.bytes, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            SlideShapeModel.Kind.TABLE -> Column(Modifier.fillMaxSize()) {
                val rows = shape.table?.let { vm.slides[s].tables.getOrNull(it) }.orEmpty()
                rows.forEachIndexed { r, row ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        for (c in row.indices) Text(
                            vm.cellText(s, shape.table!!, r, c), maxLines = 1,
                            fontSize = with(LocalDensity.current) { (12 * scale).coerceAtLeast(4f).dp.toSp() },
                            modifier = Modifier.weight(1f).height((place.h * scale / rows.size).dp).border(0.5.dp, MaterialTheme.colorScheme.outline).padding(1.dp),
                        )
                    }
                }
            }
            SlideShapeModel.Kind.OTHER -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)))
        }
        if (picked && !vm.busy) {
            val label = stringResource(R.string.slide_resize)
            Box(
                Modifier.align(Alignment.BottomEnd).size(32.dp).semantics { contentDescription = label }.pointerInput(vm.slides, i, scale) {
                    detectDragGestures(onDragEnd = { drop() }) { change, d ->
                        change.consume()
                        val w = (place.w + d.x / density / scale).coerceAtLeast(10f)
                        // A picture keeps its shape.
                        val h = if (shape.kind == SlideShapeModel.Kind.PICTURE) w * file.h / file.w.coerceAtLeast(1f) else (place.h + d.y / density / scale).coerceAtLeast(10f)
                        place = place.copy(w = w, h = h)
                    }
                },
                contentAlignment = Alignment.BottomEnd,
            ) { Box(Modifier.size(18.dp).background(color, CircleShape).border(2.dp, Color.White, CircleShape)) }
        }
    }
}
