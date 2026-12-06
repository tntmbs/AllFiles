package com.allfiles.app.ui.viewers.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.ui.viewers.office.CenteredMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "AllFiles-PDF"

/**
 * An open PDF rendered with Android's built-in PdfRenderer. It is the backup when the androidx.pdf viewer cannot
 * open a file on this phone. View only: pages, pinch-to-zoom and scrolling.
 */
private class SimplePdf(private val pfd: ParcelFileDescriptor, private val temp: File?) : AutoCloseable {
    private val renderer = PdfRenderer(pfd)
    private val lock = Mutex()
    val pageCount: Int get() = renderer.pageCount

    /** Width ÷ height of every page, read once up front so the list doesn't jump while pages render. */
    val ratios: List<Float> = (0 until renderer.pageCount).map { i ->
        renderer.openPage(i).use { p -> if (p.height > 0) p.width.toFloat() / p.height else 0.77f }
    }

    /** PdfRenderer can only have one page open at a time, so renders are queued. */
    suspend fun render(index: Int, widthPx: Int): Bitmap = lock.withLock {
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val w = widthPx.coerceIn(200, 2400)
                val h = (w * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt().coerceIn(1, 4000)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(AColor.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
        temp?.delete()
    }

    companion object {
        /** Opens the file directly; if the source can't seek (some cloud apps), copies it to the cache first. */
        fun open(context: Context, uri: Uri): SimplePdf {
            val direct = runCatching {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("no descriptor")
                try {
                    SimplePdf(pfd, null)
                } catch (e: Exception) {
                    pfd.close()
                    throw e
                }
            }
            direct.getOrNull()?.let { return it }
            val first = direct.exceptionOrNull()
            if (first is SecurityException) throw first // password-protected
            Log.w(TAG, "Direct open failed, copying to cache", first)
            val temp = File(context.cacheDir, "pdf-view-${System.nanoTime()}.pdf")
            try {
                context.contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { input.copyTo(it) } }
                    ?: error("no stream")
                val pfd = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    return SimplePdf(pfd, temp)
                } catch (e: Exception) {
                    pfd.close()
                    throw e
                }
            } catch (e: Exception) {
                temp.delete()
                throw e
            }
        }
    }
}

private sealed interface OpenState {
    data object Loading : OpenState
    data class Ready(val pdf: SimplePdf) : OpenState
    data class Failed(val messageRes: Int) : OpenState
}

@Composable
fun SimplePdfViewer(uri: Uri) {
    val context = LocalContext.current
    val state by produceState<OpenState>(OpenState.Loading, uri) {
        value = try {
            OpenState.Ready(withContext(Dispatchers.IO) { SimplePdf.open(context, uri) })
        } catch (e: SecurityException) {
            Log.w(TAG, "Password-protected PDF", e)
            OpenState.Failed(R.string.error_pdf_password)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open PDF", e)
            OpenState.Failed(R.string.error_pdf_open)
        } catch (e: OutOfMemoryError) {
            OpenState.Failed(R.string.error_pdf_open)
        }
    }
    when (val s = state) {
        OpenState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is OpenState.Failed -> CenteredMessage(s.messageRes)
        is OpenState.Ready -> {
            DisposableEffect(s.pdf) { onDispose { s.pdf.close() } }
            Pages(s.pdf)
        }
    }
}

@Composable
private fun Pages(pdf: SimplePdf) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val maxX = widthPx * (scale - 1f) / 2f
        val transform = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 4f)
            val limit = widthPx * (scale - 1f) / 2f
            offset = if (scale == 1f) Offset.Zero else Offset((offset.x + pan.x).coerceIn(-limit, limit), 0f)
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .transformable(transform, lockRotationOnZoomPan = true)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x.coerceIn(-maxX, maxX)
                },
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(pdf.pageCount) { i ->
                PageImage(pdf, i, widthPx * 2)
            }
        }
    }
}

@Composable
private fun PageImage(pdf: SimplePdf, index: Int, renderWidth: Int) {
    val bmp by produceState<ImageBitmap?>(null, index, renderWidth) {
        value = runCatching { pdf.render(index, renderWidth).asImageBitmap() }
            .onFailure { Log.w(TAG, "Couldn't render page $index", it) }
            .getOrNull()
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        shadowElevation = 2.dp,
        color = androidx.compose.ui.graphics.Color.White,
        modifier = Modifier.fillMaxWidth().aspectRatio(pdf.ratios.getOrElse(index) { 0.77f }),
    ) {
        val b = bmp
        if (b != null) {
            Image(b, contentDescription = null, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxSize())
        } else {
            Box(contentAlignment = Alignment.Center) {
                Text("${index + 1}", color = androidx.compose.ui.graphics.Color.Gray)
            }
        }
    }
}
