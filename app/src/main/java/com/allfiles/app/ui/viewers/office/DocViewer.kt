package com.allfiles.app.ui.viewers.office

import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatStrikethrough
import com.allfiles.app.files.office.ParaAlign
import com.allfiles.app.files.office.ListKind
import com.allfiles.app.ui.viewers.EditSteps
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
    /** [body] is its place in the file. */
    class Fixed(val block: DocBlock, val body: Int) : EditItem
    /** [body] is its place in the file, or null for a new table. */
    class TableItem(val table: TableEdit, val body: Int?) : EditItem
    class NewPicture(val bytes: ByteArray, val mime: String?, width: Float = 0.6f) : EditItem {
        /** The part of the page's width it takes. */
        var width by mutableStateOf(width)
    }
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

    /** Everything in the editor. The items stay the same objects, so the cursor stays where it was. */
    private class State(val items: List<Pair<EditItem, Any?>>, val structureChanged: Boolean)

    val steps: EditSteps<*> get() = history
    private val history = EditSteps(
        capture = {
            State(items.map { it to when (it) {
                is EditItem.Editable -> it.para.snapshot()
                is EditItem.TableItem -> it.table.snapshot()
                is EditItem.NewPicture -> it.width
                is EditItem.Fixed -> null
            } }, structureChanged)
        },
        restore = { s: State ->
            for ((item, state) in s.items) when (item) {
                is EditItem.Editable -> item.para.restore(state as RichPara.State)
                is EditItem.TableItem -> item.table.restore(state as TableEdit.State)
                is EditItem.NewPicture -> item.width = state as Float
                is EditItem.Fixed -> {}
            }
            val now = s.items.map { it.first }
            if (items.toList() != now) { items.clear(); items.addAll(now) }
            structureChanged = s.structureChanged
            if (now.none { it is EditItem.Editable && it.para === focused }) focused = null
        },
    )

    private val isDocx = file.type.kind == Kind.DOCX
    /** Edited as a new Word copy (the original file is never written). */
    val editsCopy = file.type.kind == Kind.DOC || file.type.kind == Kind.ODT || file.type.kind == Kind.RTF

    /** The Word file the editor works on: the .docx itself, or the Word copy of a .doc / ODT / RTF file. */
    private var editBase by mutableStateOf<ByteArray?>(null)
    private var placed: List<DocxIO.Placed> = emptyList()
    private val editBlocks: List<DocBlock> get() = placed.map { it.block }
    /** The Word copy couldn't be made: the file can only be viewed. */
    var copyFailed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                if (isDocx) {
                    placed = withContext(Dispatchers.Default) { DocxIO.readPlaced(bytes) }
                    blocks = editBlocks
                    editBase = bytes
                } else blocks = withContext(Dispatchers.Default) { parse(bytes) }
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
            }
            if (editsCopy && errorRes == null && blocks.isNotEmpty()) {
                // Make the Word copy in the background; the Edit button shows up when it's ready.
                runCatching {
                    withContext(Dispatchers.Default) { DocxIO.create(blocks).let { it to DocxIO.readPlaced(it) } }
                }.onSuccess { (copy, copyBlocks) ->
                    placed = copyBlocks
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
        for ((b, place) in placed) {
            if (b is DocBlock.Para && b.editIndex != null) {
                originals.add(b.editIndex)
                items.add(EditItem.Editable(RichPara.from(b)))
            } else if (b is DocBlock.Table && b.editIndex != null) {
                items.add(EditItem.TableItem(TableEdit(b.editIndex, b.rows), place))
            } else {
                items.add(EditItem.Fixed(b, place))
            }
        }
        editableOriginals = originals
        structureChanged = false
        history.clear()
    }

    /** Typing in a paragraph. */
    fun type(p: RichPara, value: androidx.compose.ui.text.input.TextFieldValue) {
        if (value.text != p.value.text) history.before(p)
        p.onValueChange(value)
    }

    /** Typing in a table's cell. */
    fun type(row: TableEdit.Row, cell: Int, text: String) {
        history.before(row to cell)
        row.cells[cell] = text
    }

    /** Changes the look of the selection, or of what is typed next. */
    fun look(p: RichPara?, block: (com.allfiles.app.files.office.DocLook) -> com.allfiles.app.files.office.DocLook) {
        if (p == null) return
        if (!p.value.selection.collapsed) history.before()
        p.change(block)
    }

    fun toggle(p: RichPara, mark: Mark) {
        if (!p.value.selection.collapsed) history.before()
        p.toggle(mark)
    }

    /** Any other change. */
    fun change(block: () -> Unit) {
        history.before()
        block()
    }

    /** Where new things go: after the paragraph the cursor is in, or at the end. */
    private fun insertAt(): Int = items.indexOfFirst { it is EditItem.Editable && it.para === focused }.let { if (it < 0) items.size else it + 1 }

    fun addParagraphAfter(item: EditItem?) = change {
        val index = if (item == null) items.size - 1 else items.indexOf(item)
        val like = (item as? EditItem.Editable)?.para
        val p = RichPara.empty(like)
        items.add((index + 1).coerceIn(0, items.size), EditItem.Editable(p))
        structureChanged = true
        focused = p
    }

    /** Adds [item] with an empty paragraph under it, to type on (and so two tables don't become one). */
    private fun insert(item: EditItem) = change {
        val at = insertAt()
        val p = RichPara.empty()
        items.add(at, item)
        items.add(at + 1, EditItem.Editable(p))
        structureChanged = true
        focused = p
    }

    fun insertPicture(bytes: ByteArray, mime: String) = insert(EditItem.NewPicture(bytes, mime))
    fun insertTable(rows: Int, cols: Int) = insert(EditItem.TableItem(TableEdit(-1, List(rows) { List(cols) { "" } }), null))

    fun remove(item: EditItem) = change {
        items.remove(item)
        if (item is EditItem.Editable && focused === item.para) focused = null
        structureChanged = true
    }

    /** Replaces text in every editable paragraph and table. Returns how many were replaced. */
    fun replaceAll(find: String, replacement: String, matchCase: Boolean): Int {
        var n = 0
        history.before()
        for (item in items) when (item) {
            is EditItem.Editable -> n += item.para.replaceAll(find, replacement, !matchCase)
            is EditItem.TableItem -> n += item.table.replaceAll(find, replacement, !matchCase)
            is EditItem.Fixed, is EditItem.NewPicture -> {}
        }
        return n
    }

    // ------------------------------------------------------------------- DocumentHost

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.document(file.facts.name, blocks) else null

    override val canEdit: Boolean get() = editBase != null && !loading && errorRes == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean
        get() = editingState && (
            structureChanged || items.any {
                (it is EditItem.Editable && it.para.anyChange) || (it is EditItem.TableItem && it.table.changed)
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
        history.clear()
    }

    override suspend fun serialize(): ByteArray {
        val original = editBase ?: throw IllegalStateException()
        val body = items.map { item ->
            when (item) {
                is EditItem.Editable -> DocxIO.BodyItem.Para(item.para.toEdit())
                is EditItem.Fixed -> DocxIO.BodyItem.Kept(item.body)
                is EditItem.TableItem -> item.body?.let { DocxIO.BodyItem.Kept(it) } ?: DocxIO.BodyItem.NewTable(item.table.texts())
                is EditItem.NewPicture -> DocxIO.BodyItem.NewPicture(item.bytes, item.mime, item.width)
            }
        }
        val tables = items.filterIsInstance<EditItem.TableItem>().filter { it.body != null && it.table.changed }.map { it.table.toEdit() }
        val bytes = withContext(Dispatchers.Default) { DocxIO.writeBody(original, body, editableOriginals, tables) }
        pendingBytes = bytes
        return bytes
    }

    /** Reads the new file back and checks every edited paragraph and table came out as shown in the editor. */
    override suspend fun verify(bytes: ByteArray): Int? {
        val wantParas = items.filterIsInstance<EditItem.Editable>().map { norm(it.para.value.text) }
        val wantTables = items.mapNotNull { i ->
            when (i) {
                is EditItem.TableItem -> i.table.texts()
                is EditItem.Fixed -> (i.block as? DocBlock.Table)?.rows
                else -> null
            }?.map { r -> r.map(::norm) }
        }
        val wantPictures = items.count { it is EditItem.NewPicture || it is EditItem.Fixed && it.block is DocBlock.Picture }
        return withContext(Dispatchers.Default) {
            val back = runCatching { DocxIO.read(bytes) }.getOrNull() ?: return@withContext R.string.error_save_check_format
            val paras = back.filterIsInstance<DocBlock.Para>().filter { it.editIndex != null }.map { norm(it.text) }
            val tables = back.filterIsInstance<DocBlock.Table>()
            val tablesOk = tables.map { t -> t.rows.map { r -> r.map(::norm) } } == wantTables
            if (paras == wantParas && tablesOk && back.count { it is DocBlock.Picture } == wantPictures) null else R.string.error_save_check_format
        }
    }

    private fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim()

    private var beforeAi: State? = null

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
            if (fixed.isNotEmpty()) append("Paragraphs with pictures or fields:\n").append(fixed.joinToString("\n"))
        }.takeIf { it.isNotBlank() }
    }

    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val texts = result.paragraphs ?: return false
        if (!editingState) startEditing()
        history.before()
        beforeAi = history.last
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
        history.undoTo(beforeAi)
        beforeAi = null
    }

    override fun markSaved() {
        val bytes = pendingBytes ?: return
        savedBytes = bytes
        pendingBytes = null
        viewModelScope.launch {
            val fresh = runCatching { withContext(Dispatchers.Default) { DocxIO.readPlaced(bytes) } }.getOrNull()
            if (fresh != null) {
                placed = fresh
                blocks = editBlocks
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
    val prefixes by androidx.compose.runtime.remember(vm) {
        androidx.compose.runtime.derivedStateOf { RichPara.prefixes(vm.items.map { (it as? EditItem.Editable)?.para }) }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
            if (vm.editsCopy) item { ViewOnlyNote(R.string.office_word_copy_editing) }
            itemsIndexed(vm.items, key = { _, it -> System.identityHashCode(it) }) { i, item ->
                when (item) {
                    is EditItem.TableItem -> TableEditor(item, vm)
                    is EditItem.NewPicture -> PictureEditor(item, vm)
                    is EditItem.Fixed -> Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    ) { BlockView(item.block, Modifier.padding(4.dp)) }
                    is EditItem.Editable -> ParaEditor(item, vm, prefixes.getOrNull(i))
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
private fun PictureEditor(item: EditItem.NewPicture, vm: DocDocViewModel) {
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            PictureBlock(item.bytes, Modifier.fillMaxWidth(item.width))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.picture_width), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 12.dp))
                androidx.compose.material3.Slider(
                    value = item.width, valueRange = 0.1f..1f,
                    onValueChange = { if (it != item.width) { vm.steps.before(item); item.width = it } },
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                IconButton(onClick = { vm.remove(item) }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.picture_remove)) }
            }
        }
    }
}

