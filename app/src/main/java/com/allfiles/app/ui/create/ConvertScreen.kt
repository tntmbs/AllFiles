package com.allfiles.app.ui.create

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMerge
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.FileTypeDetector
import com.allfiles.app.files.Kind
import com.allfiles.app.files.convert.Blocks
import com.allfiles.app.files.convert.Converted
import com.allfiles.app.files.convert.Converter
import com.allfiles.app.files.convert.PdfTools
import com.allfiles.app.files.convert.Target
import com.allfiles.app.files.pdf.PdfProtectedException
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.KindTile
import com.allfiles.app.ui.common.formatSize
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private enum class Tool { MENU, CONVERT, MERGE, SPLIT, PICTURES }

private data class Picked(val uri: Uri, val name: String, val size: Long, val kind: Kind, val ext: String) {
    val title get() = if (ext.isNotEmpty() && name.endsWith(".$ext", ignoreCase = true)) name.dropLast(ext.length + 1) else name
}

private const val MAX_PICTURES = 200

/**
 * Converts a file to another type, joins and splits PDFs, and makes one PDF from many pictures. The original files are
 * only read. [recentId]: start by converting a file that is already open in the app (0 = show the menu).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ConvertScreen(recentId: Long, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tool by rememberSaveable { mutableStateOf(if (recentId > 0) Tool.CONVERT else Tool.MENU) }
    // Saved as addresses, so the list is still there when Android closes the app behind the file picker.
    var uris by rememberSaveable { mutableStateOf(listOf<String>()) }
    var files by remember { mutableStateOf(listOf<Picked>()) }
    var busy by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf(0) }
    var ranges by rememberSaveable { mutableStateOf("") }
    var everyPage by rememberSaveable { mutableStateOf(false) }
    val fail: (Int) -> Unit = { scope.launch { snackbar.showSnackbar(context.getString(it)) } }
    // A secret or private file gives a result that stays out of Recents too.
    val saver = rememberFileSaver(onSaved = onOpen, onError = fail, hidden = { recentId > 0 && c.recents.get(recentId)?.hidden == true })

    /** Runs [block] in the background, then asks where to save what it made. */
    fun work(name: String, block: suspend () -> Converted) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val r = withContext(Dispatchers.Default) { PDFBoxResourceLoader.init(app); block() }
                saver.save(r.bytes, name, r.ext, r.mime)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is Exception || e is OutOfMemoryError) fail(errorText(e)) else throw e
            } finally {
                busy = false
            }
        }
    }

    suspend fun <T> withCopies(list: List<Picked>, block: suspend (List<File>) -> T): T {
        val dir = File(app.cacheDir, "pdf-tools-${System.nanoTime()}").apply { mkdirs() }
        return try {
            block(list.mapIndexed { i, p -> File(dir, "$i.pdf").also { c.fileAccess.copyToFile(p.uri, it) } })
        } finally {
            dir.deleteRecursively()
        }
    }

    LaunchedEffect(Unit) {
        if (recentId > 0 && uris.isEmpty()) c.recents.get(recentId)?.let { uris = listOf(it.uri) } ?: run { tool = Tool.MENU }
    }
    LaunchedEffect(uris, tool) {
        val known = files.associateBy { it.uri.toString() }
        val recentName = if (recentId > 0) c.recents.get(recentId) else null
        files = withContext(Dispatchers.IO) {
            uris.mapNotNull { s ->
                known[s] ?: runCatching {
                    val uri = s.toUri()
                    val facts = c.fileAccess.facts(uri)
                    val name = recentName?.takeIf { it.uri == s }?.name?.ifBlank { null } ?: facts.name
                    val type = FileTypeDetector.detect(name, facts.mimeType, c.fileAccess.readHeader(uri))
                    Picked(uri, name, facts.size, type.kind, type.extension)
                }.getOrNull()
            }
        }
        if (files.size < uris.size) { uris = files.map { it.uri.toString() }; fail(R.string.error_open_failed) }
        // Only matching files for the PDF and picture tools.
        val wanted = when (tool) { Tool.MERGE, Tool.SPLIT -> Kind.PDF; Tool.PICTURES -> Kind.IMAGE; else -> null }
        if (wanted != null && files.any { it.kind != wanted }) {
            files = files.filter { it.kind == wanted }
            uris = files.map { it.uri.toString() }
            fail(if (wanted == Kind.PDF) R.string.convert_only_pdf else R.string.convert_only_pictures)
        }
        pages = 0
        if (tool == Tool.SPLIT && files.size == 1) {
            busy = true
            try {
                pages = withContext(Dispatchers.IO) { PDFBoxResourceLoader.init(app); withCopies(files) { PdfTools.pages(it[0]) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                uris = emptyList()
                fail(errorText(e))
            } finally {
                busy = false
            }
        }
    }

    fun add(list: List<Uri>) { if (list.isNotEmpty()) uris = (uris + list.map { it.toString() }).distinct().take(MAX_PICTURES) }
    val pickOne = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) uris = listOf(it.toString()) }
    val pickMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { add(it) }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { add(it) }
    fun pick() {
        try {
            when (tool) {
                Tool.CONVERT -> pickOne.launch(arrayOf("*/*"))
                Tool.SPLIT -> pickOne.launch(arrayOf("application/pdf"))
                Tool.MERGE -> pickMany.launch(arrayOf("application/pdf"))
                Tool.PICTURES -> pickPhotos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                Tool.MENU -> Unit
            }
        } catch (_: Exception) {
            fail(R.string.error_no_app)
        }
    }
    fun back() {
        if (tool == Tool.MENU || recentId > 0) onBack() else { tool = Tool.MENU; uris = emptyList(); ranges = ""; everyPage = false }
    }
    androidx.activity.compose.BackHandler(enabled = tool != Tool.MENU && recentId == 0L) { back() }

    val title = when (tool) {
        Tool.MENU, Tool.CONVERT -> R.string.convert_title
        Tool.MERGE -> R.string.convert_merge
        Tool.SPLIT -> R.string.convert_split
        Tool.PICTURES -> R.string.convert_pictures
    }
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(title)) }, navigationIcon = { BackButton(::back) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (tool == Tool.MENU) {
                MenuCard(Icons.Filled.SwapHoriz, R.string.convert_file, R.string.convert_file_body) { tool = Tool.CONVERT }
                MenuCard(Icons.Filled.PhotoLibrary, R.string.convert_pictures, R.string.convert_pictures_body) { tool = Tool.PICTURES }
                MenuCard(Icons.AutoMirrored.Filled.CallMerge, R.string.convert_merge, R.string.convert_merge_body) { tool = Tool.MERGE }
                MenuCard(Icons.Filled.ContentCut, R.string.convert_split, R.string.convert_split_body) { tool = Tool.SPLIT }
                return@Column
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.convert_working), style = MaterialTheme.typography.bodyMedium)
            }
            val many = tool == Tool.MERGE || tool == Tool.PICTURES
            files.forEachIndexed { i, f ->
                FileLine(
                    f, formatSize(context, f.size), enabled = !busy,
                    onUp = if (many && i > 0) ({ uris = uris.toMutableList().apply { add(i - 1, removeAt(i)) } }) else null,
                    onDown = if (many && i < files.lastIndex) ({ uris = uris.toMutableList().apply { add(i + 1, removeAt(i)) } }) else null,
                    onRemove = if (recentId > 0) null else ({ uris = uris.filterIndexed { k, _ -> k != i } }),
                )
            }
            if (recentId == 0L && (many || files.isEmpty())) {
                OutlinedButton(onClick = ::pick, enabled = !busy) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (many) R.string.convert_add_files else R.string.convert_choose_file))
                }
            }
            val first = files.firstOrNull() ?: return@Column
            when (tool) {
                Tool.CONVERT -> {
                    val targets = Converter.targets(first.kind, first.ext)
                    if (targets.isEmpty()) Text(stringResource(R.string.convert_not_possible))
                    else {
                        Text(stringResource(R.string.convert_to), style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (t in targets) AssistChip(enabled = !busy, onClick = {
                                work(first.title) {
                                    Converter(app).convert(first.kind, first.ext, first.title, withContext(Dispatchers.IO) { c.fileAccess.readAll(first.uri, Converter.MAX_BYTES) }, t)
                                }
                            }, label = { Text(stringResource(targetLabel(t))) })
                        }
                        Text(stringResource(if (first.kind == Kind.PDF) R.string.convert_note_pdf else R.string.convert_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Tool.MERGE -> {
                    val name = stringResource(R.string.convert_merged_name)
                    if (files.size < 2) Text(stringResource(R.string.convert_merge_need_two))
                    Button(enabled = !busy && files.size >= 2, onClick = {
                        val list = files
                        work(name) { withCopies(list) { copies -> pdf { PdfTools.merge(copies, it) } } }
                    }) { Text(stringResource(R.string.convert_merge_do)) }
                }
                Tool.PICTURES -> {
                    val name = stringResource(R.string.convert_pictures_name)
                    Button(enabled = !busy, onClick = {
                        val list = files
                        work(name) {
                            val conv = Converter(app)
                            pdf { o -> PdfTools.fromPictures(list.size, false, o) { i -> conv.pagePicture(c.fileAccess.readAll(list[i].uri, Converter.MAX_BYTES)) } }
                        }
                    }) { Text(pluralStringResource(R.plurals.convert_pictures_do, files.size, files.size)) }
                }
                Tool.SPLIT -> if (pages > 0) {
                    Text(pluralStringResource(R.plurals.convert_pages, pages, pages), style = MaterialTheme.typography.titleMedium)
                    val parsed = Blocks.parseRanges(ranges, pages)
                    Choice(!everyPage, R.string.convert_split_ranges) { everyPage = false }
                    if (!everyPage) OutlinedTextField(
                        value = ranges, onValueChange = { ranges = it.take(300) }, singleLine = true,
                        label = { Text(stringResource(R.string.convert_ranges_label)) },
                        supportingText = { Text(stringResource(if (ranges.isNotBlank() && parsed == null) R.string.convert_ranges_wrong else R.string.convert_ranges_help)) },
                        isError = ranges.isNotBlank() && parsed == null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Choice(everyPage, R.string.convert_split_every) { everyPage = true }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val list = if (everyPage) (0 until pages).map { it..it } else parsed
                        Button(enabled = !busy && list != null, onClick = {
                            val parts = list ?: return@Button
                            work(first.title) { withCopies(listOf(first)) { split(it[0], first.title, parts) } }
                        }) { Text(stringResource(R.string.convert_split_do)) }
                        if (!everyPage && parsed != null && parsed.size > 1) OutlinedButton(enabled = !busy, onClick = {
                            work(first.title) { withCopies(listOf(first)) { copies -> pdf { o -> PdfTools.extract(copies[0], parsed, o) } } }
                        }) { Text(stringResource(R.string.convert_split_one)) }
                    }
                }
                Tool.MENU -> Unit
            }
        }
    }
}

private fun pdf(block: (java.io.OutputStream) -> Unit) = Converted(PdfTools.toBytes(block), "pdf", "application/pdf")

/** One part is a PDF; several come out together in a ZIP. */
private fun split(file: File, title: String, parts: List<IntRange>): Converted {
    if (parts.size == 1) return pdf { PdfTools.extract(file, parts, it) }
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { z ->
        parts.forEachIndexed { i, r ->
            val where = if (r.first == r.last) "${r.first + 1}" else "${r.first + 1}-${r.last + 1}"
            z.putNextEntry(ZipEntry("${(i + 1).toString().padStart(parts.size.toString().length, '0')} - ${cleanName(title)} ($where).pdf"))
            z.write(PdfTools.toBytes { PdfTools.extract(file, listOf(r), it) })
            z.closeEntry()
        }
    }
    return Converted(out.toByteArray(), "zip", "application/zip")
}

private fun targetLabel(t: Target) = when (t) {
    Target.PDF -> R.string.target_pdf
    Target.DOCX -> R.string.target_docx
    Target.XLSX -> R.string.target_xlsx
    Target.CSV -> R.string.target_csv
    Target.PPTX -> R.string.target_pptx
    Target.TXT -> R.string.target_txt
    Target.MD -> R.string.target_md
    Target.HTML -> R.string.target_html
    Target.JPG -> R.string.target_jpg
    Target.PNG -> R.string.target_png
    Target.WEBP -> R.string.target_webp
}

@Composable
private fun Choice(selected: Boolean, label: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(stringResource(label))
    }
}

/** A large button with an explanation; also used by the scan menu. */
@Composable
fun MenuCard(icon: ImageVector, title: Int, body: Int, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FileLine(f: Picked, size: String, enabled: Boolean, onUp: (() -> Unit)?, onDown: (() -> Unit)?, onRemove: (() -> Unit)?) {
    Card(shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            KindTile(f.kind, 36.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            onUp?.let { IconButton(it, enabled = enabled) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.move_up)) } }
            onDown?.let { IconButton(it, enabled = enabled) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.move_down)) } }
            onRemove?.let { IconButton(it, enabled = enabled) { Icon(Icons.Filled.Close, stringResource(R.string.convert_remove)) } }
        }
    }
}
