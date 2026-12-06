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
