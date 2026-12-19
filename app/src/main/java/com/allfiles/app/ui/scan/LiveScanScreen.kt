package com.allfiles.app.ui.scan

import android.Manifest
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allfiles.app.R
import com.allfiles.app.files.convert.Blocks
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.scan.LiveText
import com.allfiles.app.files.scan.OcrEngine
import com.allfiles.app.files.scan.OcrLanguage
import com.allfiles.app.files.scan.ScanFilter
import com.allfiles.app.files.scan.ScanPixels
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.create.errorText
import com.allfiles.app.ui.create.rememberFileSaver
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Reads what the camera sees, again and again, and keeps the best reading of the page on screen. */
class LiveScanViewModel(app: Application) : AndroidViewModel(app) {
    private val ocr = OcrEngine(app)
    private val live = LiveText()
    private val working = AtomicBoolean(false)

    var text by mutableStateOf("")
        private set
    var language by mutableStateOf(OcrLanguage.BOTH)
        private set
    /** The text being fixed before saving; null while the camera runs. */
    var result by mutableStateOf<String?>(null)
    var sharp by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)

    private val latin by lazy { runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull() }

    fun choose(l: OcrLanguage) { language = l; restart() }
    fun restart() { live.reset(); text = "" }
    fun useLive() { if (text.isNotBlank()) result = Blocks.joinLines(text).joinToString("\n") }

    /** Takes the newest picture when the last one is done; the ones in between are dropped. */
    fun frame(image: ImageProxy) {
        if (result != null || sharp || !working.compareAndSet(false, true)) { image.close(); return }
        val bitmap = try { upright(image, 1280) } catch (_: Exception) { null } finally { image.close() }
        if (bitmap == null) { working.set(false); return }
        val asked = language
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val fast = if (asked == OcrLanguage.ENGLISH) english(bitmap) else null
                val (read, sure) = fast?.let { it to 90 } ?: clean(bitmap).let { b -> ocr.text(b, asked, live = true).let { it.text to it.confidence }.also { b.recycle() } }
                withContext(Dispatchers.Main) { if (asked == language && result == null && live.offer(read, sure)) text = live.text }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            } catch (_: OutOfMemoryError) {
                error = R.string.convert_too_big
            } finally {
                bitmap.recycle()
                working.set(false)
            }
        }
    }

    /** Google's reader is many times a second, but knows no Hebrew. Null when the phone doesn't have it (yet). */
    private suspend fun english(b: Bitmap): String? {
        val client = latin ?: return null
        return suspendCancellableCoroutine { c ->
            runCatching {
                client.process(InputImage.fromBitmap(b, 0))
                    .addOnSuccessListener { r -> if (c.isActive) c.resume(r.textBlocks.joinToString("\n\n") { it.text }) }
                    .addOnFailureListener { if (c.isActive) c.resume(null) }
            }.onFailure { if (c.isActive) c.resume(null) }
        }
    }

    /** One sharp photo read with the exact models. */
    fun still(image: ImageProxy) {
        val bitmap = try { upright(image, 2800) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } finally { image.close() }
        if (bitmap == null) { sharp = false; error = R.string.convert_failed; return }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val b = clean(bitmap)
                val read = ocr.text(b, language)
                b.recycle()
                if (read.text.isBlank()) error = R.string.convert_nothing else result = Blocks.joinLines(read.text).joinToString("\n")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = errorText(e)
            } catch (_: OutOfMemoryError) {
                error = R.string.convert_too_big
            } finally {
                bitmap.recycle()
                sharp = false
            }
        }
    }

    fun startStill() { sharp = true }
    fun stillFailed() { sharp = false; error = R.string.scan_no_camera }

    /** The picture the way the phone is held, cut to the part shown on screen. */
    private fun upright(image: ImageProxy, maxSide: Int): Bitmap {
        val raw = image.toBitmap()
        val r = image.cropRect
        val k = minOf(1f, maxSide.toFloat() / maxOf(r.width(), r.height()))
        val m = Matrix().apply { postScale(k, k); postRotate(image.imageInfo.rotationDegrees.toFloat()) }
        val out = Bitmap.createBitmap(raw, r.left, r.top, r.width(), r.height(), m, true)
        if (out !== raw) raw.recycle()
        return out
    }

    private fun clean(b: Bitmap): Bitmap {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        ScanPixels.apply(px, b.width, b.height, ScanFilter.CLEAN)
        return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override fun onCleared() {
        runCatching { latin?.close() }
        GlobalScope.launch(Dispatchers.Default) { ocr.release() }
    }
}

