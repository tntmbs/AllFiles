package com.allfiles.app.ui.viewers.image

import com.allfiles.app.files.image.ImageLayers
import com.allfiles.app.files.image.LayerContent
import com.allfiles.app.files.image.Layer
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.ui.draw.clipToBounds
import com.allfiles.app.ui.viewers.EditSteps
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import com.allfiles.app.files.image.FilterKind
import com.allfiles.app.files.image.PenStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextDirection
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
    val fileExtension: String get() = file.type.extension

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
    /** The tool in use (besides crop): adjust sliders, pen, or placing text. */
    var tool by mutableStateOf(ImageTool.NONE)
    /** Sliders of the Adjust tool, shown live on the preview until applied. */
    var adjust by mutableStateOf(ImageOp.Adjust(0, 0, 0))
    /** Pen strokes being drawn (added as one step when the pen is put away). */
    val strokes = mutableStateListOf<PenStroke>()
    var penColor by mutableIntStateOf(PEN_COLORS[0])
    var penWidth by mutableFloatStateOf(PEN_WIDTHS[1])
    var highlighter by mutableStateOf(false)
    /** The crop frame is being used to pick a part to blur. */
    var blurring by mutableStateOf(false)
    /** Degrees of the Straighten tool, shown live until applied. */
    var straighten by mutableFloatStateOf(0f)
    /** Texts, shapes and pictures that can still be moved. They are drawn over [preview]. */
    var layers by mutableStateOf<List<Layer>>(emptyList())
        private set
    var pickedLayer by mutableIntStateOf(-1)
    /** The file is an animated picture: saving keeps only the first frame, so it's always saved as a copy. */
    var animated by mutableStateOf(false)
        private set

    private var base: Bitmap? = null
    private var ops by mutableStateOf<List<ImageOp>>(emptyList())

    private class State(val ops: List<ImageOp>, val layers: List<Layer>)
    private val history = EditSteps(
        capture = { State(ops, layers) },
        restore = { s: State ->
            val redraw = s.ops != ops
            ops = s.ops
            layers = s.layers
            pickedLayer = -1
            if (redraw) render()
        },
    )
    val steps: EditSteps<*> get() = history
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

    /** Does [op] on the picture. What is on top of it becomes part of it first (undo makes it movable again). */
    fun add(op: ImageOp) {
        history.before()
        ops = ops + (if (layers.isEmpty()) emptyList() else listOf(ImageOp.Layers(layers))) + op
        layers = emptyList()
        pickedLayer = -1
        render()
    }

    fun addLayer(layer: Layer) {
        history.before()
        layers = layers + layer
        pickedLayer = layers.lastIndex
    }

    /** Moves, resizes or turns the picked layer; one drag is one step. */
    fun changeLayer(tag: Any, new: Layer) {
        if (pickedLayer !in layers.indices) return
        history.before(tag)
        layers = layers.toMutableList().also { it[pickedLayer] = new }
    }

    fun removeLayer() {
        if (pickedLayer !in layers.indices) return
        history.before()
        layers = layers.filterIndexed { i, _ -> i != pickedLayer }
        pickedLayer = -1
    }

    fun layerToFront() {
        val l = layers.getOrNull(pickedLayer) ?: return
        if (pickedLayer == layers.lastIndex) return
        history.before()
        layers = layers.filterIndexed { i, _ -> i != pickedLayer } + l
        pickedLayer = layers.lastIndex
    }

    fun applyStraighten() {
        val d = straighten
        straighten = 0f
        tool = ImageTool.NONE
        if (d != 0f) add(ImageOp.Straighten(d))
    }

    fun finishDrawing() {
        if (strokes.isNotEmpty()) add(ImageOp.Draw(strokes.toList()))
        strokes.clear()
        tool = ImageTool.NONE
    }

    fun applyAdjust() {
        val a = adjust
        adjust = ImageOp.Adjust(0, 0, 0)
        tool = ImageTool.NONE
        if (a.brightness != 0 || a.contrast != 0 || a.saturation != 0) add(a)
    }

    fun applyCrop() {
        cropping = false
        if (blurring) add(ImageOp.Blur(crop)) else if (!crop.isFull) add(ImageOp.Crop(crop))
        blurring = false
        crop = CropRect.FULL
    }

    private fun render() {
        val b = base ?: return
        val list = ops
        viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.Default) { ImageOps.apply(b, list) } }.getOrNull()
            if (list != ops) return@launch // changed again meanwhile
            if (result != null) preview = result else errorRes = R.string.error_image_edit
        }
    }

    // ---------------------------------------------------------------- DocumentHost

    override val canEdit: Boolean get() = file.type.canEdit
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = editingState && (ops.isNotEmpty() || layers.isNotEmpty() || format != originalFormat)
    override val canOverwrite: Boolean get() = format == originalFormat && !animated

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
                if (file.type.extension in setOf("gif", "webp", "heif", "heic", "avif")) {
                    animated = withContext(Dispatchers.IO) {
                        runCatching {
                            val src = ImageDecoder.createSource(getApplication<Application>().contentResolver, file.readUri)
                            ImageDecoder.decodeDrawable(src) is android.graphics.drawable.AnimatedImageDrawable
                        }.getOrDefault(false)
                    }
                }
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
        tool = ImageTool.NONE
        strokes.clear()
        blurring = false
        straighten = 0f
        adjust = ImageOp.Adjust(0, 0, 0)
        animated = false
        ops = emptyList()
        layers = emptyList()
        pickedLayer = -1
        history.clear()
        format = originalFormat ?: ImageFormat.JPG
        preview = null
        base = null
        errorRes = null
    }

    override suspend fun serialize(): ByteArray {
        val b = base ?: throw IllegalStateException()
        val all = ops + ImageOp.Layers(layers)
        val bytes = withContext(Dispatchers.Default) { ImageOps.encode(ImageOps.apply(b, all), format) }
        return if (format == ImageFormat.JPG) withContext(Dispatchers.IO) { keepExif(bytes) } else bytes
    }

    /**
     * Copies the photo details (date, camera, place...) from the original into the new JPG. The orientation tag
     * isn't copied: the picture is already saved the right way up.
     */
    private fun keepExif(jpg: ByteArray): ByteArray = runCatching {
        val app = getApplication<Application>()
        val old = app.contentResolver.openInputStream(file.readUri)!!.use { ExifInterface(it) }
        val temp = java.io.File(app.cacheDir, "exif-${System.nanoTime()}.jpg")
        try {
            temp.writeBytes(jpg)
            val exif = ExifInterface(temp)
            var any = false
            for (tag in EXIF_KEEP) {
                old.getAttribute(tag)?.let { exif.setAttribute(tag, it); any = true }
            }
            if (!any) return@runCatching jpg
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.saveAttributes()
            temp.readBytes()
        } finally {
            temp.delete()
        }
    }.getOrElse { jpg }

    override fun markSaved() {
        discardChanges()
        version++
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { ImageDocViewModel(app, file) } }

        private val EXIF_KEEP = listOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT,
        )
    }
}

