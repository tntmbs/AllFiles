package com.allfiles.app.ui.viewers.office

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.filled.Title
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.ai.ParagraphMatch
import com.allfiles.app.appContainer
import com.allfiles.app.files.Kind
import com.allfiles.app.files.TextCodec
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.LegacyDocIO
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.OfficeHtml
import com.allfiles.app.files.office.RtfParser
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val MAX_OFFICE_BYTES = 25L * 1024 * 1024

/** One line of the Word editor: a paragraph the user can edit, or a block shown as it is. */
sealed interface EditItem {
    class Editable(val para: RichPara) : EditItem
    class Fixed(val block: DocBlock) : EditItem
    class TableItem(val table: TableEdit) : EditItem
}

private const val DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"


/**
 * Word (.docx), old Word (.doc), OpenDocument text and RTF documents. A .docx is edited in place; the
 * others are edited as a Word copy (made from what was read) and saved with "Save as copy" as a new .docx.
 */
class DocDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var blocks by mutableStateOf<List<DocBlock>>(emptyList())
        private set

    val items = mutableStateListOf<EditItem>()
    var focused by mutableStateOf<RichPara?>(null)

    private var savedBytes: ByteArray? = null
    private var pendingBytes: ByteArray? = null
    private var editableOriginals: Set<Int> = emptySet()
    private var editingState by mutableStateOf(false)
    private var structureChanged by mutableStateOf(false)

    private val isDocx = file.type.kind == Kind.DOCX
    /** Edited as a new Word copy (the original file is never written). */
    val editsCopy = file.type.kind == Kind.DOC || file.type.kind == Kind.ODT || file.type.kind == Kind.RTF

    /** The Word file the editor works on: the .docx itself, or the Word copy of a .doc / ODT / RTF file. */
    private var editBase by mutableStateOf<ByteArray?>(null)
    private var editBlocks: List<DocBlock> = emptyList()
    /** The Word copy couldn't be made: the file can only be viewed. */
    var copyFailed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                blocks = withContext(Dispatchers.Default) { parse(bytes) }
                if (isDocx) { editBlocks = blocks; editBase = bytes }
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
            }
            if (editsCopy && errorRes == null && blocks.isNotEmpty()) {
                // Make the Word copy in the background; the Edit button shows up when it's ready.
                runCatching {
                    withContext(Dispatchers.Default) { DocxIO.create(blocks).let { it to DocxIO.read(it) } }
                }.onSuccess { (copy, copyBlocks) ->
                    editBlocks = copyBlocks
                    editBase = copy
                }.onFailure {
                    android.util.Log.w("AllFiles", "Couldn't make a Word copy", it)
                    copyFailed = true
                }
            }
        }
    }

    private fun parse(bytes: ByteArray): List<DocBlock> = when (file.type.kind) {
        Kind.DOCX -> DocxIO.read(bytes)
        Kind.DOC -> LegacyDocIO.read(bytes)
        Kind.ODT -> OdfReader.readText(bytes)
        Kind.RTF -> RtfParser.parse(String(bytes, Charsets.ISO_8859_1))
        else -> listOf(DocBlock.Para(listOf(com.allfiles.app.files.office.DocRun(TextCodec.decode(bytes).text))))
    }

    private fun buildItems() {
        items.clear()
        focused = null
        val originals = HashSet<Int>()
        for (b in editBlocks) {
            if (b is DocBlock.Para && b.editIndex != null) {
                originals.add(b.editIndex)
                items.add(EditItem.Editable(RichPara.from(b)))
            } else if (b is DocBlock.Table && b.editIndex != null) {
                items.add(EditItem.TableItem(TableEdit(b.editIndex, b.rows)))
            } else {
                items.add(EditItem.Fixed(b))
            }
        }
        editableOriginals = originals
        structureChanged = false
    }

    fun addParagraphAfter(item: EditItem?) {
        val index = if (item == null) items.size - 1 else items.indexOf(item)
        val p = RichPara.empty()
        items.add((index + 1).coerceIn(0, items.size), EditItem.Editable(p))
        structureChanged = true
        focused = p
    }

    /** Replaces text in every editable paragraph and table. Returns how many were replaced. */
    fun replaceAll(find: String, replacement: String, matchCase: Boolean): Int {
        var n = 0
        for (item in items) when (item) {
            is EditItem.Editable -> n += item.para.replaceAll(find, replacement, !matchCase)
            is EditItem.TableItem -> n += item.table.replaceAll(find, replacement, !matchCase)
            is EditItem.Fixed -> {}
        }
        return n
    }

    fun delete(item: EditItem.Editable) {
        items.remove(item)
        if (focused === item.para) focused = null
        structureChanged = true
    }

    // ------------------------------------------------------------------- DocumentHost

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.document(file.facts.name, blocks) else null

    override val canEdit: Boolean get() = editBase != null && !loading && errorRes == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean
        get() = editingState && (
            structureChanged || items.any {
                (it is EditItem.Editable && (it.para.changed || it.para.headingChanged)) || (it is EditItem.TableItem && it.table.changed)
            }
        )

    override val canOverwrite: Boolean get() = isDocx

    override fun copyTarget(name: String, mime: String?): Pair<String, String> =
        if (isDocx) name to (mime ?: DOCX_MIME) else (name.substringBeforeLast('.', name) + ".docx") to DOCX_MIME

    override fun startEditing() {
        if (!canEdit) return
        buildItems()
        editingState = true
    }

    override fun discardChanges() {
        items.clear()
        focused = null
        editingState = false
    }

    override suspend fun serialize(): ByteArray {
        val original = editBase ?: throw IllegalStateException()
        val edits = items.filterIsInstance<EditItem.Editable>().map { it.para.toEdit() }
        val tables = items.filterIsInstance<EditItem.TableItem>().filter { it.table.changed }.map { it.table.toEdit() }
        val bytes = withContext(Dispatchers.Default) { DocxIO.write(original, edits, editableOriginals, tables) }
        pendingBytes = bytes
        return bytes
    }

    /** Reads the new file back and checks every edited paragraph and table came out as shown in the editor. */
    override suspend fun verify(bytes: ByteArray): Int? {
        val wantParas = items.filterIsInstance<EditItem.Editable>().map { norm(it.para.value.text) }
        val wantTables = items.filterIsInstance<EditItem.TableItem>().map { it.table.origIndex to it.table.texts().map { r -> r.map(::norm) } }
        return withContext(Dispatchers.Default) {
            val back = runCatching { DocxIO.read(bytes) }.getOrNull() ?: return@withContext R.string.error_save_check_format
            val paras = back.filterIsInstance<DocBlock.Para>().filter { it.editIndex != null }.map { norm(it.text) }
            val tables = back.filterIsInstance<DocBlock.Table>()
            val tablesOk = wantTables.all { (i, rows) -> tables.getOrNull(i)?.rows?.map { r -> r.map(::norm) } == rows }
            if (paras == wantParas && tablesOk) null else R.string.error_save_check_format
        }
    }

    private fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim()

    private var beforeAi: List<Pair<EditItem, RichPara.Snapshot?>>? = null
    private var structureBeforeAi = false

    override val supportsAi: Boolean get() = canEdit

    override fun aiPayload(): com.allfiles.app.ai.AiPayload {
        val texts = if (editingState) items.filterIsInstance<EditItem.Editable>().map { it.para.value.text }
            else editBlocks.filterIsInstance<DocBlock.Para>().filter { it.editIndex != null }.map { it.text }
        return com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_PARAGRAPHS, paragraphs = texts)
    }

    /** Questions work as soon as the file is shown (also before a Word copy is ready). */
    override val supportsAiChat: Boolean get() = !loading && errorRes == null && blocks.isNotEmpty()

    override fun aiContext(): com.allfiles.app.ai.AiPayload =
        if (canEdit) aiPayload()
        else com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_PARAGRAPHS, paragraphs = blocks.flatMap { b ->
            when (b) {
                is DocBlock.Para -> listOf(b.text)
                is DocBlock.Table -> b.rows.map { it.joinToString("  |  ") }
                is DocBlock.Picture -> emptyList()
            }
        })

    /** The tables, which the AI can read but not change (they have their own editor). */
    override suspend fun aiExtra(): String? {
        if (!canEdit) return null // then they are in aiContext already
        val tables = if (editingState) items.mapNotNull { i -> when (i) {
            is EditItem.TableItem -> i.table.texts()
            is EditItem.Fixed -> (i.block as? DocBlock.Table)?.rows
            else -> null
        } } else editBlocks.filterIsInstance<DocBlock.Table>().map { it.rows }
        val fixed = editBlocks.filterIsInstance<DocBlock.Para>().filter { it.editIndex == null && it.text.isNotBlank() }.map { it.text }
        return buildString {
            tables.forEachIndexed { i, rows ->
                append("Table ${i + 1} of the document:\n")
                rows.forEach { append(it.joinToString(" | ")).append('\n') }
            }
            if (fixed.isNotEmpty()) append("Paragraphs with links, pictures or fields:\n").append(fixed.joinToString("\n"))
        }.takeIf { it.isNotBlank() }
    }

    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val texts = result.paragraphs ?: return false
        if (!editingState) startEditing()
        beforeAi = items.map { it to (it as? EditItem.Editable)?.para?.snapshot() }
        structureBeforeAi = structureChanged
        val editable = items.filterIsInstance<EditItem.Editable>()
        // Each new text goes into the paragraph it came from, which keeps that paragraph's style and formatting.
        val from = ParagraphMatch.align(editable.map { it.para.value.text }, texts)
        val kept = from.filterNotNull().toSet()
        val firstAt = items.indexOfFirst { it is EditItem.Editable }.let { if (it < 0) items.size else it }
        var next = firstAt
        for ((i, text) in texts.withIndex()) {
            val item = from[i]?.let { editable[it] }
            if (item != null) {
                if (item.para.value.text != text) item.para.onValueChange(androidx.compose.ui.text.input.TextFieldValue(text))
                next = items.indexOf(item) + 1
            } else {
                val p = RichPara.empty()
                p.onValueChange(androidx.compose.ui.text.input.TextFieldValue(text))
                items.add(next++, EditItem.Editable(p))
                structureChanged = true
            }
        }
        for ((i, item) in editable.withIndex()) if (i !in kept) {
            items.remove(item)
            if (focused === item.para) focused = null
            structureChanged = true
        }
        return true
    }

    override fun undoAi() {
        val old = beforeAi ?: return
        beforeAi = null
        items.clear()
        for ((item, snap) in old) {
            if (item is EditItem.Editable && snap != null) item.para.restore(snap)
            items.add(item)
        }
        structureChanged = structureBeforeAi
    }

    override fun markSaved() {
        val bytes = pendingBytes ?: return
        savedBytes = bytes
        pendingBytes = null
        viewModelScope.launch {
            val fresh = runCatching { withContext(Dispatchers.Default) { DocxIO.read(bytes) } }.getOrNull()
            if (fresh != null) {
                blocks = fresh
                editBlocks = fresh
                editBase = bytes
            }
            if (editingState) buildItems()
        }
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { DocDocViewModel(app, file) } }
    }
}

