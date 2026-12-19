package com.allfiles.app.ui.scan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allfiles.app.R
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.scan.FULL_PAGE
import com.allfiles.app.files.scan.ScanFilter
import com.allfiles.app.files.scan.ScanPage
import com.allfiles.app.files.scan.ScanPixels
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.create.MenuCard
import com.allfiles.app.ui.create.errorText
import com.allfiles.app.ui.create.rememberFileSaver
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Scanning: the camera part is Google's document scanner (finds the page's edges, straightens it, many pages). Then
 * the pages can be fixed here and saved as a PDF, pictures, text or a spreadsheet. On phones without Google's scanner
 * the normal camera app takes the photo and the corners are set by hand.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, onLive: () -> Unit, vm: ScanViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var goal by rememberSaveable { mutableStateOf(ScanGoal.PAGES) }
    var cropping by rememberSaveable { mutableStateOf(false) }
    var askLeave by remember { mutableStateOf(false) }
    var saveMenu by remember { mutableStateOf(false) }
    var replace by rememberSaveable { mutableIntStateOf(-1) }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    val message: (Int) -> Unit = { scope.launch { snackbar.showSnackbar(context.getString(it)) } }
    // The scan stays until it is thrown away on purpose, so it can be saved again in another format.
    val saver = rememberFileSaver(onSaved = onOpen, onError = message)
    LaunchedEffect(Unit) { for (m in vm.messages) snackbar.showSnackbar(context.getString(m)) }

    fun added(uris: List<Uri>) { vm.add(uris, replace.takeIf { it >= 0 }); replace = -1 }

    // ---- ways to get a page
    val scanner = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        added(GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pages?.map { it.imageUri }.orEmpty())
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { added(it) }
    val onePhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { added(listOfNotNull(it)) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile?.let { File(it) }
        if (ok && f != null) { added(listOf(Uri.fromFile(f))); cropping = true } else f?.delete()
    }
    fun openCamera() {
        try {
            val dir = File(context.cacheDir, "camera").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, "photo-${System.nanoTime()}.jpg")
            cameraFile = f.path
            camera.launch(FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f))
        } catch (_: Exception) {
            message(R.string.scan_no_camera)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) openCamera() else message(R.string.scan_camera_denied) }
    fun plainCamera() {
        if (hasCamera(context)) openCamera() else permission.launch(Manifest.permission.CAMERA)
    }
    fun scan(index: Int = -1) {
        replace = index
        if (activity == null) { plainCamera(); return }
        val options = GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setGalleryImportAllowed(true)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .apply { if (index >= 0) setPageLimit(1) }
            .build()
        runCatching {
            GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
                .addOnSuccessListener { sender -> runCatching { scanner.launch(IntentSenderRequest.Builder(sender).build()) }.onFailure { plainCamera() } }
                .addOnFailureListener { plainCamera() }
        }.onFailure { plainCamera() }
    }
    fun gallery() {
        replace = -1
        runCatching {
            val images = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (goal == ScanGoal.PAGES) photos.launch(images) else onePhoto.launch(images)
        }.onFailure { message(R.string.error_no_app) }
    }

    val result = vm.result
    fun back() {
        when {
            vm.reading > 0 -> vm.cancel()
            result != null -> vm.result = null
            cropping -> cropping = false
            vm.pages.isNotEmpty() -> askLeave = true
            else -> onBack()
        }
    }
    BackHandler(enabled = result != null || cropping || vm.pages.isNotEmpty() || vm.reading > 0) { back() }

    val scanName = stringResource(R.string.scan_default_name, android.text.format.DateFormat.format("yyyy-MM-dd HH.mm", System.currentTimeMillis()).toString())
    val save: suspend (com.allfiles.app.files.convert.Converted) -> Unit = { saver.save(it.bytes, scanName, it.ext, it.mime) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(
                            when {
                                result is ScanResult.Text -> R.string.scan_result_text
                                result is ScanResult.Table -> R.string.scan_result_table
                                cropping -> R.string.scan_crop
                                else -> R.string.scan_title
                            },
                        ),
                    )
                },
                navigationIcon = { BackButton(::back) },
                actions = {
                    if (result == null && !cropping && vm.pages.isNotEmpty()) Box {
                        Button(enabled = !vm.busy, onClick = { saveMenu = true }, modifier = Modifier.padding(end = 8.dp)) { Text(stringResource(R.string.action_save)) }
                        DropdownMenu(saveMenu, { saveMenu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.scan_save_pdf)) }, onClick = { saveMenu = false; vm.makePdf(save) })
                            DropdownMenuItem(text = { Text(stringResource(if (vm.pages.size > 1) R.string.scan_save_pictures else R.string.scan_save_picture)) }, onClick = { saveMenu = false; vm.makePictures(save) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.scan_to_text)) }, onClick = { saveMenu = false; vm.readText() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.scan_to_table)) }, onClick = { saveMenu = false; vm.readTable() })
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (vm.busy || !vm.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.reading > 0) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.scan_reading, vm.reading, vm.pages.size), Modifier.weight(1f))
                TextButton(onClick = { vm.cancel() }) { Text(stringResource(R.string.action_cancel)) }
            }
            when {
                !vm.loaded -> Unit
                result is ScanResult.Text -> TextResultView(result.text, { vm.result = ScanResult.Text(it) }, vm.busy, context, onSave = { type ->
                    scope.launch {
                        try { save(withContext(Dispatchers.Default) { textFile(result.text, type) }) } catch (e: Exception) { message(errorText(e)) }
                    }
                })
                result is ScanResult.Table -> TableResultView(result, { vm.result = it }, vm.busy, onSave = { vm.makeTable(result, scanName, save) })
                vm.pages.isEmpty() -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    MenuCard(Icons.Filled.DocumentScanner, R.string.scan_pages, R.string.scan_pages_body) { goal = ScanGoal.PAGES; scan() }
                    MenuCard(Icons.Filled.Videocam, R.string.scan_live, R.string.scan_live_body, onLive)
                    MenuCard(Icons.Filled.TextFields, R.string.scan_text, R.string.scan_text_body) { goal = ScanGoal.TEXT; gallery() }
                    MenuCard(Icons.Filled.TableChart, R.string.scan_table, R.string.scan_table_body) { goal = ScanGoal.TABLE; gallery() }
                    MenuCard(Icons.Filled.CameraAlt, R.string.scan_gallery, R.string.scan_gallery_body) { goal = ScanGoal.PAGES; gallery() }
                    Text(stringResource(R.string.scan_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                cropping -> vm.pages.getOrNull(vm.current)?.let { p -> CornerEditor(p, vm) { q -> if (q != null) vm.update(vm.current) { it.copy(corners = q) }; cropping = false } }
                else -> Pages(vm, goal, onScan = { scan(it) }, onCrop = { cropping = true })
            }
        }
    }

    if (askLeave) AlertDialog(
        onDismissRequest = { askLeave = false },
        title = { Text(stringResource(R.string.scan_leave_title)) },
        text = { Text(stringResource(R.string.scan_leave_body)) },
        confirmButton = { TextButton(onClick = { askLeave = false; onBack() }) { Text(stringResource(R.string.scan_leave_keep)) } },
        dismissButton = { TextButton(onClick = { askLeave = false; vm.clear() }) { Text(stringResource(R.string.scan_leave_delete), color = MaterialTheme.colorScheme.error) } },
    )
}

