package com.allfiles.app.ui.viewers.image

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlipToFront
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.image.ImageLayers
import com.allfiles.app.files.image.Layer
import com.allfiles.app.files.image.LayerContent
import com.allfiles.app.files.image.ShapeKind
import kotlin.math.hypot

/** The movable things over the picture, with the picked one's frame and handles. */
@Composable
internal fun LayerCanvas(vm: ImageDocViewModel, interactive: Boolean) {
    val touch = with(LocalDensity.current) { 24.dp.toPx() }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().then(if (!interactive) Modifier else Modifier.pointerInput(vm) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                val p = down.position
                fun near(at: Pair<Float, Float>) = hypot(p.x - at.first, p.y - at.second) < touch
                val picked = vm.layers.getOrNull(vm.pickedLayer)
                val mode = when {
                    picked != null && near(turnHandle(picked, w, h, touch)) -> Mode.TURN
                    picked != null && near(sizeHandle(picked, w, h)) -> Mode.SIZE
                    else -> {
                        // The top one under the finger.
                        vm.pickedLayer = vm.layers.indices.lastOrNull { vm.layers[it].hit(p.x, p.y, w, h, touch / 2) } ?: -1
                        if (vm.pickedLayer < 0) return@awaitEachGesture
                        Mode.MOVE
                    }
                }
                down.consume()
                val start = vm.layers[vm.pickedLayer]
                val gesture = Any()
                vm.steps.split()
                var moved = false
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val q = change.position
                    if (!moved && hypot(q.x - p.x, q.y - p.y) < viewConfiguration.touchSlop) continue
                    moved = true
                    change.consume()
                    vm.changeLayer(gesture, when (mode) {
                        Mode.MOVE -> start.copy(x = (start.x + (q.x - p.x) / w).coerceIn(0f, 1f), y = (start.y + (q.y - p.y) / h).coerceIn(0f, 1f))
                        Mode.SIZE -> start.resizedTo(q.x, q.y, w, h)
                        Mode.TURN -> start.turnedTo(q.x, q.y, w, h)
                    })
                }
            }
        }),
    ) {
        drawIntoCanvas { c -> for (l in vm.layers) ImageLayers.draw(c.nativeCanvas, l, size.width, size.height) }
        val l = vm.layers.getOrNull(vm.pickedLayer)?.takeIf { interactive } ?: return@Canvas
        val side = minOf(size.width, size.height)
        fun at(x: Float, y: Float) = l.onPicture(x, y, size.width, size.height).let { Offset(it.first, it.second) }
        val dx = l.w * side / 2
        val dy = l.h * side / 2
        val corners = listOf(at(-dx, -dy), at(dx, -dy), at(dx, dy), at(-dx, dy))
        for (i in 0..3) {
            drawLine(Color.White, corners[i], corners[(i + 1) % 4], 3.dp.toPx())
            drawLine(accent, corners[i], corners[(i + 1) % 4], 1.5.dp.toPx())
        }
        val turn = turnHandle(l, size.width, size.height, touch).let { Offset(it.first, it.second) }
        drawLine(accent, at(0f, -dy), turn, 1.5.dp.toPx())
        for (h in listOf(turn, sizeHandle(l, size.width, size.height).let { Offset(it.first, it.second) })) {
            drawCircle(Color.White, 10.dp.toPx(), h)
            drawCircle(accent, 7.dp.toPx(), h)
        }
    }
}

private enum class Mode { MOVE, SIZE, TURN }

private fun isLine(l: Layer) = (l.content as? LayerContent.Shape)?.kind.let { it == ShapeKind.LINE || it == ShapeKind.ARROW }

private fun sizeHandle(l: Layer, w: Float, h: Float): Pair<Float, Float> = minOf(w, h).let { side -> l.onPicture(l.w * side / 2, if (isLine(l)) 0f else l.h * side / 2, w, h) }

/** Over the layer, or inside the picture's edge when there is no room for it. */
private fun turnHandle(l: Layer, w: Float, h: Float, touch: Float): Pair<Float, Float> =
    l.onPicture(0f, -l.h * minOf(w, h) / 2 - touch * 1.4f, w, h).let { it.first.coerceIn(touch / 2, w - touch / 2) to it.second.coerceIn(touch / 2, h - touch / 2) }

/** The colour, thickness, order and removal of the picked layer. */
@Composable
internal fun LayerPanel(vm: ImageDocViewModel) {
    val l = vm.layers.getOrNull(vm.pickedLayer) ?: return
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val color = when (val c = l.content) { is LayerContent.Text -> c.color; is LayerContent.Shape -> c.color; else -> null }
        if (color != null) Row(Modifier.horizontalScroll(rememberScrollState())) {
            ColorDots(color) { new ->
                vm.changeLayer(Any(), l.copy(content = when (val c = l.content) { is LayerContent.Text -> c.copy(color = new); is LayerContent.Shape -> c.copy(color = new); else -> c }))
            }
        }
        if (l.content is LayerContent.Shape && !l.content.filled) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(R.string.image_pen_thin, R.string.image_pen_medium, R.string.image_pen_thick).forEachIndexed { i, label ->
                FilterChip(selected = l.stroke == PEN_WIDTHS[i], onClick = { vm.changeLayer(Any(), l.copy(stroke = PEN_WIDTHS[i])) }, label = { Text(stringResource(label)) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ImgTool(Icons.Filled.Delete, R.string.layer_remove, true) { vm.removeLayer() }
            ImgTool(Icons.Filled.FlipToFront, R.string.layer_front, vm.pickedLayer < vm.layers.lastIndex) { vm.layerToFront() }
            ImgTool(Icons.Filled.Check, R.string.layer_done, true) { vm.pickedLayer = -1 }
        }
    }
}

@Composable
internal fun StraightenPanel(vm: ImageDocViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Slider(value = vm.straighten, onValueChange = { vm.straighten = Math.round(it * 2) / 2f }, valueRange = -45f..45f, modifier = Modifier.weight(1f))
            Text("${vm.straighten}°", modifier = Modifier.padding(start = 12.dp))
        }
        ConfirmRow(onCancel = { vm.straighten = 0f; vm.tool = ImageTool.NONE }, onApply = { vm.applyStraighten() })
    }
}

@Composable
internal fun ShapeDialog(onDismiss: () -> Unit, onDone: (Layer) -> Unit) {
    var kind by remember { mutableStateOf(ShapeKind.RECTANGLE) }
    var color by remember { mutableIntStateOf(PEN_COLORS[0]) }
    var width by remember { mutableFloatStateOf(PEN_WIDTHS[1]) }
    var filled by remember { mutableStateOf(false) }
    val line = kind == ShapeKind.LINE || kind == ShapeKind.ARROW
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_shape)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ShapeKind.RECTANGLE to R.string.shape_rectangle, ShapeKind.OVAL to R.string.shape_oval, ShapeKind.LINE to R.string.shape_line, ShapeKind.ARROW to R.string.shape_arrow).forEach { (k, label) ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(stringResource(label)) })
                    }
                }
                ColorDots(color) { color = it }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(R.string.image_pen_thin, R.string.image_pen_medium, R.string.image_pen_thick).forEachIndexed { i, label ->
                        FilterChip(selected = width == PEN_WIDTHS[i], onClick = { width = PEN_WIDTHS[i] }, label = { Text(stringResource(label)) })
                    }
                }
                if (!line) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(filled, { filled = it })
                    Text(stringResource(R.string.shape_filled))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(Layer(LayerContent.Shape(kind, color, filled && !line), 0.5f, 0.5f, 0.5f, if (line) 0.06f else 0.35f, stroke = width)) }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