/** Point the camera at a printed page: the text appears below it live. Nothing is photographed or saved until asked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScanScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, vm: LiveScanViewModel = viewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var allowed by remember { mutableStateOf(hasCamera(context)) }
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val message: (Int) -> Unit = { scope.launch { snackbar.showSnackbar(context.getString(it)) } }
    val saver = rememberFileSaver(onSaved = onOpen, onError = message)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    // Back from the system settings, where the permission can also be given.
    LifecycleResumeEffect(Unit) { allowed = hasCamera(context); onPauseOrDispose { } }
    LaunchedEffect(vm.error) { vm.error?.let { vm.error = null; snackbar.showSnackbar(context.getString(it)) } }

    val result = vm.result
    fun back() { if (result != null) { vm.result = null; vm.restart() } else onBack() }
    BackHandler(enabled = result != null) { back() }
    val name = stringResource(R.string.scan_default_name, android.text.format.DateFormat.format("yyyy-MM-dd HH.mm", System.currentTimeMillis()).toString())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (result != null) R.string.scan_result_text else R.string.scan_live)) },
                navigationIcon = { BackButton(::back) },
                actions = {
                    if (result == null && camera?.cameraInfo?.hasFlashUnit() == true) IconButton(onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) }) {
                        Icon(if (torch) Icons.Filled.FlashOn else Icons.Filled.FlashOff, stringResource(R.string.scan_light))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            when {
                result != null -> TextResultView(result, { vm.result = it }, false, context, onSave = { type ->
                    scope.launch {
                        try {
                            val f = withContext(Dispatchers.Default) { textFile(result, type) }
                            saver.save(f.bytes, name, f.ext, f.mime)
                        } catch (e: Exception) { message(errorText(e)) }
                    }
                })
                !allowed -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.scan_camera_denied))
                    Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.scan_camera_allow)) }
                    OutlinedButton(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
                    }) { Text(stringResource(R.string.scan_camera_settings)) }
                }
                else -> {
                    Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                        CameraView(vm, capture, onCamera = { camera = it; torch = false }, onFail = { message(R.string.scan_no_camera) })
                        if (vm.sharp) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                    }
                    Column(Modifier.weight(1f).fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LanguageChips(vm.language, !vm.sharp) { vm.choose(it) }
                        // The digital page.
                        Surface(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(14.dp)), color = MaterialTheme.colorScheme.surfaceVariant) {
                            SelectionContainer(Modifier.verticalScroll(rememberScrollState()).padding(14.dp)) {
                                Text(
                                    vm.text.ifEmpty { stringResource(R.string.scan_live_hint) },
                                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                                    color = if (vm.text.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = vm.text.isNotBlank() && !vm.sharp, onClick = { vm.useLive() }) { Text(stringResource(R.string.action_save)) }
                            OutlinedButton(enabled = camera != null && !vm.sharp, onClick = {
                                vm.startStill()
                                runCatching {
                                    capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
                                        override fun onCaptureSuccess(image: ImageProxy) = vm.still(image)
                                        override fun onError(exception: ImageCaptureException) = vm.stillFailed()
                                    })
                                }.onFailure { vm.stillFailed() }
                            }) { Text(stringResource(R.string.scan_live_freeze)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraView(vm: LiveScanViewModel, capture: ImageCapture, onCamera: (Camera?) -> Unit, onFail: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val executor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    AndroidView({ view }, Modifier.fillMaxSize())
    DisposableEffect(owner) {
        var provider: ProcessCameraProvider? = null
        var gone = false
        val future = ProcessCameraProvider.getInstance(context)
        val bind = Runnable {
            if (gone) return@Runnable
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setResolutionSelector(
                        androidx.camera.core.resolutionselector.ResolutionSelector.Builder().setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                android.util.Size(1280, 960), androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        ).build(),
                    )
                    .build()
                analysis.setAnalyzer(executor) { vm.frame(it) }
                p.unbindAll()
                val group = androidx.camera.core.UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis).addUseCase(capture)
                    // All three see the same part of the page as the screen.
                    .apply { view.viewPort?.let { setViewPort(it) } }
                    .build()
                onCamera(p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group))
            } catch (_: Exception) {
                onCamera(null)
                onFail()
            }
        }
        // After the first layout, when the view knows its size.
        view.post { future.addListener(bind, ContextCompat.getMainExecutor(context)) }
        onDispose {
            gone = true
            runCatching { provider?.unbindAll() }
            onCamera(null)
            executor.shutdown()
        }
    }
}
