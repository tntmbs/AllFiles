package com.allfiles.app.ui.viewers.pdf

import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.automirrored.filled.Redo
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.util.Log
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.pdf.PageRect
import com.allfiles.app.files.pdf.PdfPages
import com.allfiles.app.files.pdf.PdfProtectedException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** PDFs bigger than this aren't loaded for page editing (each change keeps a copy for Undo). */
const val MAX_PDF_EDIT_BYTES = 60L * 1024 * 1024
private const val MAX_UNDO = 10

/** Something to put on a page once the user taps where. */
sealed interface PdfPlacement {
    data class TextBox(val text: String, val sizePt: Float, val color: Int, val cover: Boolean) : PdfPlacement
    class Picture(val bitmap: Bitmap) : PdfPlacement
}

/** The page editor's state: the edited file, Undo copies and page pictures. */
class PdfPagesState(private val app: Application, private val scope: CoroutineScope, original: ByteArray, count: Int) {
    var bytes: ByteArray = original
        private set
    var pageCount by mutableIntStateOf(count)
        private set
    /** Changes whenever the file changes, so page pictures are drawn again. */
    var version by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var selected by mutableIntStateOf(0)
    var placing by mutableStateOf<PdfPlacement?>(null)

    private val undo = ArrayDeque<ByteArray>()
    private val redo = ArrayDeque<ByteArray>()
    private var undoCount by mutableIntStateOf(0)
    private var redoCount by mutableIntStateOf(0)
    val canRedo: Boolean get() = redoCount > 0 && !busy
    private var changes by mutableIntStateOf(0)
    val canUndo: Boolean get() = undoCount > 0 && !busy
    val dirty: Boolean get() = changes > 0