@Composable
private fun TableEditor(item: EditItem.TableItem, vm: DocDocViewModel) {
    val table = item.table
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(4.dp)) {
            for (row in table.rows) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    for (ci in row.cells.indices) {
                        BasicTextField(
                            value = row.cells[ci],
                            onValueChange = { vm.type(row, ci, it) },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.width(140.dp).padding(2.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                .padding(6.dp)
                                .onFocusChanged { if (it.isFocused) vm.focused = null },
                        )
                    }
                    IconButton(enabled = table.rows.size > 1, onClick = { vm.change { table.deleteRow(row) } }) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.doc_delete_row))
                    }
                }
            }
            Row {
                androidx.compose.material3.TextButton(onClick = { vm.change { table.addRow() } }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Text(stringResource(R.string.doc_add_row))
                }
                if (item.body == null) androidx.compose.material3.TextButton(onClick = { vm.remove(item) }) { Text(stringResource(R.string.table_remove)) }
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
private fun ParaEditor(item: EditItem.Editable, vm: DocDocViewModel, prefix: String?) {
    val p = item.para
    val isFocused = vm.focused === p
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Row(Modifier.background(if (isFocused) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface).padding(10.dp)) {
            if (prefix != null) Text(prefix, style = headingStyle(p.heading), modifier = Modifier.padding(start = (16 * p.level).dp, end = 8.dp))
            BasicTextField(
                value = p.value,
                onValueChange = { vm.type(p, it) },
                textStyle = headingStyle(p.heading).copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content, textAlign = p.align.textAlign()),
                visualTransformation = p.transformation(),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.weight(1f).onFocusChanged { if (it.isFocused) vm.focused = p },
            )
        }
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
        com.allfiles.app.ui.viewers.UndoRedoButtons(vm.steps.canUndo, vm.steps.canRedo, { vm.steps.undo() }, { vm.steps.redo() })
        StyleButton(p, vm)
        MarkButton(p, vm, Mark.BOLD, Icons.Filled.FormatBold, R.string.format_bold)
        MarkButton(p, vm, Mark.ITALIC, Icons.Filled.FormatItalic, R.string.format_italic)
        MarkButton(p, vm, Mark.UNDERLINE, Icons.Filled.FormatUnderlined, R.string.format_underline)
        MarkButton(p, vm, Mark.STRIKE, Icons.Filled.FormatStrikethrough, R.string.format_strike)
        SizeButton(p?.currentSize, enabled = p != null) { size -> vm.look(p) { it.copy(size = size) } }
        ColorButton(Icons.Filled.FormatColorText, R.string.format_color, p?.currentColor, enabled = p != null) { c -> vm.look(p) { it.copy(color = c) } }
        AlignButton(p, vm)
        ListButton(p, vm)
        var linkOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
        var tableOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
        IconButton(enabled = p != null, onClick = { linkOpen = true }) { Icon(Icons.Filled.Link, contentDescription = stringResource(R.string.format_link)) }
        val pick = rememberPicturePicker { bytes, mime -> vm.insertPicture(bytes, mime) }
        IconButton(onClick = pick) { Icon(Icons.Filled.Image, contentDescription = stringResource(R.string.insert_picture)) }
        IconButton(onClick = { tableOpen = true }) { Icon(Icons.Filled.TableChart, contentDescription = stringResource(R.string.insert_table)) }
        if (tableOpen) TableSizeDialog({ tableOpen = false }) { r, c -> tableOpen = false; vm.insertTable(r, c) }
        if (linkOpen && p != null) LinkDialog(p, vm) { linkOpen = false }
        IconButton(onClick = onFind) { Icon(Icons.Filled.FindReplace, contentDescription = stringResource(R.string.doc_find_replace)) }
        IconButton(onClick = {
            val item = vm.items.firstOrNull { it is EditItem.Editable && it.para === p }
            vm.addParagraphAfter(item)
        }) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.doc_add_paragraph)) }
        IconButton(enabled = p != null, onClick = {
            (vm.items.firstOrNull { it is EditItem.Editable && it.para === p } as? EditItem.Editable)?.let { vm.remove(it) }
        }) { Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.doc_delete_paragraph)) }
    }
}