enum class ImageTool { NONE, ADJUST, DRAW, STRAIGHTEN }

internal val PEN_COLORS = listOf(0xFFE53935.toInt(), 0xFFFFEB3B.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())
internal val PEN_WIDTHS = listOf(0.005f, 0.012f, 0.025f)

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
    var resizeDialog by remember { mutableStateOf(false) }
    var textDialog by remember { mutableStateOf(false) }
    var shapeDialog by remember { mutableStateOf(false) }
    val pickPicture = com.allfiles.app.ui.viewers.office.rememberPicturePicker { bytes, _ ->
        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (bmp != null) {
            val k = 0.5f / maxOf(bmp.width, bmp.height)
            vm.addLayer(Layer(LayerContent.Picture(bmp), 0.5f, 0.5f, bmp.width * k, bmp.height * k))
        }
    }
    Column(Modifier.fillMaxSize()) {
        val note = when {
            vm.animated -> R.string.image_animated_note
            vm.downscaled -> R.string.image_downscaled
            else -> null
        }
        if (note != null) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
            }
        }
        if (vm.blurring || vm.layers.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (vm.blurring) R.string.image_blur_hint else R.string.image_layer_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
            when {
                vm.errorRes != null -> Text(stringResource(vm.errorRes!!))
                vm.loadingEdit || preview == null -> CircularProgressIndicator()
                vm.cropping -> CropView(preview, vm.crop) { vm.crop = it }
                else -> EditCanvas(vm, preview)
            }
        }
        HorizontalDivider()
        when {
            vm.cropping -> ConfirmRow(onCancel = { vm.cropping = false; vm.blurring = false; vm.crop = CropRect.FULL }, onApply = { vm.applyCrop() }, applyLabel = if (vm.blurring) R.string.image_blur else R.string.image_apply_crop)
            vm.tool == ImageTool.ADJUST -> AdjustPanel(vm)
            vm.tool == ImageTool.DRAW -> PenPanel(vm)
            vm.tool == ImageTool.STRAIGHTEN -> StraightenPanel(vm)
            vm.pickedLayer in vm.layers.indices -> LayerPanel(vm)
            else -> {
                val ready = preview != null && !vm.loadingEdit
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp)) {
                    ImgTool(Icons.AutoMirrored.Filled.Undo, R.string.action_undo, vm.steps.canUndo) { vm.steps.undo() }
                    ImgTool(Icons.AutoMirrored.Filled.Redo, R.string.action_redo, vm.steps.canRedo) { vm.steps.redo() }
                    ImgTool(Icons.AutoMirrored.Filled.RotateLeft, R.string.image_rotate_left, ready) { vm.add(ImageOp.Rotate(-90)) }
                    ImgTool(Icons.AutoMirrored.Filled.RotateRight, R.string.image_rotate_right, ready) { vm.add(ImageOp.Rotate(90)) }
                    ImgTool(Icons.Filled.Flip, R.string.image_flip_h, ready) { vm.add(ImageOp.FlipHorizontal) }
                    ImgTool(Icons.Filled.Flip, R.string.image_flip_v, ready, rotateIcon = true) { vm.add(ImageOp.FlipVertical) }
                    ImgTool(Icons.Filled.Crop, R.string.image_crop, ready) { vm.cropping = true }
                    ImgTool(Icons.Filled.Straighten, R.string.image_straighten, ready) { vm.tool = ImageTool.STRAIGHTEN }
                    ImgTool(Icons.Filled.PhotoSizeSelectLarge, R.string.image_resize, ready) { resizeDialog = true }
                    ImgTool(Icons.Filled.Tune, R.string.image_adjust, ready) { vm.tool = ImageTool.ADJUST }
                    ImgTool(Icons.Filled.Brush, R.string.image_draw, ready) { vm.tool = ImageTool.DRAW }
                    ImgTool(Icons.Filled.TextFields, R.string.image_text, ready) { textDialog = true }
                    ImgTool(Icons.Filled.Category, R.string.image_shape, ready) { shapeDialog = true }
                    ImgTool(Icons.Filled.AddPhotoAlternate, R.string.image_add_picture, ready, onClick = pickPicture)
                    ImgTool(Icons.Filled.BlurOn, R.string.image_blur, ready) { vm.crop = CropRect(0.3f, 0.3f, 0.7f, 0.7f); vm.blurring = true; vm.cropping = true }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.AutoFixHigh, contentDescription = stringResource(R.string.image_filters), modifier = Modifier.size(20.dp))
                    listOf(
                        FilterKind.GRAYSCALE to R.string.image_filter_gray, FilterKind.SEPIA to R.string.image_filter_sepia,
                        FilterKind.WARM to R.string.image_filter_warm, FilterKind.COOL to R.string.image_filter_cool,
                        FilterKind.INVERT to R.string.image_filter_invert,
                    ).forEach { (k, label) ->
                        FilterChip(selected = false, enabled = ready, onClick = { vm.add(ImageOp.Filter(k)) }, label = { Text(stringResource(label)) })
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.image_save_as), style = MaterialTheme.typography.labelLarge)
                    val formats = listOf(ImageFormat.JPG, ImageFormat.PNG, ImageFormat.WEBP) + if (vm.format == ImageFormat.BMP || ImageFormat.forExtension(vm.fileExtension) == ImageFormat.BMP) listOf(ImageFormat.BMP) else emptyList()
                    formats.forEach { f ->
                        FilterChip(selected = vm.format == f, onClick = { vm.format = f }, label = { Text(f.extension.uppercase()) })
                    }
                }
            }
        }
    }
    if (resizeDialog && preview != null) ResizeDialog(preview.width, preview.height, onDismiss = { resizeDialog = false }) { vm.add(ImageOp.Resize(it)); resizeDialog = false }
    if (textDialog) TextDialog(onDismiss = { textDialog = false }) { content, size ->
        vm.preview?.let { p -> vm.addLayer(ImageLayers.text(content, size, p.width, p.height)) }
        textDialog = false
    }
    if (shapeDialog) ShapeDialog(onDismiss = { shapeDialog = false }) { vm.addLayer(it); shapeDialog = false }
}