    // ---------------------------------------------------------------- page pictures
    private val renderLock = Mutex()
    private var renderer: PdfRenderer? = null
    private var rendererVersion = -1
    private var pfd: ParcelFileDescriptor? = null
    private val renderFile = File(app.cacheDir, "pdf-pages-${System.nanoTime()}.pdf")
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    suspend fun render(index: Int, widthPx: Int): Bitmap? {
        val v = version
        val key = "$v:$index:$widthPx"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            renderLock.withLock {
                runCatching {
                    if (rendererVersion != v || renderer == null) {
                        closeRenderer()
                        renderFile.writeBytes(bytes)
                        val fd = ParcelFileDescriptor.open(renderFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        pfd = fd
                        renderer = PdfRenderer(fd)
                        rendererVersion = v
                    }
                    val r = renderer!!
                    if (index !in 0 until r.pageCount) return@runCatching null
                    r.openPage(index).use { page ->
                        val w = widthPx.coerceIn(16, 2000)
                        val h = (w.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(16, 4000)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.onFailure { Log.w("AllFiles-PDF", "Couldn't draw page $index", it) }.getOrNull()
            }
        }?.also { cache.put(key, it) }
    }

    private fun closeRenderer() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        renderer = null
        pfd = null
    }

    fun close() {
        scope.launch(Dispatchers.IO) {
            renderLock.withLock {
                closeRenderer()
                renderFile.delete()
            }
        }
        cache.evictAll()
    }

    // ---------------------------------------------------------------- changes

    /** Runs a change on a background thread. [change] returns the new file, or null when it doesn't apply. */
    private fun change(newSelection: ((Int) -> Int)? = null, change: (ByteArray) -> ByteArray?) {
        if (busy) return
        busy = true
        val before = bytes
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) { change(before)?.let { it to PdfPages.pageCount(it) } }
            }.onFailure { Log.w("AllFiles-PDF", "Page change failed", it) }
            val value = result.getOrNull()
            if (value != null) {
                undo.addLast(before)
                while (undo.size > MAX_UNDO) undo.removeFirst()
                undoCount = undo.size
                redo.clear()
                redoCount = 0
                bytes = value.first
                pageCount = value.second
                changes++
                version++
                newSelection?.let { selected = it(selected).coerceIn(0, pageCount - 1) }
            } else if (result.isFailure) {
                Toast.makeText(app, if (result.exceptionOrNull() is PdfProtectedException) R.string.pdf_other_protected else R.string.pdf_pages_error, Toast.LENGTH_LONG).show()
            }
            busy = false
        }
    }

    fun undo() { if (canUndo) step(undo, redo) }
    fun redo() { if (canRedo) step(redo, undo) }

    private fun step(from: ArrayDeque<ByteArray>, to: ArrayDeque<ByteArray>) {
        to.addLast(bytes)
        bytes = from.removeLast()
        undoCount = undo.size
        redoCount = redo.size
        changes++
        scope.launch {
            pageCount = runCatching { withContext(Dispatchers.Default) { PdfPages.pageCount(bytes) } }.getOrDefault(pageCount)
            selected = selected.coerceIn(0, pageCount - 1)
            version++
        }
    }

    fun rotate(degrees: Int) = selected.let { i -> change { PdfPages.rotate(it, i, degrees) } }
    fun delete() = selected.let { i -> change({ it.coerceAtMost(pageCount - 2) }) { PdfPages.delete(it, i) } }
    fun moveEarlier() = selected.let { i -> if (i > 0) change({ i - 1 }) { PdfPages.move(it, i, i - 1) } }
    fun moveLater() = selected.let { i -> if (i < pageCount - 1) change({ i + 1 }) { PdfPages.move(it, i, i + 1) } }
    fun duplicate() = selected.let { i -> change({ i + 1 }) { PdfPages.duplicate(it, i) } }
    fun addBlank() = selected.let { i -> change({ i + 1 }) { PdfPages.addBlank(it, i) } }

    /** Adds all pages of the PDF at [uri] after the selected page. */
    fun insertPdf(uri: Uri) = selected.let { i ->
        change({ i + 1 }) { current ->
            val other = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (other.size + current.size > MAX_PDF_EDIT_BYTES) throw java.io.IOException("too large together")
            PdfPages.insert(current, i, other)
        }
    }

    /** Saves some of the pages as a new PDF at [uri]. */
    fun export(ranges: List<IntRange>, uri: Uri) {
        val from = bytes
        busy = true
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) {
                    val out = PdfPages.extract(from, ranges)
                    app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(out) }
                }
            }.onFailure { Log.w("AllFiles-PDF", "Couldn't save the pages", it) }.isSuccess
            Toast.makeText(app, if (ok) R.string.pdf_pages_saved else R.string.error_generic, Toast.LENGTH_LONG).show()
            busy = false
        }
    }

    fun numberPages(place: PdfPages.NumberPlace, firstPage: Int, startAt: Int, total: Boolean) =
        change { PdfPages.numberPages(it, place, firstPage, startAt, total) }

    /** Writes [text] across every page, see-through. */
    fun watermark(text: String, color: Int, diagonal: Boolean) = change { current ->
        val flat = textBitmap(PdfPlacement.TextBox(text, 48f, color and 0xFFFFFF or (0x40 shl 24), false), maxWidthPx = 2400, scale = 3f)
        val picture = if (!diagonal) flat else Bitmap.createBitmap(flat, 0, 0, flat.width, flat.height, Matrix().apply { postRotate(-45f) }, true)
        PdfPages.watermark(current, picture.width, picture.height, 0.8f) { doc, rotation ->
            LosslessFactory.createFromImage(doc, upright(picture, rotation))
        }
    }

    /** Puts [what] on the selected page, centred on the tapped point (u, v: fractions of the shown page). */
    fun place(what: PdfPlacement, u: Float, v: Float) {
        placing = null
        val index = selected
        change { current ->
            val (pw, ph) = PdfPages.shownSize(current, index) ?: return@change null
            val picture: Bitmap
            val wPt: Float
            val hPt: Float
            when (what) {
                is PdfPlacement.TextBox -> {
                    // Draw the text at 4 pixels per point so it stays sharp when zoomed.
                    val scale = 4f
                    picture = textBitmap(what, maxWidthPx = (pw * 0.9f * scale).toInt(), scale = scale)
                    wPt = picture.width / scale
                    hPt = picture.height / scale
                }
                is PdfPlacement.Picture -> {
                    picture = what.bitmap
                    wPt = pw * 0.4f
                    hPt = wPt * picture.height / picture.width
                }
            }
            val fw = (wPt / pw).coerceAtMost(1f)
            val fh = (hPt / ph).coerceAtMost(1f)
            val left = (u - fw / 2).coerceIn(0f, 1f - fw)
            val top = (v - fh / 2).coerceIn(0f, 1f - fh)
            PdfPages.placeImage(current, index, PageRect(left, top, left + fw, top + fh)) { doc, rotation ->
                // Turn the picture back by the page's rotation so it shows upright.
                val upright = upright(picture, rotation)
                if (upright.hasAlpha()) LosslessFactory.createFromImage(doc, upright) else JPEGFactory.createFromImage(doc, upright, 0.9f)
            }
        }
    }

    companion object {
        /** Loads the file for page editing. Throws [PdfProtectedException] for protected files. */
        suspend fun open(app: Application, scope: CoroutineScope, bytes: ByteArray): PdfPagesState {
            val count = withContext(Dispatchers.Default) {
                PDFBoxResourceLoader.init(app)
                try {
                    PdfPages.check(bytes)
                } catch (e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
                    throw PdfProtectedException()
                }
            }
            return PdfPagesState(app, scope, bytes, count)
        }

        private fun upright(picture: Bitmap, rotation: Int): Bitmap = if (rotation % 360 == 0) picture else {
            Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, Matrix().apply { postRotate(-rotation.toFloat()) }, true)
        }

        fun textBitmap(t: PdfPlacement.TextBox, maxWidthPx: Int, scale: Float): Bitmap {
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                textSize = t.sizePt * scale
                color = t.color
            }
            val natural = t.text.lines().maxOfOrNull { paint.measureText(it) }?.toInt()?.plus(2) ?: 1
            val width = natural.coerceIn(1, maxWidthPx.coerceAtLeast(1))
            val layout = StaticLayout.Builder.obtain(t.text, 0, t.text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .build()
            val pad = (t.sizePt * scale * 0.25f).toInt()
            val bmp = Bitmap.createBitmap(width + 2 * pad, layout.height + 2 * pad, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            if (t.cover) canvas.drawColor(android.graphics.Color.WHITE)
            canvas.translate(pad.toFloat(), pad.toFloat())
            layout.draw(canvas)
            return bmp
        }

        /** Reads a picture for placing on a page, at most [maxSide] pixels on its longer side. */
        fun loadPicture(app: Application, uri: Uri, maxSide: Int = 1600): Bitmap =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > maxSide) {
                    val s = maxSide.toFloat() / longest
                    decoder.setTargetSize((info.size.width * s).toInt().coerceAtLeast(1), (info.size.height * s).toInt().coerceAtLeast(1))
                }
            }
    }
}

