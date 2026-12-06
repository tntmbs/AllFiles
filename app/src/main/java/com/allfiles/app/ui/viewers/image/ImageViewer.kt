package com.allfiles.app.ui.viewers.image

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.allfiles.app.R
import com.allfiles.app.files.image.CropRect
import com.allfiles.app.files.image.ImageFormat
import com.allfiles.app.files.image.ImageOp
import com.allfiles.app.files.image.ImageOps
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pictures bigger than this are scaled down for editing (phones run out of memory otherwise). */
private const val MAX_EDIT_PIXELS = 24_000_000L

class ImageDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val originalFormat = ImageFormat.forExtension(file.type.extension)

    /** Bumped after saving so the viewer reloads the picture instead of showing the cached one. */
    var version by mutableIntStateOf(0)
        private set

    var loadingEdit by mutableStateOf(false)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var downscaled by mutableStateOf(false)
        private set
    var format by mutableStateOf(originalFormat ?: ImageFormat.JPG)
    var cropping by mutableStateOf(false)
    var crop by mutableStateOf(CropRect.FULL)

    private var base: Bitmap? = null
    private val ops = ArrayList<ImageOp>()
    private var opCount by mutableIntStateOf(0)
    private var editingState by mutableStateOf(false)

    private suspend fun decode(): Bitmap = withContext(Dispatchers.IO) {
        val source = ImageDecoder.createSource(getApplication<Application>().contentResolver, file.readUri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val pixels = info.size.width.toLong() * info.size.height
            if (pixels > MAX_EDIT_PIXELS) {
                val scale = kotlin.math.sqrt(MAX_EDIT_PIXELS.toDouble() / pixels)
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                downscaled = true
            }
        }
    }

    fun add(op: ImageOp) {
        ops.add(op)
        opCount = ops.size
        render()
    }

    fun applyCrop() {
        cropping = false
        if (!crop.isFull) add(ImageOp.Crop(crop))
        crop = CropRect.FULL
    }

    private fun render() {
        val b = base ?: return
        val list = ops.toList()
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.Default) { ImageOps.apply(b, list) } }.getOrNull()
            if (result != null) preview = result else errorRes = R.string.error_image_edit
        }
    }

    // ---------------------------------------------------------------- DocumentHost

    override val canEdit: Boolean get() = file.type.canEdit
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = editingState && (opCount > 0 || format != originalFormat)
    override val canOverwrite: Boolean get() = format == originalFormat

    override fun copyTarget(name: String, mime: String?): Pair<String, String> {
        val stem = if ('.' in name) name.substringBeforeLast('.') else name
        return "$stem.${format.extension}" to format.mime
    }

    override fun startEditing() {
        if (!canEdit || loadingEdit) return
        loadingEdit = true
        editingState = true
        viewModelScope.launch {
            try {
                val b = decode()
                base = b
                preview = b
            } catch (e: Throwable) {
                errorRes = R.string.error_image_edit
                editingState = false
            } finally {
                loadingEdit = false
            }
        }
    }

    override fun discardChanges() {
        editingState = false
        cropping = false
        ops.clear()
        opCount = 0
        format = originalFormat ?: ImageFormat.JPG
        preview = null
        base = null
        errorRes = null
    }

    override suspend fun serialize(): ByteArray {
        val p = preview ?: throw IllegalStateException()
        return withContext(Dispatchers.Default) { ImageOps.encode(p, format) }
    }

    override fun markSaved() {
        discardChanges()
        version++
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { ImageDocViewModel(app, file) } }
    }
}

@Composable
fun ImageViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: ImageDocViewModel = viewModel(key = "img-${file.recent.id}", factory = ImageDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    if (vm.isEditing) ImageEditor(vm) else ZoomableImage(file, vm.version)
}

