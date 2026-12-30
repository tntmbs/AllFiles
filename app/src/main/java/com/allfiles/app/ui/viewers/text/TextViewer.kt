// The editor uses the value-based BasicTextField + VisualTransformation on purpose: it is the only text field
// API that can colour code with span styles (the newer state-based field's OutputTransformation can't yet).
@file:Suppress("DEPRECATION")

package com.allfiles.app.ui.viewers.text

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.filled.VisibilityOff
import android.annotation.SuppressLint
import android.app.Application
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allfiles.app.R
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.theme.LocalCodeColors
import com.allfiles.app.ui.theme.LocalIsDark
import kotlinx.coroutines.launch

@Composable
fun TextViewer(file: OpenedFile, forcedText: Boolean, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: TextDocViewModel = viewModel(
        key = "text-${file.recent.id}-$forcedText",
        factory = TextDocViewModel.factory(app, file, forcedText),
    )
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }

    when {
        vm.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        vm.errorRes != null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(vm.errorRes!!), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        }
        else -> Column(Modifier.fillMaxSize()) {
            vm.readOnlyReason?.let { reason ->
                Banner(stringResource(if (reason == ReadOnlyReason.LARGE) R.string.text_large_read_only else R.string.text_not_text_read_only))
            }
            val hasPreview = !vm.isEditing && vm.hasPreviewMode
            val editPreview = vm.isEditing && vm.hasPreviewMode && vm.preview && !vm.isSvg
            Toolbar(vm, hasPreview, onMessage)
            if (vm.isEditing && vm.isMarkdown && !editPreview) MarkdownBar(vm)
            if (vm.findOpen && !(hasPreview && vm.preview) && !editPreview) FindBar(vm, onMessage)
            HorizontalDivider()
            when {
                hasPreview && vm.preview -> Preview(vm)
                editPreview -> Preview(vm)
                vm.isEditing && vm.isSvg && vm.preview -> {
                    Box(Modifier.weight(0.4f).fillMaxWidth()) { SvgPreview(vm) }
                    HorizontalDivider()
                    Box(Modifier.weight(0.6f)) { Editor(vm) }
                }
                vm.isEditing -> Editor(vm)
                else -> LinesView(vm)
            }
        }
    }
}

@Composable
private fun Banner(text: String) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Toolbar(vm: TextDocViewModel, hasPreview: Boolean, onMessage: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (hasPreview) {
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f).padding(vertical = 4.dp)) {
                SegmentedButton(
                    selected = vm.preview,
                    onClick = { vm.preview = true },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text(stringResource(R.string.text_preview)) }
                SegmentedButton(
                    selected = !vm.preview,
                    onClick = { vm.preview = false },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text(stringResource(R.string.text_source)) }
            }
        } else if (vm.isEditing) {
            IconButton(onClick = vm::undo, enabled = vm.canUndo) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.action_undo))
            }
            IconButton(onClick = vm::redo, enabled = vm.canRedo) {
                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.action_redo))
            }
            Box(Modifier.weight(1f))
        } else {
            Box(Modifier.weight(1f))
        }
        if (vm.isEditing && vm.hasPreviewMode) {
            IconButton(onClick = { vm.preview = !vm.preview }) {
                Icon(
                    if (vm.preview && !vm.isSvg) Icons.Filled.EditNote else if (vm.preview) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(if (vm.preview) (if (vm.isSvg) R.string.text_hide_preview else R.string.text_source) else R.string.text_preview),
                )
            }
        }
        if (!(hasPreview && vm.preview) && !(vm.isEditing && vm.preview && !vm.isSvg)) {
            IconButton(onClick = { vm.findOpen = !vm.findOpen; if (!vm.findOpen) vm.updateQuery("") else vm.updateQuery(vm.query) }) {
                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.action_find))
            }
        }
        if (!(hasPreview && vm.preview)) TextToolsMenu(vm, onMessage)
    }
}