@Composable
private fun StyleButton(p: RichPara?, vm: DocDocViewModel) {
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
                    onClick = { if (p != null && p.heading != level) vm.change { p.changeHeading(level) }; open = false },
                )
            }
        }
    }
}

@Composable
private fun MarkButton(p: RichPara?, vm: DocDocViewModel, mark: Mark, icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int) {
    // Reading p.value / flags here makes the button follow the selection.
    val checked = p != null && p.value.selection.let { p.has(mark) }
    FilledIconToggleButton(checked = checked, enabled = p != null, onCheckedChange = { if (p != null) vm.toggle(p, mark) }) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

@Composable
private fun AlignButton(p: RichPara?, vm: DocDocViewModel) {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    val choices = listOf(
        Triple(ParaAlign.START, Icons.AutoMirrored.Filled.FormatAlignLeft, R.string.align_start),
        Triple(ParaAlign.CENTER, Icons.Filled.FormatAlignCenter, R.string.align_center),
        Triple(ParaAlign.END, Icons.AutoMirrored.Filled.FormatAlignRight, R.string.align_end),
        Triple(ParaAlign.JUSTIFY, Icons.Filled.FormatAlignJustify, R.string.align_justify),
    )
    androidx.compose.foundation.layout.Box {
        IconButton(enabled = p != null, onClick = { open = true }) {
            Icon(choices.first { it.first == (p?.align ?: ParaAlign.START) }.second, contentDescription = stringResource(R.string.format_align))
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((align, icon, label) in choices) androidx.compose.material3.DropdownMenuItem(
                text = { Text(stringResource(label)) },
                leadingIcon = { Icon(icon, contentDescription = null) },
                onClick = { if (p != null && p.align != align) vm.change { p.changeAlign(align) }; open = false },
            )
        }
    }
}

@Composable
private fun ListButton(p: RichPara?, vm: DocDocViewModel) {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        IconButton(enabled = p != null, onClick = { open = true }) {
            Icon(if (p?.list == ListKind.NUMBER) Icons.Filled.FormatListNumbered else Icons.AutoMirrored.Filled.FormatListBulleted, contentDescription = stringResource(R.string.format_list))
        }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun choice(label: Int, enabled: Boolean, kind: ListKind, level: Int) = androidx.compose.material3.DropdownMenuItem(
                text = { Text(stringResource(label)) }, enabled = enabled,
                onClick = { if (p != null) vm.change { p.changeList(kind, level) }; open = false },
            )
            val list = p?.list ?: ListKind.NONE
            val level = p?.level ?: 0
            choice(R.string.list_none, list != ListKind.NONE, ListKind.NONE, 0)
            choice(R.string.list_bullets, list != ListKind.BULLET, ListKind.BULLET, level)
            choice(R.string.list_numbers, list != ListKind.NUMBER, ListKind.NUMBER, level)
            choice(R.string.list_deeper, list != ListKind.NONE && level < 8, list, level + 1)
            choice(R.string.list_shallower, list != ListKind.NONE && level > 0, list, level - 1)
        }
    }
}