@Composable
private fun ZoomableImage(file: OpenedFile, version: Int) {
    val context = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var rotation by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 8f)
                    offset = if (scale == 1f) Offset.Zero else offset + pan
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                })
            },
    ) {
        val request = remember(file.readUri, version) {
            ImageRequest.Builder(context)
                .data(file.readUri)
                .memoryCacheKey("${file.readUri}#$version")
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = file.facts.name,
            contentScale = ContentScale.Fit,
            onError = { failed = true },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale
                translationX = offset.x; translationY = offset.y
                rotationZ = rotation.toFloat()
            },
        )
        if (failed) {
            Text(
                stringResource(R.string.error_image_open),
                modifier = Modifier.align(Alignment.Center).padding(32.dp),
            )
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallFloatingActionButton(onClick = { rotation = (rotation + 90) % 360 }) {
                Icon(Icons.Filled.Rotate90DegreesCw, contentDescription = stringResource(R.string.image_rotate_view))
            }
            SmallFloatingActionButton(onClick = { showInfo = true }) {
                Icon(Icons.Filled.Info, contentDescription = stringResource(R.string.image_details))
            }
        }
    }
    if (showInfo) ExifDialog(file) { showInfo = false }
}

@Composable
private fun ExifDialog(file: OpenedFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val rows = remember(file.readUri) {
        runCatching {
            context.contentResolver.openInputStream(file.readUri)!!.use { input ->
                val exif = ExifInterface(input)
                val list = ArrayList<Pair<Int, String>>()
                fun add(label: Int, tag: String) = exif.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { list.add(label to it) }
                val w = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                val h = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                if (w > 0 && h > 0) list.add(R.string.exif_size to "$w × $h")
                add(R.string.exif_camera, ExifInterface.TAG_MODEL)
                add(R.string.exif_maker, ExifInterface.TAG_MAKE)
                add(R.string.exif_date, ExifInterface.TAG_DATETIME_ORIGINAL)
                add(R.string.exif_exposure, ExifInterface.TAG_EXPOSURE_TIME)
                add(R.string.exif_aperture, ExifInterface.TAG_F_NUMBER)
                add(R.string.exif_iso, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                add(R.string.exif_focal, ExifInterface.TAG_FOCAL_LENGTH)
                exif.latLong?.let { list.add(R.string.exif_location to "%.5f, %.5f".format(it[0], it[1])) }
                list
            }
        }.getOrDefault(emptyList())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_details)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (rows.isEmpty()) Text(stringResource(R.string.exif_none))
                rows.forEach { (label, value) ->
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(value, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun ImageEditor(vm: ImageDocViewModel) {
    val preview = vm.preview
    Column(Modifier.fillMaxSize()) {
        if (vm.downscaled) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.image_downscaled), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            when {
                vm.errorRes != null -> Text(stringResource(vm.errorRes!!))
                vm.loadingEdit || preview == null -> CircularProgressIndicator()
                vm.cropping -> CropView(preview, vm.crop) { vm.crop = it }
                else -> Image(preview.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        HorizontalDivider()
        if (vm.cropping) {
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { vm.cropping = false; vm.crop = CropRect.FULL }) {
                    Icon(Icons.Filled.Close, null); Text(stringResource(R.string.action_cancel))
                }
                TextButton(onClick = { vm.applyCrop() }) {
                    Icon(Icons.Filled.Check, null); Text(stringResource(R.string.image_apply_crop))
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                IconButton(onClick = { vm.add(ImageOp.Rotate(-90)) }) { Icon(Icons.AutoMirrored.Filled.RotateLeft, stringResource(R.string.image_rotate_left)) }
                IconButton(onClick = { vm.add(ImageOp.Rotate(90)) }) { Icon(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.image_rotate_right)) }
                IconButton(onClick = { vm.add(ImageOp.FlipHorizontal) }) { Icon(Icons.Filled.Flip, stringResource(R.string.image_flip_h)) }
                IconButton(onClick = { vm.add(ImageOp.FlipVertical) }) {
                    Icon(Icons.Filled.Flip, stringResource(R.string.image_flip_v), Modifier.graphicsLayer { rotationZ = 90f })
                }
                IconButton(onClick = { vm.cropping = true }, enabled = preview != null) { Icon(Icons.Filled.Crop, stringResource(R.string.image_crop)) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.image_save_as), style = MaterialTheme.typography.labelLarge)
                listOf(ImageFormat.JPG, ImageFormat.PNG, ImageFormat.WEBP).forEach { f ->
                    FilterChip(selected = vm.format == f, onClick = { vm.format = f }, label = { Text(f.extension.uppercase()) })
                }
            }
        }
    }
}

/** Shows the picture with a crop frame; drag a corner to resize it or the middle to move it. */
@Composable
private fun CropView(bitmap: Bitmap, rect: CropRect, onChange: (CropRect) -> Unit) {
    val handle = with(LocalDensity.current) { 32.dp.toPx() }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val cw = constraints.maxWidth.toFloat()
        val ch = constraints.maxHeight.toFloat()
        val s = minOf(cw / bitmap.width, ch / bitmap.height)
        val w = bitmap.width * s
        val h = bitmap.height * s
        val density = LocalDensity.current
        var current by remember { mutableStateOf(rect) }
        current = rect
        Box(Modifier.size(with(density) { w.toDp() }, with(density) { h.toDp() })) {
            Image(bitmap.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
            var mode by remember { mutableIntStateOf(-1) } // 0..3 corners, 4 = move
            Canvas(
                Modifier.fillMaxSize().pointerInput(w, h) {
                    detectDragGestures(
                        onDragStart = { p ->
                            val r = current
                            val corners = listOf(Offset(r.left * w, r.top * h), Offset(r.right * w, r.top * h), Offset(r.left * w, r.bottom * h), Offset(r.right * w, r.bottom * h))
                            val near = corners.indexOfFirst { (it - p).getDistance() < handle * 1.5f }
                            mode = if (near >= 0) near else 4
                        },
                        onDragEnd = { mode = -1 },
                    ) { change, drag ->
                        change.consume()
                        val dx = drag.x / w
                        val dy = drag.y / h
                        val r = current
                        val min = 0.05f
                        val next = when (mode) {
                            0 -> r.copy(left = (r.left + dx).coerceIn(0f, r.right - min), top = (r.top + dy).coerceIn(0f, r.bottom - min))
                            1 -> r.copy(right = (r.right + dx).coerceIn(r.left + min, 1f), top = (r.top + dy).coerceIn(0f, r.bottom - min))
                            2 -> r.copy(left = (r.left + dx).coerceIn(0f, r.right - min), bottom = (r.bottom + dy).coerceIn(r.top + min, 1f))
                            3 -> r.copy(right = (r.right + dx).coerceIn(r.left + min, 1f), bottom = (r.bottom + dy).coerceIn(r.top + min, 1f))
                            else -> {
                                val mx = dx.coerceIn(-r.left, 1f - r.right)
                                val my = dy.coerceIn(-r.top, 1f - r.bottom)
                                CropRect(r.left + mx, r.top + my, r.right + mx, r.bottom + my)
                            }
                        }
                        current = next
                        onChange(next)
                    }
                },
            ) {
                val r = current
                val dim = Color.Black.copy(alpha = 0.5f)
                drawRect(dim, Offset.Zero, Size(size.width, r.top * size.height))
                drawRect(dim, Offset(0f, r.bottom * size.height), Size(size.width, (1 - r.bottom) * size.height))
                drawRect(dim, Offset(0f, r.top * size.height), Size(r.left * size.width, (r.bottom - r.top) * size.height))
                drawRect(dim, Offset(r.right * size.width, r.top * size.height), Size((1 - r.right) * size.width, (r.bottom - r.top) * size.height))
                val tl = Offset(r.left * size.width, r.top * size.height)
                val sz = Size((r.right - r.left) * size.width, (r.bottom - r.top) * size.height)
                drawRect(Color.White, tl, sz, style = Stroke(width = 2.dp.toPx()))
                listOf(tl, Offset(tl.x + sz.width, tl.y), Offset(tl.x, tl.y + sz.height), Offset(tl.x + sz.width, tl.y + sz.height)).forEach {
                    drawCircle(Color.White, radius = 8.dp.toPx(), center = it)
                }
            }
        }
    }
}

