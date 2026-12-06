package com.allfiles.app.ui.viewers.office

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import com.allfiles.app.appContainer
import com.allfiles.app.files.Kind
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.OfficeHtml
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** PowerPoint (.pptx: view + text edit; .ppt: view) and OpenDocument (.odp: view) presentations. */
class SlidesDocViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var slides by mutableStateOf<List<SlideModel>>(emptyList())
        private set

    /** Edited text of a box, keyed by "slide:boxIndex", as one string with a line per paragraph. */
    val edits = mutableStateMapOf<String, String>()

    private var savedBytes: ByteArray? = null
    private var pendingBytes: ByteArray? = null
    private var editingState by mutableStateOf(false)

    init {
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_OFFICE_BYTES) }
                savedBytes = bytes
                slides = withContext(Dispatchers.Default) { parse(bytes) }
            } catch (e: Throwable) {
                errorRes = officeErrorRes(e)
            } finally {
                loading = false
            }
        }
    }

    private fun parse(bytes: ByteArray): List<SlideModel> = when (file.type.kind) {
        Kind.PPTX -> SlidesIO.read(bytes, pptx = true)
        Kind.PPT -> SlidesIO.read(bytes, pptx = false)
        else -> OdfReader.readSlides(bytes)
    }

    fun key(slide: Int, box: Int) = "$slide:$box"

    fun textOf(slide: Int, box: Int): String =
        edits[key(slide, box)] ?: slides[slide].boxes[box].paragraphs.joinToString("\n")

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String? = if (canPrintHtml) OfficeHtml.slides(file.facts.name, slides) else null

    override val canEdit: Boolean get() = file.type.kind == Kind.PPTX && !loading && errorRes == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = editingState && edits.isNotEmpty()

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        edits.clear()
        editingState = false
    }

    override suspend fun serialize(): ByteArray {
        val original = savedBytes ?: throw IllegalStateException()
        val list = edits.mapNotNull { (k, v) ->
            val (s, b) = k.split(':').map { it.toInt() }
            val slide = slides.getOrNull(s) ?: return@mapNotNull null
            if (slide.boxes.getOrNull(b)?.editable != true) return@mapNotNull null
            SlidesIO.BoxEdit(s, SlidesIO.editableIndex(slide, b), v.split('\n'))
        }
        return withContext(Dispatchers.Default) { SlidesIO.write(original, list) }.also { pendingBytes = it }
    }

    private var beforeAi: Map<String, String>? = null

    /** The editable text boxes in order, as (slide, box) pairs. */
    private fun editableBoxes(): List<Pair<Int, Int>> = slides.flatMapIndexed { s, slide ->
        slide.boxes.mapIndexedNotNull { b, box -> if (box.editable) s to b else null }
    }

    override val supportsAi: Boolean get() = canEdit
    override fun aiPayload() = com.allfiles.app.ai.AiPayload(
        com.allfiles.app.ai.AiPayload.FORMAT_PARAGRAPHS,
        paragraphs = editableBoxes().map { (s, b) -> textOf(s, b) },
        keepCount = true,
    )

    override fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val texts = result.paragraphs ?: return false
        val boxes = editableBoxes()
        if (texts.size != boxes.size) return false
        if (!editingState) startEditing()
        beforeAi = edits.toMap()
        boxes.forEachIndexed { i, (s, b) -> if (texts[i] != textOf(s, b)) edits[key(s, b)] = texts[i] }
        return true
    }

    override fun undoAi() {
        val old = beforeAi ?: return
        beforeAi = null
        edits.clear()
        edits.putAll(old)
    }

    override fun markSaved() {
        val bytes = pendingBytes ?: return
        savedBytes = bytes
        pendingBytes = null
        viewModelScope.launch {
            slides = runCatching { withContext(Dispatchers.Default) { parse(bytes) } }.getOrElse { slides }
            edits.clear()
        }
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
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        vm.slides.isEmpty() -> CenteredMessage(R.string.office_empty)
        else -> LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(12.dp)) {
            if (file.type.kind != Kind.PPTX) item { ViewOnlyNote(R.string.office_view_only_slides) }
            else item { ViewOnlyNote(R.string.slides_text_only_note) }
            items(vm.slides, key = { it.number }) { slide -> SlideCard(vm, slide) }
        }
    }
}

@Composable
private fun SlideCard(vm: SlidesDocViewModel, slide: SlideModel) {
    val s = slide.number - 1
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(
                stringResource(R.string.slide_n, slide.number),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            slide.boxes.forEachIndexed { b, box ->
                if (vm.isEditing && box.editable) {
                    OutlinedTextField(
                        value = vm.textOf(s, b),
                        onValueChange = { vm.edits[vm.key(s, b)] = it },
                        textStyle = (if (box.isTitle) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
                            .copy(textDirection = TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                } else {
                    for (p in box.paragraphs) {
                        Text(
                            p,
                            style = (if (box.isTitle) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
                                .copy(textDirection = TextDirection.Content),
                            fontWeight = if (box.isTitle) FontWeight.SemiBold else null,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
            slide.tables.forEach { TableBlock(it) }
            slide.pictures.forEach { PictureBlock(it.bytes) }
        }
    }
}