@Composable
internal fun ImgTool(icon: ImageVector, label: Int, enabled: Boolean, rotateIcon: Boolean = false, onClick: () -> Unit) {
    Column(
        Modifier.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        Icon(icon, contentDescription = null, tint = tint, modifier = if (rotateIcon) Modifier.graphicsLayer { rotationZ = 90f } else Modifier)
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
    }
}

@Composable
internal fun ConfirmRow(onCancel: () -> Unit, onApply: (() -> Unit)?, applyLabel: Int = R.string.image_apply) {
    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        TextButton(onClick = onCancel) { Icon(Icons.Filled.Close, null); Text(stringResource(R.string.action_cancel)) }
        if (onApply != null) TextButton(onClick = onApply) { Icon(Icons.Filled.Check, null); Text(stringResource(applyLabel)) }
    }
}

/** The picture fitted into the space, with the pen, text placing and the Adjust preview. */
@Composable
private fun EditCanvas(vm: ImageDocViewModel, bitmap: Bitmap) {
    val ratio = bitmap.width.toFloat() / bitmap.height
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val wide = constraints.maxWidth / ratio <= constraints.maxHeight
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        val filter = if (vm.tool == ImageTool.ADJUST) ImageOps.adjustMatrix(vm.adjust)?.let { ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(it.array)) } else null
        Box(
            (if (wide) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
                .aspectRatio(ratio, matchHeightConstraintsFirst = !wide)
                .clipToBounds(),
        ) {
            Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, colorFilter = filter, modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = vm.straighten })
            when (vm.tool) {
                ImageTool.DRAW -> PenLayer(vm)
                ImageTool.NONE -> LayerCanvas(vm, interactive = true)
                else -> {}
            }
            if (vm.tool != ImageTool.NONE) LayerCanvas(vm, interactive = false)
        }
    }
}


