package com.allfiles.app.ui.viewers.misc

import android.annotation.SuppressLint
import android.app.Application
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.theme.LocalIsDark
import com.allfiles.app.ui.viewers.office.CenteredMessage
import com.allfiles.app.ui.viewers.office.CenteredProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

private const val BOOK_HOST = "https://book.allfiles.local/"

class EpubViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var book by mutableStateOf<EpubBook?>(null)
        private set
    var chapter by mutableIntStateOf(0)

    init {
        viewModelScope.launch {
            try {
                book = withContext(Dispatchers.IO) {
                    EpubBook.read(getApplication<Application>().appContainer.fileAccess.readAll(file.readUri, EpubBook.MAX_TOTAL))
                }
                if (book?.chapters.isNullOrEmpty()) errorRes = R.string.error_epub_open
            } catch (e: Throwable) {
                errorRes = R.string.error_epub_open
            } finally {
                loading = false
            }
        }
    }

    /** Prints the book's text (without its pictures and styles), chapter after chapter. */
    override val canPrintHtml: Boolean get() = book != null
    override fun printHtml(): String? {
        val b = book ?: return null
        val body = StringBuilder()
        for (c in b.chapters) {
            val html = b.files[c.path]?.toString(Charsets.UTF_8) ?: continue
            val inner = html.substringAfter("<body", "").substringAfter('>', html).substringBeforeLast("</body>")
            body.append("<div dir=\"auto\" style=\"page-break-after:always\">")
                .append(inner.replace(Regex("<img[^>]*>", RegexOption.IGNORE_CASE), ""))
                .append("</div>")
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>${HtmlExport.escape(b.title ?: file.facts.name)}</title></head><body>$body</body></html>"
    }

    // ------------------------------------------------------------------ editing

    private var editingState by mutableStateOf(false)

    /** Book details as they are in the file, and as the user typed them. */
    var savedMeta by mutableStateOf(com.allfiles.app.files.misc.EpubMeta("", "", ""))
        private set
    var meta by mutableStateOf(com.allfiles.app.files.misc.EpubMeta("", "", ""))

    /** Chapters the user changed: path -> the chapter's new XHTML. */
    var chapterEdits by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    private var lastSaved: ByteArray? = null

    private class State(val book: EpubBook?, val edits: Map<String, String>, val meta: com.allfiles.app.files.misc.EpubMeta)
    private val history = com.allfiles.app.ui.viewers.EditSteps(
        capture = { State(book, chapterEdits, meta) },
        restore = { s: State -> book = s.book; chapterEdits = s.edits; meta = s.meta; keepChapter(); shape++ },
    )
    val steps: com.allfiles.app.ui.viewers.EditSteps<*> get() = history

    /** Goes up when paragraphs or chapters come or go other than by typing. */
    var shape by mutableIntStateOf(0)
        private set
    private var savedBook: EpubBook? = null
    var message by mutableStateOf<Int?>(null)

    private fun keepChapter() { chapter = chapter.coerceIn(0, ((book?.chapters?.size ?: 1) - 1).coerceAtLeast(0)) }

    fun changeMeta(new: com.allfiles.app.files.misc.EpubMeta) { history.before("meta"); meta = new }

    /** Changes the chapters of the book; [open] is the chapter to show then. */
    private fun rebuild(open: Int, block: (EpubBook) -> EpubBook?) {
        val b = book ?: return
        viewModelScope.launch {
            val new = withContext(Dispatchers.Default) { runCatching { block(b) }.getOrNull() }
            if (book !== b || !editingState) return@launch
            if (new == null) { message = R.string.epub_cant_change_chapters; return@launch }
            history.before()
            book = new
            chapterEdits = chapterEdits.filterKeys { it in new.files }
            chapter = open
            keepChapter()
            shape++
        }
    }

    fun moveChapter(from: Int, to: Int) = rebuild(if (chapter == from) to else if (chapter == to) from else chapter) { com.allfiles.app.files.misc.EpubChapters.move(it, from, to) }
    fun removeChapter(i: Int) = rebuild(if (i < chapter) chapter - 1 else chapter) { com.allfiles.app.files.misc.EpubChapters.remove(it, i) }
    fun addChapter(title: String, text: String) = chapter.let { at -> rebuild(at + 1) { com.allfiles.app.files.misc.EpubChapters.add(it, at, title.trim(), paragraphsOf(text)) } }

    fun addParagraphs(text: String) {
        val path = openPath ?: return
        val new = com.allfiles.app.files.misc.EpubChapters.addParagraphs(chapterSource(path), paragraphsOf(text))
        if (new == null) { message = R.string.epub_cant_change_chapters; return }
        history.split()
        setChapterSource(path, new)
        history.split()
        shape++
    }

    private fun paragraphsOf(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    override val canEdit: Boolean get() = !loading && errorRes == null && book?.opfPath?.isNotEmpty() == true
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = editingState && (meta != savedMeta || chapterEdits.isNotEmpty() || book !== savedBook)

    private fun opfText(): String? = book?.let { b -> b.files[b.opfPath]?.toString(Charsets.UTF_8) }

    override fun startEditing() {
        if (!canEdit) return
        val m = com.allfiles.app.files.misc.EpubEdit.metadata(opfText() ?: return)
        savedMeta = m
        meta = m
        chapterEdits = emptyMap()
        savedBook = book
        history.clear()
        editingState = true
    }

    override fun discardChanges() {
        meta = savedMeta
        chapterEdits = emptyMap()
        if (editingState) book = savedBook
        history.clear()
        keepChapter()
        editingState = false
    }

    /** The chapter's XHTML as it is now (with the user's changes). */
    fun chapterSource(path: String): String =
        chapterEdits[path] ?: book?.files?.get(path)?.toString(Charsets.UTF_8) ?: ""

    fun setChapterSource(path: String, text: String) {
        val original = book?.files?.get(path)?.toString(Charsets.UTF_8)
        history.before(path)
        chapterEdits = if (text == original) chapterEdits - path else chapterEdits + (path to text)
    }

    // The AI chat reads the whole book, and can change the plain paragraphs of the chapter on screen.
    private var beforeAi: Map<String, String>? = null
    private var blocksOf: Pair<String, List<com.allfiles.app.files.misc.TextBlock>> = "" to emptyList()
    private val openPath: String? get() = book?.chapters?.let { c -> c.getOrNull(chapter.coerceIn(0, (c.size - 1).coerceAtLeast(0)))?.path }

    private fun openBlocks(): List<com.allfiles.app.files.misc.TextBlock> {
        val source = chapterSource(openPath ?: return emptyList())
        if (blocksOf.first != source) blocksOf = source to com.allfiles.app.files.misc.EpubEdit.textBlocks(source, includeBlank = true)
        return blocksOf.second
    }

    override val supportsAiChat: Boolean get() = !loading && errorRes == null && book != null
    override val supportsAi: Boolean get() = canEdit && openBlocks().any { it.text.isNotBlank() }
    override val aiPart: String? get() = openPath
    override suspend fun showAiPart(part: String?): Boolean {
        val i = book?.chapters?.indexOfFirst { it.path == part } ?: -1
        if (i < 0) return false
        chapter = i
        return true
    }

    override fun aiPayload() = com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_PARAGRAPHS, paragraphs = openBlocks().map { it.text }, keepCount = true)

    override suspend fun aiExtra(): String? {
        val b = book ?: return null
        val open = openPath
        val edits = chapterEdits
        return withContext(Dispatchers.Default) {
            buildString {
                append("An e-book").append(b.title?.let { ", \"$it\"" } ?: "").append(", ${b.chapters.size} chapters. The text of all of them:\n")
                b.chapters.forEachIndexed { i, c ->
                    val html = edits[c.path] ?: b.files[c.path]?.toString(Charsets.UTF_8) ?: return@forEachIndexed
                    append("[Chapter ${i + 1}: ${c.label}").append(if (c.path == open) ", the one on screen]\n" else "]\n")
                    append(com.allfiles.app.files.TextExtractor.xmlText(html.substring(html.indexOf("<body", ignoreCase = true).coerceAtLeast(0))).lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")).append('\n')
                }
            }
        }
    }

    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val path = openPath ?: return false
        val texts = result.paragraphs ?: return false
        val old = openBlocks()
        if (texts.size != old.size) return false
        if (!editingState) startEditing()
        beforeAi = chapterEdits
        history.split()
        val changes = texts.indices.filter { texts[it] != old[it].text }.associateWith { texts[it] }
        setChapterSource(path, com.allfiles.app.files.misc.EpubEdit.replaceBlocks(chapterSource(path), changes))
        return true
    }

    override fun undoAi() {
        beforeAi?.let { old ->
            history.before()
            chapterEdits = old.filterKeys { it in (book?.files ?: emptyMap()) }
            shape++
        }
        beforeAi = null
    }

    private fun buildFiles(): Map<String, ByteArray> {
        val b = book ?: throw IllegalStateException("no book")
        val files = LinkedHashMap(b.files)
        if (meta != savedMeta) {
            val opf = opfText() ?: throw IllegalStateException("no opf")
            files[b.opfPath] = com.allfiles.app.files.misc.EpubEdit.setMetadata(opf, savedMeta, meta).toByteArray(Charsets.UTF_8)
        }
        for ((path, text) in chapterEdits) files[path] = text.toByteArray(Charsets.UTF_8)
        return files
    }

    override suspend fun serialize(): ByteArray = withContext(Dispatchers.Default) {
        com.allfiles.app.files.misc.EpubEdit.write(buildFiles()).also { lastSaved = it }
    }

    /**
     * Opens the new book again: same chapters, the new details, the changed chapters as typed, and no chapter
     * that was well-formed XML has become broken (reading apps refuse broken chapters).
     */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.Default) {
        val b = book ?: return@withContext R.string.error_save_failed
        for ((path, text) in chapterEdits) {
            val before = b.files[path]?.toString(Charsets.UTF_8) ?: continue
            if (com.allfiles.app.files.misc.EpubEdit.wellFormed(before) && !com.allfiles.app.files.misc.EpubEdit.wellFormed(text)) {
                return@withContext R.string.epub_html_broken
            }
        }
        val back = runCatching { EpubBook.read(bytes) }.getOrNull() ?: return@withContext R.string.error_save_check_format
        val mimetypeFirst = bytes.size > 38 && String(bytes, 30, 8, Charsets.US_ASCII) == "mimetype"
        val opf = back.files[back.opfPath]?.toString(Charsets.UTF_8) ?: return@withContext R.string.error_save_check_format
        val m = com.allfiles.app.files.misc.EpubEdit.metadata(opf)
        val ok = mimetypeFirst && back.chapters.size == b.chapters.size &&
            m.title == meta.title.trim() && m.author == meta.author.trim() && m.language == meta.language.trim() &&
            chapterEdits.all { (path, text) -> back.files[path]?.toString(Charsets.UTF_8) == text }
        if (ok) null else R.string.error_save_check_format
    }

    override fun markSaved() {
        val bytes = lastSaved ?: return
        val b = runCatching { EpubBook.read(bytes) }.getOrNull() ?: return
        book = b
        savedBook = b
        history.clear()
        val m = com.allfiles.app.files.misc.EpubEdit.metadata(b.files[b.opfPath]?.toString(Charsets.UTF_8) ?: "")
        savedMeta = m
        meta = m
        chapterEdits = emptyMap()
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { EpubViewModel(app, file) } }
    }
}

