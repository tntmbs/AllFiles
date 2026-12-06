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
}

/** Word (.docx: view + edit; .doc: view), OpenDocument text and RTF documents. */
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

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                blocks = withContext(Dispatchers.Default) { parse(bytes) }
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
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
        for (b in blocks) {
            if (b is DocBlock.Para && b.editIndex != null) {
                originals.add(b.editIndex)
                items.add(EditItem.Editable(RichPara.from(b)))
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

    fun delete(item: EditItem.Editable) {
        items.remove(item)
        if (focused === item.para) focused = null
        structureChanged = true
    }

    // ------------------------------------------------------------------- DocumentHost

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.document(file.facts.name, blocks) else null

    override val canEdit: Boolean get() = isDocx && !loading && errorRes == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean
        get() = editingState && (structureChanged || items.any { it is EditItem.Editable && it.para.changed })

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
        val original = savedBytes ?: throw IllegalStateException()
        val edits = items.filterIsInstance<EditItem.Editable>().map { it.para.toEdit() }
        val bytes = withContext(Dispatchers.Default) { DocxIO.write(original, edits, editableOriginals) }
        pendingBytes = bytes
        return bytes
    }

    private var beforeAi: List<Pair<EditItem, RichPara.Snapshot?>>? = null
    private var structureBeforeAi = false

    override val supportsAi: Boolean get() = canEdit

    override fun aiPayload(): com.allfiles.app.ai.AiPayload {
        val texts = if (editingState) items.filterIsInstance<EditItem.Editable>().map { it.para.value.text }
            else blocks.filterIsInstance<DocBlock.Para>().filter { it.editIndex != null }.map { it.text }
        return com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_PARAGRAPHS, paragraphs = texts)
    }

    override fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val texts = result.paragraphs ?: return false
        if (!editingState) startEditing()
        beforeAi = items.map { it to (it as? EditItem.Editable)?.para?.snapshot() }
        structureBeforeAi = structureChanged
        val editable = items.filterIsInstance<EditItem.Editable>()
        // Same position = same paragraph: typing the new text keeps the formatting where text is unchanged.
        for ((i, item) in editable.withIndex()) {
            if (i < texts.size) {
                if (item.para.value.text != texts[i]) item.para.onValueChange(androidx.compose.ui.text.input.TextFieldValue(texts[i]))
            } else {
                items.remove(item)
                structureChanged = true
            }
        }
        var anchor: EditItem? = editable.lastOrNull()?.takeIf { it in items }
        for (i in editable.size until texts.size) {
            val p = RichPara.empty()
            p.onValueChange(androidx.compose.ui.text.input.TextFieldValue(texts[i]))
            val at = if (anchor == null) items.size else items.indexOf(anchor) + 1
            val item = EditItem.Editable(p)
            items.add(at, item)
            anchor = item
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
            blocks = runCatching { withContext(Dispatchers.Default) { DocxIO.read(bytes) } }.getOrElse { blocks }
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
            if (file.type.kind == Kind.DOC || file.type.kind == Kind.ODT || file.type.kind == Kind.RTF) {
                item { ViewOnlyNote(R.string.office_view_only_doc) }
            }
            itemsIndexed(vm.blocks) { _, b -> BlockView(b) }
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
private fun DocEditor(vm: DocDocViewModel) {
    Column(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
            itemsIndexed(vm.items, key = { _, it -> System.identityHashCode(it) }) { _, item ->
                when (item) {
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
        FormatBar(vm)
    }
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
private fun FormatBar(vm: DocDocViewModel) {
    val p = vm.focused
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MarkButton(p, Mark.BOLD, Icons.Filled.FormatBold, R.string.format_bold)
        MarkButton(p, Mark.ITALIC, Icons.Filled.FormatItalic, R.string.format_italic)
        MarkButton(p, Mark.UNDERLINE, Icons.Filled.FormatUnderlined, R.string.format_underline)
        Row(Modifier.weight(1f)) {}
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
private fun MarkButton(p: RichPara?, mark: Mark, icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int) {
    // Reading p.value / flags here makes the button follow the selection.
    val checked = p != null && p.value.selection.let { p.has(mark) }
    FilledIconToggleButton(checked = checked, enabled = p != null, onCheckedChange = { p?.toggle(mark) }) {
        Icon(icon, contentDescription = stringResource(label))
    }
}