/** Draws pen strokes with a finger; they're kept in fractions of the picture's size. */
@Composable
private fun PenLayer(vm: ImageDocViewModel) {
    val current = remember { mutableStateListOf<Pair<Float, Float>>() }
    Canvas(
        Modifier.fillMaxSize().pointerInput(vm.penColor, vm.penWidth, vm.highlighter) {
            detectDragGestures(
                onDragStart = { p -> current.clear(); current.add(p.x / size.width to p.y / size.height) },
                onDragEnd = {
                    if (current.isNotEmpty()) vm.strokes.add(PenStroke(current.toList(), vm.penColor, vm.penWidth, vm.highlighter))
                    current.clear()
                },
                onDragCancel = { current.clear() },
            ) { change, _ ->
                change.consume()
                current.add(change.position.x / size.width to change.position.y / size.height)
            }
        },
    ) {
        val side = minOf(size.width, size.height)
        fun stroke(points: List<Pair<Float, Float>>, color: Int, width: Float, hl: Boolean) {
            if (points.isEmpty()) return
            val path = Path()
            path.moveTo(points[0].first * size.width, points[0].second * size.height)
            points.drop(1).forEach { (x, y) -> path.lineTo(x * size.width, y * size.height) }
            drawPath(
                path,
                Color(color).copy(alpha = if (hl) 0.4f else 1f),
                style = Stroke(width = (width * side).coerceAtLeast(1f), cap = if (hl) StrokeCap.Square else StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        vm.strokes.forEach { stroke(it.points, it.color, it.width, it.highlighter) }
        stroke(current, vm.penColor, vm.penWidth, vm.highlighter)
    }
}

@Composable
internal fun ColorDots(selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PEN_COLORS.forEach { c ->
            Box(
                Modifier.size(30.dp)
                    .background(Color(c), CircleShape)
                    .border(if (c == selected) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

@Composable
private fun PenPanel(vm: ImageDocViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ColorDots(vm.penColor) { vm.penColor = it }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(R.string.image_pen_thin, R.string.image_pen_medium, R.string.image_pen_thick).forEachIndexed { i, label ->
                FilterChip(selected = vm.penWidth == PEN_WIDTHS[i], onClick = { vm.penWidth = PEN_WIDTHS[i] }, label = { Text(stringResource(label)) })
            }
            FilterChip(selected = vm.highlighter, onClick = { vm.highlighter = !vm.highlighter }, label = { Text(stringResource(R.string.image_highlighter)) })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(enabled = vm.strokes.isNotEmpty(), onClick = { vm.strokes.removeAt(vm.strokes.size - 1) }) {
                Icon(Icons.AutoMirrored.Filled.Undo, null); Text(stringResource(R.string.action_undo))
            }
            TextButton(onClick = { vm.strokes.clear(); vm.tool = ImageTool.NONE }) { Icon(Icons.Filled.Close, null); Text(stringResource(R.string.action_cancel)) }
            TextButton(onClick = { vm.finishDrawing() }) { Icon(Icons.Filled.Check, null); Text(stringResource(R.string.image_apply)) }
        }
    }
}

@Composable
private fun AdjustPanel(vm: ImageDocViewModel) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        @Composable
        fun slider(label: Int, value: Int, onChange: (Int) -> Unit) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(0.35f))
                Slider(value = value.toFloat(), onValueChange = { onChange(it.toInt()) }, valueRange = -100f..100f, modifier = Modifier.weight(0.65f))
            }
        }
        val a = vm.adjust
        slider(R.string.image_brightness, a.brightness) { vm.adjust = a.copy(brightness = it) }
        slider(R.string.image_contrast, a.contrast) { vm.adjust = vm.adjust.copy(contrast = it) }
        slider(R.string.image_saturation, a.saturation) { vm.adjust = vm.adjust.copy(saturation = it) }
        ConfirmRow(onCancel = { vm.adjust = ImageOp.Adjust(0, 0, 0); vm.tool = ImageTool.NONE }, onApply = { vm.applyAdjust() })
    }
}

