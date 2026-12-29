package com.allfiles.app.ui.viewers.office

import androidx.compose.material.icons.filled.Dashboard
import com.allfiles.app.ui.viewers.UndoRedoButtons
import com.allfiles.app.ui.viewers.EditSteps
import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.ai.AiPayload
import com.allfiles.app.appContainer
import com.allfiles.app.files.Kind
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.OfficeHtml
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PPTX_MIME = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

/**
 * PowerPoint and OpenDocument presentations. .pptx files are edited in place: text boxes, table cells,
 * existing speaker notes, and slides can be moved, duplicated, deleted and added. .ppt and .odp files are
 * edited as a new PowerPoint copy.
 */
class SlidesDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess

    /** Edited as a new PowerPoint copy (the original is .ppt or .odp). */
    val editsCopy = file.type.kind != Kind.PPTX
    /** True once the slides shown are the PowerPoint copy's. State, so the Edit button appears then. */
    private var baseIsCopy by mutableStateOf(false)
    var copyFailed by mutableStateOf(false)
        private set

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var slides by mutableStateOf<List<SlideModel>>(emptyList())
        private set
    /** A slide change (move, copy...) is running. */
    var busy by mutableStateOf(false)
        private set

    /** Edited texts: "b:slide:box" text boxes, "c:slide:table:row:col" table cells, "n:slide" notes. */
    val edits = mutableStateMapOf<String, String>()

    /** The file (or its PowerPoint copy) as last saved. */
    private var savedBytes: ByteArray? = null
    /** [savedBytes] plus the slide changes made since; [edits] apply on top of it. */
    private var workingBytes: ByteArray? = null
    private var slidesChanged by mutableStateOf(false)
    private var pendingBytes: ByteArray? = null
    private var editingState by mutableStateOf(false)

    private class State(val bytes: ByteArray?, val slides: List<SlideModel>, val edits: Map<String, String>, val slidesChanged: Boolean)

    /** Every slide change keeps a whole file to go back to, so a large presentation keeps fewer steps. */
    private val history = EditSteps(
        limit = { (80L * 1024 * 1024 / (workingBytes?.size ?: 1).coerceAtLeast(1)).toInt().coerceIn(3, 100) },
        capture = { State(workingBytes, slides, edits.toMap(), slidesChanged) },
        restore = { s: State ->
            workingBytes = s.bytes
            slides = s.slides
            edits.clear()
            edits.putAll(s.edits)
            slidesChanged = s.slidesChanged
        },
    )
    val steps: EditSteps<*> get() = history

    /** Typing in a text box, table cell or notes. */
    fun type(key: String, text: String) {
        history.before(key)
        edits[key] = text
    }

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                workingBytes = bytes
                slides = withContext(Dispatchers.Default) { parse(bytes) }
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
            }
            if (editsCopy && errorRes == null && slides.isNotEmpty()) {
                // Make the PowerPoint copy in the background; the Edit button shows up when it's ready.
                val shown = slides
                runCatching {
                    withContext(Dispatchers.Default) {
                        val copy = SlidesIO.create(shown)
                        copy to SlidesIO.read(copy, pptx = true)
                    }
                }.onSuccess { (copy, parsed) ->
                    savedBytes = copy
                    workingBytes = copy
                    slides = parsed
                    baseIsCopy = true
                }.onFailure {
                    android.util.Log.w("AllFiles", "Couldn't make a PowerPoint copy", it)
                    copyFailed = true
                }
            }
        }
    }

    private fun parse(bytes: ByteArray): List<SlideModel> = when {
        file.type.kind == Kind.PPTX || baseIsCopy -> SlidesIO.read(bytes, pptx = true)
        file.type.kind == Kind.PPT -> SlidesIO.read(bytes, pptx = false)
        else -> OdfReader.readSlides(bytes)
    }

    fun boxKey(slide: Int, box: Int) = "b:$slide:$box"
    fun cellKey(slide: Int, table: Int, row: Int, col: Int) = "c:$slide:$table:$row:$col"
    fun notesKey(slide: Int) = "n:$slide"

    fun textOf(slide: Int, box: Int): String =
        edits[boxKey(slide, box)] ?: slides[slide].boxes[box].paragraphs.joinToString("\n")

    fun cellText(slide: Int, table: Int, row: Int, col: Int): String =
        edits[cellKey(slide, table, row, col)] ?: slides[slide].tables[table].getOrNull(row)?.getOrNull(col) ?: ""

    fun notesOf(slide: Int): String = edits[notesKey(slide)] ?: slides[slide].notes ?: ""

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.slides(file.facts.name, slides) else null

    override val canEdit: Boolean
        get() = !loading && errorRes == null && slides.isNotEmpty() && (file.type.kind == Kind.PPTX || baseIsCopy)
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = editingState && (edits.isNotEmpty() || slidesChanged)

    override val canOverwrite: Boolean get() = !editsCopy

    override fun copyTarget(name: String, mime: String?): Pair<String, String> =
        if (editsCopy) (name.substringBeforeLast('.', name) + ".pptx") to PPTX_MIME else name to (mime ?: PPTX_MIME)

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        edits.clear()
        editingState = false
        beforeAi = null
        history.clear()
        if (!slidesChanged) return
        slidesChanged = false
        val bytes = savedBytes ?: return
        workingBytes = bytes
        viewModelScope.launch {
            try { slides = withContext(Dispatchers.Default) { parse(bytes) } } catch (e: Throwable) { errorRes = officeErrorRes(e) }
        }
    }

    private data class Changes(val boxes: List<SlidesIO.BoxEdit>, val cells: List<SlidesIO.CellEdit>, val notes: List<SlidesIO.NotesEdit>)

    private fun changes(): Changes {
        val boxes = ArrayList<SlidesIO.BoxEdit>()
        val cells = ArrayList<SlidesIO.CellEdit>()
        val notes = ArrayList<SlidesIO.NotesEdit>()
        for ((k, v) in edits) {
            val parts = k.split(':')
            val n = parts.drop(1).map { it.toIntOrNull() ?: -1 }
            val slide = slides.getOrNull(n.getOrElse(0) { -1 }) ?: continue
            when (parts[0]) {
                "b" -> if (slide.boxes.getOrNull(n[1])?.editable == true) {
                    boxes.add(SlidesIO.BoxEdit(n[0], SlidesIO.editableIndex(slide, n[1]), v.split('\n')))
                }
                "c" -> if (n.size == 4 && slide.tableEditable.getOrNull(n[1]) == true) {
                    cells.add(SlidesIO.CellEdit(n[0], n[1], n[2], n[3], v))
                }
                "n" -> if (slide.notes != null) notes.add(SlidesIO.NotesEdit(n[0], v))
            }
        }
        return Changes(boxes, cells, notes)
    }

    override suspend fun serialize(): ByteArray {
        val base = workingBytes ?: throw IllegalStateException()
        val c = changes()
        return withContext(Dispatchers.Default) { SlidesIO.write(base, c.boxes, c.cells, c.notes) }.also { pendingBytes = it }
    }

    /** What a slide should read back as: non-empty box texts, table cells and notes. */
    private data class Shown(val boxes: List<String>, val tables: List<List<List<String>>>, val notes: String?)

    private fun shown(m: SlideModel) = Shown(
        m.boxes.map { box -> box.paragraphs.joinToString("\n") }.filter { it.isNotBlank() },
        m.tables,
        m.notes?.trim()?.ifEmpty { null },
    )

    /** Reads the new file back and checks every slide holds the texts the editor showed. */
    override suspend fun verify(bytes: ByteArray): Int? {
        val want = slides.mapIndexed { s, m ->
            Shown(
                m.boxes.indices.map { b -> DocxIO.xmlSafe(textOf(s, b)) }.filter { it.isNotBlank() },
                m.tables.mapIndexed { t, rows ->
                    rows.mapIndexed { r, row -> row.indices.map { c -> DocxIO.xmlSafe(cellText(s, t, r, c)) } }
                },
                if (m.notes != null) DocxIO.xmlSafe(notesOf(s)).trim().ifEmpty { null } else null,
            )
        }
        return withContext(Dispatchers.Default) {
            val back = runCatching { SlidesIO.read(bytes, pptx = true) }.getOrNull() ?: return@withContext R.string.error_save_check_format
            if (back.map { shown(it) } == want) null else R.string.error_save_check_format
        }
    }

    override fun markSaved() {
        val bytes = pendingBytes ?: return
        savedBytes = bytes
        workingBytes = bytes
        pendingBytes = null
        slidesChanged = false
        beforeAi = null
        history.clear()
        viewModelScope.launch {
            slides = runCatching { withContext(Dispatchers.Default) { parse(bytes) } }.getOrElse { slides }
            edits.clear()
        }
    }

    val canDeleteSlide: Boolean get() = slides.size > 1

    /** Moves, copies, deletes or adds a slide. [onDone] gets false when it couldn't be done. */
    fun slideOp(index: Int, op: SlidesIO.SlideOp, onDone: (Boolean) -> Unit) =
        run(onDone) { base, c -> SlidesIO.slideOp(base, index, op, c.boxes, c.cells, c.notes) }

    /** Moves, adds, deletes or formats something on slide [index]. */
    fun shapeOp(index: Int, op: SlidesIO.ShapeOp, onDone: (Boolean) -> Unit) =
        run(onDone) { base, c -> SlidesIO.shapeOp(base, index, op, c.boxes, c.cells, c.notes) }

    private fun run(onDone: (Boolean) -> Unit, block: (ByteArray, Changes) -> ByteArray?) {
        val base = workingBytes ?: return onDone(false)
        if (busy) return
        busy = true
        val c = changes()
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.Default) { block(base, c)?.let { it to parse(it) } }
            }.onFailure { android.util.Log.w("AllFiles", "Slide change failed", it) }.getOrNull()
            if (result != null) {
                history.before()
                workingBytes = result.first
                slides = result.second
                edits.clear()
                slidesChanged = true
            }
            busy = false
            onDone(result != null)
        }
    }

    private var beforeAi: State? = null

    /** The editable text boxes in order, as (slide, box) pairs. */
    private fun editableBoxes(): List<Pair<Int, Int>> = slides.flatMapIndexed { s, slide ->
        slide.boxes.mapIndexedNotNull { b, box -> if (box.editable) s to b else null }
    }

    override val supportsAi: Boolean get() = canEdit && !busy
    override fun aiPayload() = AiPayload(
        AiPayload.FORMAT_PARAGRAPHS,
        paragraphs = editableBoxes().map { (s, b) -> textOf(s, b) },
        keepCount = true,
    )

    override val supportsAiChat: Boolean get() = !loading && errorRes == null && slides.isNotEmpty()
    /** When editable: exactly the boxes [applyAi] fills, empty ones too, so the answer lines up with them. */
    override fun aiContext(): AiPayload = if (canEdit) aiPayload() else AiPayload(
        AiPayload.FORMAT_PARAGRAPHS,
        paragraphs = slides.flatMapIndexed { s, slide -> slide.boxes.indices.map { b -> textOf(s, b) } }.filter { it.isNotBlank() },
    )

    /** Which text boxes are on which slide, and what else is on it. */
    override suspend fun aiExtra(): String {
        var n = 0
        return slides.mapIndexed { s, slide ->
            val count = slide.boxes.indices.count { if (canEdit) slide.boxes[it].editable else textOf(s, it).isNotBlank() }
            buildString {
                append("Slide ${s + 1}")
                if (count > 0) append(": paragraphs ${n + 1} to ${n + count} of the file content")
                n += count
                slide.tables.forEachIndexed { t, rows ->
                    append("\nTable on slide ${s + 1}:")
                    rows.forEachIndexed { r, row -> append('\n').append(row.indices.joinToString(" | ") { c -> cellText(s, t, r, c) }) }
                }
                if (notesOf(s).isNotBlank()) append("\nSpeaker notes of slide ${s + 1}: ").append(notesOf(s))
            }
        }.joinToString("\n")
    }

    override suspend fun applyAi(result: AiPayload): Boolean {
        val texts = result.paragraphs ?: return false
        val boxes = editableBoxes()
        if (texts.size != boxes.size || busy) return false
        if (!editingState) startEditing()
        history.before()
        beforeAi = history.last
        boxes.forEachIndexed { i, (s, b) -> if (texts[i] != textOf(s, b)) edits[boxKey(s, b)] = texts[i] }
        return true
    }

    override fun undoAi() {
        if (busy) return
        history.undoTo(beforeAi)
        beforeAi = null
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { SlidesDocViewModel(app, file) } }
    }
}