@Composable
fun EpubViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: EpubViewModel = viewModel(key = "epub-${file.recent.id}", factory = EpubViewModel.factory(app, file))
    androidx.compose.runtime.DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    val book = vm.book
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null || book == null -> CenteredMessage(vm.errorRes ?: R.string.error_epub_open)
        vm.isEditing -> EpubEditor(vm, book)
        else -> Reader(vm, book)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Reader(vm: EpubViewModel, book: EpubBook) {
    val dark = LocalIsDark.current
    var showToc by remember { mutableStateOf(false) }
    val chapters = book.chapters
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = false // books don't need scripts; safer without
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.blockNetworkLoads = true
                        webViewClient = BookClient(book, dark)
                    }
                },
                update = { web ->
                    val url = BOOK_HOST + chapters[vm.chapter.coerceIn(0, chapters.size - 1)].path
                    if (web.url != url) web.loadUrl(url)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.chapter-- }, enabled = vm.chapter > 0) {
                Icon(Icons.AutoMirrored.Filled.NavigateBefore, stringResource(R.string.epub_previous))
            }
            TextButton(onClick = { showToc = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.AutoMirrored.Filled.List, null)
                Text(" " + stringResource(R.string.epub_chapter_of, vm.chapter + 1, chapters.size), textAlign = TextAlign.Center)
            }
            IconButton(onClick = { vm.chapter++ }, enabled = vm.chapter < chapters.size - 1) {
                Icon(Icons.AutoMirrored.Filled.NavigateNext, stringResource(R.string.epub_next))
            }
        }
    }
    if (showToc) {
        AlertDialog(
            onDismissRequest = { showToc = false },
            title = { Text(book.title ?: stringResource(R.string.epub_contents)) },
            text = {
                LazyColumn {
                    itemsIndexed(chapters) { i, c ->
                        DropdownMenuItem(text = { Text(c.label) }, onClick = { vm.chapter = i; showToc = false })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showToc = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Serves the book's files to the WebView from memory; everything else is blocked. */
private class BookClient(private val book: EpubBook, private val dark: Boolean) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url.toString()
        if (!url.startsWith(BOOK_HOST)) return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val path = EpubBook.resolve("", url.removePrefix(BOOK_HOST).substringBefore('#').substringBefore('?'))
        val data = book.files[path] ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        val mime = mimeOf(path)
        val bytes = if (mime.contains("html")) addReaderStyle(data) else data
        return WebResourceResponse(mime, if (mime.startsWith("text") || mime.contains("xml")) "utf-8" else null, ByteArrayInputStream(bytes))
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        !request.url.toString().startsWith(BOOK_HOST) // links to the internet are not followed

    /** Comfortable reading: margins, pictures fit the screen, dark colours in dark mode. */
    private fun addReaderStyle(html: ByteArray): ByteArray {
        val colors = if (dark) "background:#121212 !important;color:#e6e6e6 !important;" else ""
        val style = "<style>body{margin:16px !important;line-height:1.5;$colors}img,svg{max-width:100% !important;height:auto !important}" +
            (if (dark) "a{color:#8ab4f8}" else "") + "</style><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        val s = html.toString(Charsets.UTF_8)
        val i = s.indexOf("</head>", ignoreCase = true)
        return (if (i >= 0) s.substring(0, i) + style + s.substring(i) else style + s).toByteArray(Charsets.UTF_8)
    }

    private fun mimeOf(path: String) = when (path.substringAfterLast('.').lowercase()) {
        "xhtml", "xht" -> "application/xhtml+xml"
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }
}