@Composable
private fun PageImage(state: PdfPagesState, index: Int, widthPx: Int, modifier: Modifier = Modifier) {
    val bmp by produceState<Bitmap?>(null, state.version, index, widthPx) { value = state.render(index, widthPx) }
    Box(modifier.background(Color.White), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) CircularProgressIndicator(Modifier.size(24.dp))
        else Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth())
    }
}

/** The page editor: a grid of pages; the selected page's tools are in the bar at the bottom. */
@Composable
fun PdfPagesEditor(state: PdfPagesState, modifier: Modifier = Modifier) {
    val placing = state.placing
    if (placing != null) {
        PlaceOnPage(state, placing, modifier)
        return
    }
    val context = LocalContext.current
    val app = context.applicationContext as Application
    var textDialog by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            runCatching { PdfPagesState.loadPicture(app, uri) }
                .onSuccess { state.placing = PdfPlacement.Picture(it) }
                .onFailure { Toast.makeText(context, R.string.error_image_open, Toast.LENGTH_LONG).show() }
        }
    }
    var signing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var numbering by remember { mutableStateOf(false) }
    var marking by remember { mutableStateOf(false) }
    var toSave by remember { mutableStateOf<List<IntRange>>(emptyList()) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) state.insertPdf(uri) }
    val savePages = rememberLauncherForActivityResult(com.allfiles.app.ui.file.CreateDocumentAs()) { uri -> if (uri != null && toSave.isNotEmpty()) state.export(toSave, uri) }
    Column(modifier.background(MaterialTheme.colorScheme.surface)) {
        val thumbPx = with(LocalDensity.current) { 170.dp.roundToPx() }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            items(state.pageCount, key = { "${state.version}-$it" }) { i ->
                val selected = i == state.selected
                Card(
                    onClick = { state.selected = i },
                    border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    PageImage(state, i, thumbPx, Modifier.fillMaxWidth().padding(6.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant))
                    Text(
                        stringResource(R.string.pdf_page_n, i + 1),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp),
                    )
                }
            }
        }
        HorizontalDivider()
        val enabled = !state.busy
        // Earlier / later follow the reading direction: in Hebrew "earlier" points right.
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.busy) CircularProgressIndicator(Modifier.padding(horizontal = 12.dp).size(24.dp))
            Tool(Icons.AutoMirrored.Filled.Undo, R.string.action_undo, state.canUndo) { state.undo() }
            Tool(Icons.AutoMirrored.Filled.Redo, R.string.action_redo, state.canRedo) { state.redo() }
            Tool(Icons.AutoMirrored.Filled.RotateLeft, R.string.pdf_rotate_left, enabled) { state.rotate(-90) }
            Tool(Icons.AutoMirrored.Filled.RotateRight, R.string.pdf_rotate_right, enabled) { state.rotate(90) }
            Tool(if (rtl) Icons.Filled.ArrowForward else Icons.Filled.ArrowBack, R.string.pdf_move_earlier, enabled && state.selected > 0, mirror = false) { state.moveEarlier() }
            Tool(if (rtl) Icons.Filled.ArrowBack else Icons.Filled.ArrowForward, R.string.pdf_move_later, enabled && state.selected < state.pageCount - 1, mirror = false) { state.moveLater() }
            Tool(Icons.Filled.ContentCopy, R.string.pdf_duplicate, enabled) { state.duplicate() }
            Tool(Icons.Filled.NoteAdd, R.string.pdf_add_blank, enabled) { state.addBlank() }
            Tool(Icons.Filled.TextFields, R.string.pdf_add_text, enabled) { textDialog = true }
            Tool(Icons.Filled.AddPhotoAlternate, R.string.pdf_add_picture, enabled) { pickPicture.launch("image/*") }
            Tool(Icons.Filled.Draw, R.string.pdf_sign, enabled) { signing = true }
            Tool(Icons.Filled.LibraryAdd, R.string.pdf_add_pdf, enabled) { pickPdf.launch(arrayOf("application/pdf")) }
            Tool(Icons.Filled.ContentCut, R.string.pdf_save_pages, enabled) { saving = true }
            Tool(Icons.Filled.Tag, R.string.pdf_number_pages, enabled) { numbering = true }
            Tool(Icons.Filled.WaterDrop, R.string.pdf_watermark, enabled) { marking = true }
            Tool(Icons.Filled.Delete, R.string.pdf_delete, enabled && state.pageCount > 1) { confirmDelete = true }
        }
    }
    if (signing) SignatureDialog(onDismiss = { signing = false }) { state.placing = PdfPlacement.Picture(it); signing = false }
    if (saving) PagesDialog(state.pageCount, state.selected, onDismiss = { saving = false }) { ranges, label -> saving = false; toSave = ranges; savePages.launch("$label.pdf" to "application/pdf") }
    if (numbering) NumbersDialog(state.pageCount, onDismiss = { numbering = false }) { place, first, start, total -> numbering = false; state.numberPages(place, first, start, total) }
    if (marking) WatermarkDialog(onDismiss = { marking = false }) { text, color, diagonal -> marking = false; state.watermark(text, color, diagonal) }
    if (textDialog) TextDialog(onDismiss = { textDialog = false }) { state.placing = it; textDialog = false }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.pdf_delete_confirm, state.selected + 1)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; state.delete() }) { Text(stringResource(R.string.pdf_delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun Tool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, enabled: Boolean, mirror: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier.clickable(enabled = enabled, onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        Icon(icon, contentDescription = null, tint = tint)
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = tint, maxLines = 1)
    }
}

/** Shows the selected page large; a tap puts the text or picture there. */
@Composable
private fun PlaceOnPage(state: PdfPagesState, what: PdfPlacement, modifier: Modifier) {
    Column(modifier.background(MaterialTheme.colorScheme.surface)) {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Text(stringResource(R.string.pdf_place_hint), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { state.placing = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(12.dp), contentAlignment = Alignment.TopCenter) {
            val widthPx = constraints.maxWidth
            val bmp by produceState<Bitmap?>(null, state.version, state.selected, widthPx) { value = state.render(state.selected, widthPx) }
            val b = bmp
            if (b == null) CircularProgressIndicator()
            else {
                // Fit the page into the space, keeping its shape.
                val ratio = b.width.toFloat() / b.height
                Image(
                    b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .then(if (constraints.maxWidth / ratio <= constraints.maxHeight) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                        .aspectRatio(ratio, matchHeightConstraintsFirst = constraints.maxWidth / ratio > constraints.maxHeight)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .pointerInput(what) {
                            detectTapGestures { p -> state.place(what, p.x / size.width, p.y / size.height) }
                        },
                )
            }
        }
    }
}

internal val TEXT_COLORS = listOf(0xFF000000.toInt(), 0xFFD32F2F.toInt(), 0xFF1565C0.toInt(), 0xFF2E7D32.toInt())

@Composable
private fun TextDialog(onDismiss: () -> Unit, onDone: (PdfPlacement.TextBox) -> Unit) {
    var text by remember { mutableStateOf("") }
    var size by remember { mutableStateOf(12f) }
    var color by remember { mutableIntStateOf(TEXT_COLORS[0]) }
    var cover by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pdf_add_text)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it },
                    label = { Text(stringResource(R.string.pdf_text_label)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.pdf_text_size), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(9f, 12f, 16f, 24f).forEach { s ->
                        FilterChip(selected = size == s, onClick = { size = s }, label = { Text(s.toInt().toString()) })
                    }
                }
                Text(stringResource(R.string.pdf_text_color), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TEXT_COLORS.forEach { c ->
                        Box(
                            Modifier.size(32.dp)
                                .background(Color(c), CircleShape)
                                .border(if (c == color) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable { color = c },
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(cover, { cover = it })
                    Text(stringResource(R.string.pdf_text_cover), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onDone(PdfPlacement.TextBox(text.trimEnd(), size, color, cover)) }) {
                Text(stringResource(R.string.action_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