/** Go to line, JSON tidy-up / check, and (when editing) the encoding and line breaks used for saving. */
@Composable
private fun TextToolsMenu(vm: TextDocViewModel, onMessage: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var jsonError by remember { mutableStateOf<com.allfiles.app.files.JsonTools.JsonError?>(null) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.text_tools))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.text_go_to_line)) }, onClick = { open = false; dialog = "line" })
            if (vm.isJson) {
                DropdownMenuItem(text = { Text(stringResource(R.string.json_check)) }, onClick = {
                    open = false
                    val err = vm.checkJson()
                    if (err == null) onMessage(R.string.json_valid) else {
                        jsonError = err
                        scope.launch { FindNav.jump(err.offset) }
                    }
                })
                if (vm.isEditing) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.json_tidy)) }, onClick = {
                        open = false
                        if (!vm.tidyJson(minify = false)) onMessage(R.string.json_invalid_cant_tidy)
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.json_minify)) }, onClick = {
                        open = false
                        if (!vm.tidyJson(minify = true)) onMessage(R.string.json_invalid_cant_tidy)
                    })
                }
            }
            if (vm.isEditing) {
                DropdownMenuItem(text = { Text(stringResource(R.string.text_encoding)) }, onClick = { open = false; dialog = "encoding" })
                DropdownMenuItem(text = { Text(stringResource(R.string.text_line_breaks)) }, onClick = { open = false; dialog = "breaks" })
            }
        }
    }
    when (dialog) {
        "line" -> GoToLineDialog(vm.lineCount, onDismiss = { dialog = null }) { line ->
            dialog = null
            val offset = vm.goToLine(line)
            scope.launch { FindNav.jump(offset) }
        }
        "encoding" -> EncodingDialog(vm, onDismiss = { dialog = null })
        "breaks" -> LineBreaksDialog(vm, onDismiss = { dialog = null })
    }
    jsonError?.let { e ->
        AlertDialog(
            onDismissRequest = { jsonError = null },
            title = { Text(stringResource(R.string.json_problem_title)) },
            text = { Text(stringResource(R.string.json_problem, e.line, e.column, e.reason)) },
            confirmButton = { TextButton(onClick = { jsonError = null }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

@Composable
private fun GoToLineDialog(max: Int, onDismiss: () -> Unit, onGo: (Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    val n = text.toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_go_to_line)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(9) },
                singleLine = true,
                label = { Text(stringResource(R.string.text_line_range, max)) },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(enabled = n != null && n in 1..max, onClick = { onGo(n!!) }) { Text(stringResource(R.string.action_go)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private data class EncodingChoice(val label: String, val charset: java.nio.charset.Charset, val bom: Boolean)

private val ENCODINGS = listOf(
    EncodingChoice("UTF-8", Charsets.UTF_8, false),
    EncodingChoice("UTF-8 (BOM)", Charsets.UTF_8, true),
    EncodingChoice("UTF-16 LE", Charsets.UTF_16LE, true),
    EncodingChoice("UTF-16 BE", Charsets.UTF_16BE, true),
    EncodingChoice("Windows-1255 (Hebrew)", com.allfiles.app.files.TextCodec.WINDOWS_1255, false),
    EncodingChoice("Windows-1252 (Western)", com.allfiles.app.files.TextCodec.WINDOWS_1252, false),
)

@Composable
private fun EncodingDialog(vm: TextDocViewModel, onDismiss: () -> Unit) {
    val current = vm.saveFormat
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_encoding)) },
        text = {
            Column {
                Text(stringResource(R.string.text_encoding_hint), style = MaterialTheme.typography.bodySmall)
                ENCODINGS.forEach { e ->
                    val selected = current != null && current.charset == e.charset && current.hasBom == e.bom
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setEncoding(e.charset, e.bom); onDismiss() }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = { vm.setEncoding(e.charset, e.bom); onDismiss() })
                        Text(e.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun LineBreaksDialog(vm: TextDocViewModel, onDismiss: () -> Unit) {
    val current = vm.saveFormat?.lineSeparator
    val options = listOf("\n" to R.string.text_breaks_lf, "\r\n" to R.string.text_breaks_crlf)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.text_line_breaks)) },
        text = {
            Column {
                options.forEach { (sep, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.setLineSeparator(sep); onDismiss() }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = current == sep, onClick = { vm.setLineSeparator(sep); onDismiss() })
                        Text(stringResource(label))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

/** Markdown formatting buttons shown above the editor. */
@Composable
private fun MarkdownBar(vm: TextDocViewModel) {
    val ctx = LocalContext.current
    var linkDialog by remember { mutableStateOf(false) }
    fun sel() = vm.value.selection
    fun wrap(mark: String) {
        val s = sel()
        vm.applyEdit(com.allfiles.app.files.MarkdownEdit.wrap(vm.value.text, s.start, s.end, mark, ctx.getString(R.string.md_text)))
    }
    fun line(kind: com.allfiles.app.files.MarkdownEdit.Line) {
        val s = sel()
        vm.applyEdit(com.allfiles.app.files.MarkdownEdit.line(vm.value.text, s.start, s.end, kind))
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MdButton(Icons.Filled.FormatBold, R.string.format_bold) { wrap("**") }
        MdButton(Icons.Filled.FormatItalic, R.string.format_italic) { wrap("*") }
        MdButton(Icons.Filled.FormatStrikethrough, R.string.format_strike) { wrap("~~") }
        MdButton(Icons.Filled.Code, R.string.md_code) { wrap("`") }
        MdText("H1", R.string.md_heading1) { line(com.allfiles.app.files.MarkdownEdit.Line.HEADING1) }
        MdText("H2", R.string.md_heading2) { line(com.allfiles.app.files.MarkdownEdit.Line.HEADING2) }
        MdText("H3", R.string.md_heading3) { line(com.allfiles.app.files.MarkdownEdit.Line.HEADING3) }
        MdButton(Icons.AutoMirrored.Filled.FormatListBulleted, R.string.md_bullets) { line(com.allfiles.app.files.MarkdownEdit.Line.BULLET) }
        MdButton(Icons.Filled.FormatListNumbered, R.string.md_numbers) { line(com.allfiles.app.files.MarkdownEdit.Line.NUMBERED) }
        MdButton(Icons.Filled.CheckBox, R.string.md_tasks) { line(com.allfiles.app.files.MarkdownEdit.Line.TASK) }
        MdButton(Icons.Filled.FormatQuote, R.string.md_quote) { line(com.allfiles.app.files.MarkdownEdit.Line.QUOTE) }
        MdButton(Icons.Filled.Link, R.string.md_link) { linkDialog = true }
        MdButton(Icons.Filled.TableChart, R.string.md_table) {
            vm.applyEdit(com.allfiles.app.files.MarkdownEdit.table(vm.value.text, sel().start, 3, 2, ctx.getString(R.string.md_column)))
        }
    }
    if (linkDialog) {
        var url by remember { mutableStateOf("https://") }
        AlertDialog(
            onDismissRequest = { linkDialog = false },
            title = { Text(stringResource(R.string.md_link)) },
            text = {
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, singleLine = true,
                    label = { Text(stringResource(R.string.md_link_address)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    linkDialog = false
                    val s = sel()
                    vm.applyEdit(com.allfiles.app.files.MarkdownEdit.link(vm.value.text, s.start, s.end, url, ctx.getString(R.string.md_text)))
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { linkDialog = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun MdButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = stringResource(label)) }
}

@Composable
private fun MdText(text: String, label: Int, onClick: () -> Unit) {
    val desc = stringResource(label)
    TextButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = desc }) {
        Text(text, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    }
}

@Composable
private fun FindBar(vm: TextDocViewModel, onMessage: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vm.query,
                onValueChange = vm::updateQuery,
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text(stringResource(R.string.find_hint)) },
                supportingText = {
                    if (vm.query.isNotEmpty()) {
                        val pos = if (vm.currentMatch >= 0) vm.currentMatch + 1 else 0
                        Text(stringResource(R.string.find_count, pos, vm.matchCount))
                    }
                },
            )
            IconButton(onClick = { scope.launch { FindNav.request(vm, false) } }) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.find_previous))
            }
            IconButton(onClick = { scope.launch { FindNav.request(vm, true) } }) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.find_next))
            }
            IconButton(onClick = { vm.findOpen = false; vm.updateQuery("") }) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = vm.matchCase, onClick = vm::toggleMatchCase, label = { Text(stringResource(R.string.find_match_case)) })
        }
        if (vm.isEditing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = vm.replacement,
                    onValueChange = { vm.replacement = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.replace_hint)) },
                )
                TextButton(onClick = { scope.launch { vm.replaceCurrent()?.let { FindNav.jump(it) } } }) {
                    Text(stringResource(R.string.replace_one))
                }
                TextButton(onClick = {
                    val n = vm.replaceAll()
                    if (n == 0) onMessage(R.string.find_none)
                }) { Text(stringResource(R.string.replace_all)) }
            }
        }
    }
}