@Composable
fun DocViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: DocDocViewModel = viewModel(key = "doc-${file.recent.id}", factory = DocDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.isEditing -> DocEditor(vm)
        vm.blocks.isEmpty() -> CenteredMessage(R.string.office_empty)
        else -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp)) {
            if (vm.editsCopy) item { ViewOnlyNote(if (vm.copyFailed) R.string.office_view_only_doc else R.string.office_word_copy_note) }
            itemsIndexed(vm.blocks) { _, b -> BlockView(b) }
            item { WordCount(vm.blocks) }
        }
    }
}

@Composable
fun ViewOnlyNote(res: Int) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Text(stringResource(res), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
    }
}

@Composable
private fun WordCount(blocks: List<DocBlock>) {
    val counts = androidx.compose.runtime.remember(blocks) {
        val text = blocks.joinToString("\n") { b ->
            when (b) {
                is DocBlock.Para -> b.text
                is DocBlock.Table -> b.rows.joinToString("\n") { it.joinToString(" ") }
                is DocBlock.Picture -> ""
            }
        }
        val words = text.split(Regex("\\s+")).count { w -> w.any { it.isLetterOrDigit() } }
        val chars = text.count { !it.isWhitespace() }
        val f = java.text.NumberFormat.getIntegerInstance()
        f.format(words) to f.format(chars)
    }
    Text(
        stringResource(R.string.doc_word_count, counts.first, counts.second),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun DocEditor(vm: DocDocViewModel) {
    var findOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
            if (vm.editsCopy) item { ViewOnlyNote(R.string.office_word_copy_editing) }
            itemsIndexed(vm.items, key = { _, it -> System.identityHashCode(it) }) { _, item ->
                when (item) {
                    is EditItem.TableItem -> TableEditor(item.table, onFocus = { vm.focused = null })
                    is EditItem.Fixed -> Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) { BlockView(item.block, Modifier.padding(4.dp)) }
                    is EditItem.Editable -> ParaEditor(item, vm)
                }
            }
            item {
                IconButton(onClick = { vm.addParagraphAfter(null) }) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.doc_add_paragraph))
                }
            }
        }
        HorizontalDivider()
        FormatBar(vm, onFind = { findOpen = true })
    }
    if (findOpen) FindReplaceDialog(vm, onDismiss = { findOpen = false })
}