@Composable
private fun LinkDialog(p: RichPara, vm: DocDocViewModel, onDismiss: () -> Unit) {
    val old = androidx.compose.runtime.remember { p.currentLink }
    var text by androidx.compose.runtime.remember { mutableStateOf(p.linkText()) }
    var url by androidx.compose.runtime.remember { mutableStateOf(old ?: "") }
    fun full(u: String) = u.trim().let { if (it.startsWith("#") || Regex("^[A-Za-z][A-Za-z0-9+.-]*:.*").matches(it)) it else if ('@' in it && '/' !in it) "mailto:$it" else "https://$it" }
    val target = full(url)
    val ok = url.isNotBlank() && target.length > 1 && runCatching { java.net.URI(target) }.isSuccess
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.format_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.link_text)) }, singleLine = true)
                androidx.compose.material3.OutlinedTextField(url, { url = it }, label = { Text(stringResource(R.string.link_address)) }, singleLine = true, isError = url.isNotBlank() && !ok)
                if (old != null) androidx.compose.material3.TextButton(onClick = { vm.change { p.setLink(p.linkText(), "") }; onDismiss() }) { Text(stringResource(R.string.link_remove)) }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = ok, onClick = { vm.change { p.setLink(text.replace('\n', ' '), target) }; onDismiss() }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