/** Connects "find next/previous" to whichever view (lines or editor) is showing, so it can scroll. */
private object FindNav {
    var scrollTo: (suspend (offset: Int) -> Unit)? = null

    suspend fun request(vm: TextDocViewModel, forward: Boolean) {
        val offset = vm.step(forward) ?: return
        jump(offset)
    }

    suspend fun jump(offset: Int) {
        scrollTo?.invoke(offset)
    }
}

/** Fast read-only view: one lazy row per line (works for very large files). */
@Composable
private fun LinesView(vm: TextDocViewModel) {
    val data = vm.lines ?: return
    val colors = LocalCodeColors.current
    val listState = rememberLazyListState()
    val digits = data.lines.size.toString().length
    val numberWidth = with(LocalDensity.current) { (digits * 9 + 12).dp }
    val textStyle = if (vm.monospace) TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
    else TextStyle(fontSize = 16.sp, lineHeight = 24.sp)

    DisposableEffect(listState) {
        FindNav.scrollTo = { offset -> listState.animateScrollToItem(vm.lineOf(offset)) }
        onDispose { FindNav.scrollTo = null }
    }

    SelectionContainer {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(data.lines) { index, line ->
                val annotated = remember(line, index, vm.query, vm.matchCase, colors, data) {
                    highlightLine(line, data.lang, data.states?.getOrNull(index), colors, if (vm.findOpen) vm.query else "", vm.matchCase)
                }
                Row(Modifier.fillMaxWidth().padding(end = 8.dp)) {
                    Text(
                        (index + 1).toString(),
                        modifier = Modifier.width(numberWidth).padding(end = 8.dp),
                        style = textStyle.copy(color = colors.lineNumber, fontFamily = FontFamily.Monospace, fontSize = 12.sp, textAlign = TextAlign.End),
                    )
                    Text(
                        annotated,
                        modifier = Modifier.weight(1f),
                        style = textStyle.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                    )
                }
            }
        }
    }
}