@Composable
private fun TableEditor(table: TableEdit, onFocus: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(4.dp)) {
            for (row in table.rows) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for (ci in row.cells.indices) {
                        BasicTextField(
                            value = row.cells[ci],
                            onValueChange = { row.cells[ci] = it },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.width(140.dp).padding(2.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                .padding(6.dp)
                                .onFocusChanged { if (it.isFocused) onFocus() },
                        )
                    }
                    IconButton(enabled = table.rows.size > 1, onClick = { table.deleteRow(row) }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.doc_delete_row))
                    }
                }
            }
            androidx.compose.material3.TextButton(onClick = { table.addRow() }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(stringResource(R.string.doc_add_row))
            }
        }
    }
}

@Composable
private fun FindReplaceDialog(vm: DocDocViewModel, onDismiss: () -> Unit) {
    var find by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var replace by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var matchCase by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var result by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.doc_find_replace)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedTextField(find, { find = it; result = null }, label = { Text(stringResource(R.string.doc_find)) }, singleLine = true)
                androidx.compose.material3.OutlinedTextField(replace, { replace = it; result = null }, label = { Text(stringResource(R.string.doc_replace_with)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(matchCase, { matchCase = it; result = null })
                    Text(stringResource(R.string.doc_match_case))
                }
                result?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = find.isNotEmpty(), onClick = {
                val n = vm.replaceAll(find, replace, matchCase)
                result = if (n == 0) context.getString(R.string.doc_not_found) else context.getString(R.string.doc_replaced_count, n)
            }) { Text(stringResource(R.string.doc_replace_all)) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
    )
}