fun hasCamera(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** The page on screen with its tools, and all pages in a row below it. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Pages(vm: ScanViewModel, goal: ScanGoal, onScan: (Int) -> Unit, onCrop: () -> Unit) {
    val i = vm.current.coerceIn(0, vm.pages.lastIndex)
    val page = vm.pages[i]
    var tune by rememberSaveable { mutableStateOf(false) }
    // The sliders move freely; the page is redrawn when they stop.
    var brightness by remember(page.id, page.brightness) { mutableStateOf(page.brightness.toFloat()) }
    var contrast by remember(page.id, page.contrast) { mutableStateOf(page.contrast.toFloat()) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page) { shown = vm.preview(page, 1400) }

    if (goal != ScanGoal.PAGES) Column(Modifier.padding(horizontal = 16.dp)) {
        LanguageChips(vm.language, !vm.busy) { vm.language = it }
        Button(enabled = !vm.busy, onClick = { if (goal == ScanGoal.TEXT) vm.readText() else vm.readTable() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (goal == ScanGoal.TEXT) R.string.scan_read_text else R.string.scan_read_table))
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        shown?.let { Image(it.asImageBitmap(), stringResource(R.string.scan_page_n, i + 1), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
    if (tune) Column(Modifier.padding(horizontal = 16.dp)) {
        Text(stringResource(R.string.image_brightness), style = MaterialTheme.typography.labelMedium)
        Slider(brightness, { brightness = it }, valueRange = -100f..100f, onValueChangeFinished = { vm.update(i) { it.copy(brightness = brightness.toInt()) } })
        Text(stringResource(R.string.image_contrast), style = MaterialTheme.typography.labelMedium)
        Slider(contrast, { contrast = it }, valueRange = -100f..100f, onValueChangeFinished = { vm.update(i) { it.copy(contrast = contrast.toInt()) } })
        if (vm.pages.size > 1) TextButton(onClick = { vm.applyLookToAll(page) }) { Text(stringResource(R.string.scan_look_all)) }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((f, label) in listOf(
            ScanFilter.CLEAN to R.string.scan_filter_clean, ScanFilter.BLACK_WHITE to R.string.scan_filter_bw,
            ScanFilter.GRAY to R.string.scan_filter_gray, ScanFilter.ORIGINAL to R.string.scan_filter_original,
        )) FilterChip(selected = page.filter == f, onClick = { vm.update(i) { it.copy(filter = f) } }, label = { Text(stringResource(label)) })
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.SpaceEvenly) {
        Tool(Icons.Filled.Crop, R.string.scan_crop, !vm.busy, onCrop)
        Tool(Icons.AutoMirrored.Filled.RotateRight, R.string.image_rotate_right, !vm.busy) { vm.update(i) { it.copy(rotation = (it.rotation + 90) % 360) } }
        Tool(Icons.Filled.Tune, R.string.scan_tune, true) { tune = !tune }
        Tool(Icons.Filled.CameraAlt, R.string.scan_retake, !vm.busy) { onScan(i) }
        Tool(Icons.AutoMirrored.Filled.KeyboardArrowLeft, R.string.scan_move_earlier, !vm.busy && i > 0) { vm.move(i, i - 1) }
        Tool(Icons.AutoMirrored.Filled.KeyboardArrowRight, R.string.scan_move_later, !vm.busy && i < vm.pages.lastIndex) { vm.move(i, i + 1) }
        Tool(Icons.Filled.Delete, R.string.action_delete, !vm.busy) { vm.delete(i) }
    }
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
        itemsIndexed(vm.pages, key = { _, p -> p.id }) { k, p ->
            var thumb by remember(p.id) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(p) { thumb = vm.preview(p, 220) }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(58.dp, 76.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .border(if (k == i) 3.dp else 1.dp, if (k == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .clickable { vm.current = k },
                ) { thumb?.let { Image(it.asImageBitmap(), stringResource(R.string.scan_page_n, k + 1), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                Text("${k + 1}", style = MaterialTheme.typography.labelSmall)
            }
        }
        item(key = "add") {
            OutlinedButton(enabled = !vm.busy, onClick = { onScan(-1) }) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.scan_add_page))
            }
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { Icon(icon, stringResource(label)) }

/** Drag the four corners onto the corners of the page; it is then cut out and straightened. */
@Composable
private fun CornerEditor(page: ScanPage, vm: ScanViewModel, onDone: (List<Pair<Float, Float>>?) -> Unit) {
    var photo by remember(page.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page.id) { photo = vm.photo(page) }
    var corners by remember(page.id) { mutableStateOf(page.corners) }
    val latest by rememberUpdatedState(corners)
    val valid = ScanPixels.validQuad(corners)
    val primary = MaterialTheme.colorScheme.primary
    val wrong = MaterialTheme.colorScheme.error
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(if (valid) R.string.scan_crop_help else R.string.scan_crop_wrong), style = MaterialTheme.typography.bodyMedium)
        // Away from the sides of the screen, where dragging a corner would be Android's "Back" gesture.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().systemGestureExclusion(), contentAlignment = Alignment.Center) {
            val b = photo ?: return@BoxWithConstraints
            val d = LocalDensity.current
            val side = with(d) { 32.dp.toPx() }
            val top = with(d) { 14.dp.toPx() }
            val s = minOf((constraints.maxWidth - 2 * side) / b.width, (constraints.maxHeight - 2 * top) / b.height).coerceAtLeast(0.01f)
            val w = b.width * s
            val h = b.height * s
            // Where the photo starts. Touches count on the whole area: a finger on a corner is often outside the photo.
            val left = (constraints.maxWidth - w) / 2
            val above = (constraints.maxHeight - h) / 2
            androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    Modifier.fillMaxSize().pointerInput(w, h, left, above) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val places = latest.map { Offset(left + it.first * w, above + it.second * h) }
                            val grabbed = places.indices.minBy { (places[it] - down.position).getDistance() }
                            val apart = places[grabbed] - down.position
                            down.consume()
                            drag(down.id) { change ->
                                val at = change.position + apart
                                change.consume()
                                corners = corners.mapIndexed { i, c ->
                                    if (i == grabbed) ((at.x - left) / w).coerceIn(0f, 1f) to ((at.y - above) / h).coerceIn(0f, 1f) else c
                                }
                            }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) {
                Box(Modifier.size(with(d) { w.toDp() }, with(d) { h.toDp() })) {
                    Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    Canvas(
                        Modifier.fillMaxSize(),
                    ) {
                        val pts = corners.map { Offset(it.first * size.width, it.second * size.height) }
                        val path = Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                        val c = if (valid) primary else wrong
                        drawPath(path, c.copy(alpha = 0.15f))
                        drawPath(path, c, style = Stroke(3.dp.toPx()))
                        pts.forEach { drawCircle(Color.White, 12.dp.toPx(), it); drawCircle(c, 12.dp.toPx(), it, style = Stroke(3.dp.toPx())) }
                    }
                }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = valid, onClick = { onDone(corners) }) { Text(stringResource(R.string.action_done)) }
            OutlinedButton(onClick = { corners = FULL_PAGE }) { Text(stringResource(R.string.scan_crop_full)) }
            TextButton(onClick = { onDone(null) }) { Text(stringResource(R.string.action_cancel)) }
        }
        Spacer(Modifier.height(4.dp))
    }
}