@Composable
private fun ResizeDialog(width: Int, height: Int, onDismiss: () -> Unit, onDone: (Int) -> Unit) {
    var percent by remember { mutableIntStateOf(50) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_resize)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(25, 50, 75, 150, 200).forEach { p ->
                        FilterChip(selected = percent == p, onClick = { percent = p }, label = { Text("$p%") })
                    }
                }
                Text(stringResource(R.string.image_new_size, width * percent / 100, height * percent / 100), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = { onDone(percent) }) { Text(stringResource(R.string.image_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun TextDialog(onDismiss: () -> Unit, onDone: (LayerContent.Text, Float) -> Unit) {
    var text by remember { mutableStateOf("") }
    var size by remember { mutableFloatStateOf(0.06f) }
    var color by remember { mutableIntStateOf(PEN_COLORS[5]) }
    var background by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.image_text)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it }, minLines = 2,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(R.string.image_pen_thin to 0.04f, R.string.image_pen_medium to 0.06f, R.string.image_pen_thick to 0.1f).forEach { (label, v) ->
                        FilterChip(selected = size == v, onClick = { size = v }, label = { Text(stringResource(label)) })
                    }
                }
                ColorDots(color) { color = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(background, { background = it })
                    Text(stringResource(R.string.image_text_background), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onDone(LayerContent.Text(text.trimEnd(), color, background), size) }) {
                Text(stringResource(R.string.action_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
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

