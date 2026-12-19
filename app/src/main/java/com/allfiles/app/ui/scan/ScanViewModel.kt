package com.allfiles.app.ui.scan

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.convert.Blocks
import com.allfiles.app.files.convert.Converted
import com.allfiles.app.files.convert.NothingToConvertException
import com.allfiles.app.files.convert.PdfTools
import com.allfiles.app.files.create.NewFiles
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.image.ImageFormat
import com.allfiles.app.files.image.ImageOps
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.scan.OcrEngine
import com.allfiles.app.files.scan.OcrLanguage
import com.allfiles.app.files.scan.ScanDraft
import com.allfiles.app.files.scan.ScanFilter
import com.allfiles.app.files.scan.ScanPage
import com.allfiles.app.files.scan.ScanRender
import com.allfiles.app.files.scan.TableBuilder
import com.allfiles.app.ui.create.errorText
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What the user came to do: a scan to keep, the text of a page, or a table. */
enum class ScanGoal { PAGES, TEXT, TABLE }

/** What came out of reading the pages, to check and fix before saving. */
sealed interface ScanResult {
    data class Text(val text: String) : ScanResult
    data class Table(val rows: List<List<String>>, val rtl: Boolean) : ScanResult
}

/** The pages being scanned. Every change is stored right away (see [ScanDraft]). */
class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val draft = ScanDraft(app)
    private val ocr = OcrEngine(app)

    var pages by mutableStateOf<List<ScanPage>>(emptyList())
        private set
    var loaded by mutableStateOf(false)
        private set
    var current by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
        private set
    /** Page being read, for the progress text (0 = not reading). */
    var reading by mutableIntStateOf(0)
        private set
    var result by mutableStateOf<ScanResult?>(null)
    var language by mutableStateOf(OcrLanguage.BOTH)
    val messages = Channel<Int>(Channel.BUFFERED)
    private var job: Job? = null

    init {
        viewModelScope.launch {
            pages = withContext(Dispatchers.IO) { draft.load() }
            loaded = true
        }
    }

    private fun change(list: List<ScanPage>) {
        pages = list
        current = current.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        viewModelScope.launch(Dispatchers.IO.limitedParallelism(1)) { store() }
    }

    private val storeLock = Any()
    private fun store() = synchronized(storeLock) { runCatching { draft.store(pages) } }

    /** Adds photos, or puts the first one in place of page [replace]. */
    fun add(uris: List<Uri>, replace: Int? = null) {
        if (uris.isEmpty()) return
        run {
            val new = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val (id, file) = draft.newFile()
                    getApplication<Application>().appContainer.fileAccess.copyToFile(uri, file)
                    // Fails here, with a message, if it isn't a picture.
                    ScanRender.decode(file, 64).recycle()
                    ScanPage(id, file)
                }
            }
            if (replace != null && replace in pages.indices) {
                // A retaken page keeps the look the user chose.
                val old = pages[replace]
                change(pages.toMutableList().also { it[replace] = new[0].copy(filter = old.filter, brightness = old.brightness, contrast = old.contrast) })
            } else {
                val at = pages.size
                change(pages + new)
                current = at
            }
        }
    }

    fun update(index: Int, block: (ScanPage) -> ScanPage) {
        if (index in pages.indices) change(pages.toMutableList().also { it[index] = block(it[index]) })
    }

    fun applyLookToAll(from: ScanPage) = change(pages.map { it.copy(filter = from.filter, brightness = from.brightness, contrast = from.contrast) })

    fun delete(index: Int) { if (index in pages.indices) change(pages.filterIndexed { i, _ -> i != index }) }

    fun move(from: Int, to: Int) {
        if (from !in pages.indices || to !in pages.indices) return
        change(pages.toMutableList().apply { add(to, removeAt(from)) })
        current = to
    }

    fun clear() {
        pages = emptyList()
        current = 0
        result = null
        viewModelScope.launch(Dispatchers.IO) { synchronized(storeLock) { draft.clear() } }
    }

    suspend fun preview(p: ScanPage, maxSide: Int): Bitmap? = withContext(Dispatchers.Default) {
        try { ScanRender.render(p, maxSide) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
    }

    suspend fun photo(p: ScanPage): Bitmap? = withContext(Dispatchers.IO) { runCatching { ScanRender.decode(p.file, 1600) }.getOrNull() }

    /** One job at a time, with a message when it fails. */
    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        job = viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.trySend(errorText(e))
            } catch (e: OutOfMemoryError) {
                messages.trySend(R.string.convert_too_big)
            } finally {
                busy = false
                reading = 0
            }
        }
    }

    fun cancel() { job?.cancel() }

    // ---------------------------------------------------------------- saving

    fun makePdf(done: suspend (Converted) -> Unit) = run {
        val list = pages
        val bytes = withContext(Dispatchers.Default) {
            PDFBoxResourceLoader.init(getApplication())
            PdfTools.toBytes { o ->
                PdfTools.fromPictures(list.size, true, o) { i ->
                    val b = ScanRender.render(list[i], 3000)
                    PdfTools.PagePicture(ImageOps.encode(b, ImageFormat.JPG, 85), b.width, b.height).also { b.recycle() }
                }
            }
        }
        done(Converted(bytes, "pdf", "application/pdf"))
    }

    /** One picture, or a ZIP of pictures when there are several pages. */
    fun makePictures(done: suspend (Converted) -> Unit) = run {
        val list = pages
        val made = withContext(Dispatchers.Default) {
            fun jpg(p: ScanPage) = ScanRender.render(p, 3500).let { b -> ImageOps.encode(b, ImageFormat.JPG, 92).also { b.recycle() } }
            if (list.size == 1) Converted(jpg(list[0]), "jpg", "image/jpeg")
            else {
                val out = ByteArrayOutputStream()
                ZipOutputStream(out).use { z ->
                    z.setLevel(0)
                    list.forEachIndexed { i, p -> z.putNextEntry(ZipEntry("%02d.jpg".format(java.util.Locale.US, i + 1))); z.write(jpg(p)); z.closeEntry() }
                }
                Converted(out.toByteArray(), "zip", "application/zip")
            }
        }
        done(made)
    }

    // ---------------------------------------------------------------- reading

    fun readText() = run {
        val parts = ArrayList<String>()
        pages.forEachIndexed { i, p ->
            reading = i + 1
            val b = withContext(Dispatchers.Default) { ScanRender.render(p, 2800, ScanFilter.CLEAN) }
            val plain = try { Blocks.joinLines(ocr.text(b, language).text).joinToString("\n") } finally { b.recycle() }
            parts.add(tableText(p, plain) ?: plain)
        }
        val text = parts.joinToString("\n\n").trim()
        if (text.isEmpty()) throw NothingToConvertException()
        result = ScanResult.Text(text)
    }

    /** Reading a page as plain text skips most cells of a table with lines. Then this gives its rows, with tabs between cells. */
    private suspend fun tableText(p: ScanPage, plain: String): String? {
        val (b, lines) = withContext(Dispatchers.Default) { ScanRender.forTable(p) }
        val rows = try { if (lines) TableBuilder.build(ocr.words(b, language)).rows else return null } finally { b.recycle() }
        val text = rows.joinToString("\n") { it.joinToString("\t").trimEnd() }
        fun size(s: String) = s.count { it.isLetterOrDigit() }
        return text.takeIf { size(it) > size(plain) * 1.1 }
    }

    fun readTable() = run {
        val rows = ArrayList<List<String>>()
        var rtlPages = 0
        pages.forEachIndexed { i, p ->
            reading = i + 1
            val b = withContext(Dispatchers.Default) { ScanRender.forTable(p).first }
            val table = try {
                TableBuilder.build(ocr.words(b, language))
            } finally {
                b.recycle()
            }
            rows += table.rows
            if (table.rtl) rtlPages++
        }
        if (rows.isEmpty()) throw NothingToConvertException()
        val cols = rows.maxOf { it.size }
        result = ScanResult.Table(rows.map { r -> List(cols) { c -> r.getOrElse(c) { "" } } }, rtlPages * 2 > pages.size)
    }

    fun makeTable(t: ScanResult.Table, sheetName: String, done: suspend (Converted) -> Unit) = run {
        // A cell read as "=..." is text from the page, not a formula.
        val safe = t.rows.map { r -> r.map { it.trimStart('=') } }
        val bytes = withContext(Dispatchers.Default) { NewFiles.sheet(sheetName, t.rtl, safe) }
        done(Converted(bytes, NewType.SPREADSHEET.ext, NewType.SPREADSHEET.mime))
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override fun onCleared() {
        // The engine may be in the middle of a page; free it when it's done.
        GlobalScope.launch(Dispatchers.Default) { ocr.release() }
    }
}

/** Recognised text as a Word document or a text file. */
fun textFile(text: String, type: NewType): Converted =
    if (type == NewType.DOCUMENT) Converted(DocxIO.create(Blocks.fromText(text)), type.ext, type.mime)
    else Converted(text.toByteArray(), NewType.TEXT.ext, NewType.TEXT.mime)