@Composable
private fun ParaEditor(item: EditItem.Editable, vm: DocDocViewModel) {
    val p = item.para
    val isFocused = vm.focused === p
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        BasicTextField(
            value = p.value,
            onValueChange = { p.onValueChange(it) },
            textStyle = headingStyle(p.heading).copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
            visualTransformation = p.transformation(),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth()
                .background(if (isFocused) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface)
                .padding(10.dp)
                .onFocusChanged { if (it.isFocused) vm.focused = p },
        )
    }
}

@Composable
private fun FormatBar(vm: DocDocViewModel, onFind: () -> Unit) {
    val p = vm.focused
    Row(
        Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StyleButton(p)
        MarkButton(p, Mark.BOLD, Icons.Filled.FormatBold, R.string.format_bold)
        MarkButton(p, Mark.ITALIC, Icons.Filled.FormatItalic, R.string.format_italic)
        MarkButton(p, Mark.UNDERLINE, Icons.Filled.FormatUnderlined, R.string.format_underline)
        IconButton(onClick = onFind) { Icon(Icons.Filled.FindReplace, contentDescription = stringResource(R.string.doc_find_replace)) }
        IconButton(onClick = {
            val item = vm.items.firstOrNull { it is EditItem.Editable && it.para === p }
            vm.addParagraphAfter(item)
        }) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.doc_add_paragraph)) }
        IconButton(enabled = p != null, onClick = {
            (vm.items.firstOrNull { it is EditItem.Editable && it.para === p } as? EditItem.Editable)?.let { vm.delete(it) }
        }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.doc_delete_paragraph)) }
    }
}

@Composable
private fun StyleButton(p: RichPara?) {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    val label = when (val h = p?.heading ?: 0) { 0 -> stringResource(R.string.doc_style_body); else -> stringResource(R.string.doc_style_heading, h) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.OutlinedButton(
            enabled = p != null,
            onClick = { open = true },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
            modifier = Modifier.padding(end = 4.dp),
        ) {
            Icon(Icons.Filled.Title, contentDescription = null)
            Text(label, modifier = Modifier.padding(start = 4.dp), maxLines = 1)
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (level in 0..3) {
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Text(
                            if (level == 0) stringResource(R.string.doc_style_body) else stringResource(R.string.doc_style_heading, level),
                            style = headingStyle(level),
                        )
                    },
                    onClick = { p?.changeHeading(level); open = false },
                )
            }
        }
    }
}

@Composable
private fun MarkButton(p: RichPara?, mark: Mark, icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int) {
    // Reading p.value / flags here makes the button follow the selection.
    val checked = p != null && p.value.selection.let { p.has(mark) }
    FilledIconToggleButton(checked = checked, enabled = p != null, onCheckedChange = { p?.toggle(mark) }) {
        Icon(icon, contentDescription = stringResource(label))
    }
}