@Composable
fun SlidesViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: SlidesDocViewModel = viewModel(key = "slides-${file.recent.id}", factory = SlidesDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    var confirmDelete by remember { mutableStateOf<Int?>(null) }
    var arranging by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
    val context = LocalContext.current
    val onOp: (Int, SlidesIO.SlideOp) -> Unit = { index, op ->
        vm.slideOp(index, op) { ok -> if (!ok) Toast.makeText(context, R.string.slide_op_failed, Toast.LENGTH_LONG).show() }
    }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.slides.isEmpty() -> CenteredMessage(R.string.office_empty)
        arranging != null && vm.isEditing && arranging!! < vm.slides.size -> SlideCanvas(vm, arranging!!, onClose = { arranging = null })
        else -> Column(Modifier.fillMaxSize().imePadding()) {
            if (vm.isEditing) Row { UndoRedoButtons(vm.steps.canUndo && !vm.busy, vm.steps.canRedo && !vm.busy, { vm.steps.undo() }, { vm.steps.redo() }) }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp)) {
            if (vm.editsCopy) item {
                ViewOnlyNote(
                    when {
                        vm.copyFailed -> R.string.office_view_only_slides_copy
                        vm.isEditing -> R.string.slides_copy_editing
                        else -> R.string.slides_copy_note
                    },
                )
            }
            item { ViewOnlyNote(R.string.slides_text_only_note) }
            itemsIndexed(vm.slides, key = { i, _ -> i }) { i, slide -> SlideCard(vm, i, slide, onOp, onArrange = { arranging = i }) { confirmDelete = i } }
            }
        }
    }
    confirmDelete?.let { i ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            text = { Text(stringResource(R.string.slide_delete_confirm, i + 1)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; onOp(i, SlidesIO.SlideOp.DELETE) }) { Text(stringResource(R.string.slide_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun SlideCard(
    vm: SlidesDocViewModel,
    s: Int,
    slide: SlideModel,
    onOp: (Int, SlidesIO.SlideOp) -> Unit,
    onArrange: () -> Unit,
    onDelete: () -> Unit,
) {
    val editing = vm.isEditing
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.slide_n, s + 1),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (editing) {
                    val enabled = !vm.busy
                    IconButton(enabled = enabled && s > 0, onClick = { onOp(s, SlidesIO.SlideOp.MOVE_UP) }) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.slide_move_up))
                    }
                    IconButton(enabled = enabled && s < vm.slides.size - 1, onClick = { onOp(s, SlidesIO.SlideOp.MOVE_DOWN) }) {
                        Icon(Icons.Filled.ArrowDownward, contentDescription = stringResource(R.string.slide_move_down))
                    }
                    IconButton(enabled = enabled, onClick = { onOp(s, SlidesIO.SlideOp.DUPLICATE) }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.slide_duplicate))
                    }
                    IconButton(enabled = enabled && vm.canDeleteSlide, onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.slide_delete))
                    }
                    IconButton(enabled = enabled, onClick = { onOp(s, SlidesIO.SlideOp.ADD_AFTER) }) {
                        Icon(Icons.Filled.AddBox, contentDescription = stringResource(R.string.slide_add_after))
                    }
                }
            }
            if (editing && slide.shapes.isNotEmpty()) TextButton(enabled = !vm.busy, onClick = onArrange) {
                Icon(Icons.Filled.Dashboard, contentDescription = null)
                Text(stringResource(R.string.slide_arrange), modifier = Modifier.padding(start = 6.dp))
            }
            slide.boxes.forEachIndexed { b, box ->
                val style = (if (box.isTitle) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
                    .copy(textDirection = TextDirection.Content)
                if (editing && box.editable) {
                    OutlinedTextField(
                        value = vm.textOf(s, b),
                        onValueChange = { vm.type(vm.boxKey(s, b), it) }, enabled = !vm.busy,
                        textStyle = style,
                        placeholder = { Text(stringResource(if (box.isTitle) R.string.slide_title_hint else R.string.slide_text_hint)) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                } else {
                    // Empty placeholders ("Click to add title") are only shown while editing.
                    for (p in box.paragraphs) {
                        if (box.paragraphs.all { it.isBlank() }) break
                        Text(
                            p,
                            style = style,
                            fontWeight = if (box.isTitle) FontWeight.SemiBold else null,
                            // Full width, so Hebrew lines start on the right.
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        )
                    }
                }
            }
            slide.tables.forEachIndexed { t, rows ->
                if (editing && slide.tableEditable.getOrNull(t) == true) CellGrid(vm, s, t, rows) else TableBlock(rows)
            }
            slide.pictures.forEach { PictureBlock(it.bytes) }
            Notes(vm, s, slide, editing)
        }
    }
}

@Composable
private fun CellGrid(vm: SlidesDocViewModel, s: Int, t: Int, rows: List<List<String>>) {
    OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp)) {
            rows.forEachIndexed { r, row ->
                Row {
                    for (c in row.indices) {
                        BasicTextField(
                            value = vm.cellText(s, t, r, c),
                            onValueChange = { vm.type(vm.cellKey(s, t, r, c), it) }, enabled = !vm.busy,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.width(140.dp).padding(2.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                .padding(6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Notes(vm: SlidesDocViewModel, s: Int, slide: SlideModel, editing: Boolean) {
    when {
        editing && slide.notes != null -> OutlinedTextField(
            value = vm.notesOf(s),
            onValueChange = { vm.type(vm.notesKey(s), it) }, enabled = !vm.busy,
            label = { Text(stringResource(R.string.slide_notes)) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        slide.notes != null -> Column(Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.slide_notes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Text(slide.notes, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content), modifier = Modifier.fillMaxWidth())
        }
        editing && !vm.editsCopy -> Text(
            stringResource(R.string.slide_no_notes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}