/** The editor: a text field with line numbers drawn beside it, undo/redo and highlighting. */
@Composable
private fun Editor(vm: TextDocViewModel) {
    val colors = LocalCodeColors.current
    val scroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val textStyle = if (vm.monospace) TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
    else TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
    val numberStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = colors.lineNumber)
    val lineCount = remember(vm.value.text) { vm.value.text.count { it == '\n' } + 1 }
    val gutterWidth = with(density) { (lineCount.toString().length * 9 + 14).dp }
    val transformation = CodeVisualTransformation(vm.editLang, colors, vm.highlightWhileEditing, if (vm.findOpen) vm.query else "", vm.matchCase)

    DisposableEffect(scroll) {
        FindNav.scrollTo = { offset ->
            layout?.let { l ->
                val o = offset.coerceIn(0, l.layoutInput.text.length)
                val y = l.getBoundingBox(o.coerceAtMost((l.layoutInput.text.length - 1).coerceAtLeast(0))).top
                scroll.animateScrollTo((y - 200f).toInt().coerceAtLeast(0))
            }
        }
        onDispose { FindNav.scrollTo = null }
    }

    Row(Modifier.fillMaxSize().verticalScroll(scroll)) {
        val l = layout
        val heightDp = with(density) { (l?.size?.height ?: 0).toDp() }
        Canvas(Modifier.width(gutterWidth).height(heightDp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))) {
            if (l == null) return@Canvas
            val text = l.layoutInput.text.text
            val top = scroll.value.toFloat()
            val bottom = top + scroll.viewportSize
            val firstVisual = l.getLineForVerticalPosition(top)
            val lastVisual = l.getLineForVerticalPosition(bottom)
            // Logical line number of the first visible visual line.
            var number = 1
            val firstStart = l.getLineStart(firstVisual)
            for (k in 0 until firstStart) if (text[k] == '\n') number++
            for (v in firstVisual..lastVisual) {
                val start = l.getLineStart(v)
                val isLogicalStart = start == 0 || text.getOrNull(start - 1) == '\n'
                if (v != firstVisual && isLogicalStart) number++
                if (isLogicalStart) {
                    val label = measurer.measure(number.toString(), numberStyle)
                    val x = size.width - label.size.width - 6.dp.toPx()
                    val y = l.getLineTop(v) + (l.getLineBottom(v) - l.getLineTop(v) - label.size.height) / 2
                    drawText(label, topLeft = Offset(x, y))
                }
            }
        }
        BasicTextField(
            value = vm.value,
            onValueChange = vm::onEdit,
            modifier = Modifier.weight(1f).padding(start = 6.dp, end = 8.dp),
            textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = transformation,
            onTextLayout = { layout = it },
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Preview(vm: TextDocViewModel) {
    if (vm.isSvg) return SvgPreview(vm)
    val dark = LocalIsDark.current
    val html = remember(vm.value.text, dark) {
        if (vm.kind == Kind.MARKDOWN) HtmlExport.fromMarkdown(vm.name, vm.value.text, dark) else vm.value.text
    }
    WebPreview(html)
}

/** The SVG as a picture, drawn again shortly after each change. */
@Composable
private fun SvgPreview(vm: TextDocViewModel) {
    var html by remember { mutableStateOf<String?>(HtmlExport.fromSvg(vm.value.text)) }
    LaunchedEffect(vm.value.text) {
        kotlinx.coroutines.delay(300)
        val text = vm.value.text
        html = withContext(Dispatchers.Default) { if (com.allfiles.app.files.misc.EpubEdit.wellFormed(HtmlExport.withoutDeclaration(text))) HtmlExport.fromSvg(text) else null }
    }
    Column(Modifier.fillMaxSize()) {
        if (html == null) Banner(stringResource(R.string.svg_broken))
        // While the text is half typed the last good picture stays.
        val last = remember { mutableStateOf("") }
        html?.let { last.value = it }
        Box(Modifier.weight(1f)) { WebPreview(last.value) }
    }
}

@Composable
private fun WebPreview(html: String) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                // Preview only: no JavaScript, no network, no file access.
                settings.javaScriptEnabled = false
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    // Don't follow links out of the preview.
                    override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest) = true
                }
            }
        },
        update = { view ->
            // Reload only when the content changed.
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
            }
        },
    )
}
