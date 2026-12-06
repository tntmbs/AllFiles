package com.allfiles.app.ui.viewers.text

import android.app.Application
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.CodeLang
import com.allfiles.app.files.DecodedText
import com.allfiles.app.files.EditHistory
import com.allfiles.app.files.FileTooLargeException
import com.allfiles.app.files.Group
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.Kind
import com.allfiles.app.files.SyntaxHighlighter
import com.allfiles.app.files.TextCodec
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why a text file is read-only. */
enum class ReadOnlyReason { LARGE, NOT_TEXT }

/** The text split into lines, plus highlighter start states, for the fast (virtualised) view mode. */
class TextLines(val lines: List<String>, val states: Array<SyntaxHighlighter.LineState>?, val lang: CodeLang)

class TextDocViewModel(app: Application, private val file: OpenedFile, forcedText: Boolean) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess

    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var readOnlyReason by mutableStateOf<ReadOnlyReason?>(null)
        private set
    var lines by mutableStateOf<TextLines?>(null)
        private set

    /** Markdown / HTML: show the rendered preview instead of the source. */
    var preview by mutableStateOf(file.type.kind == Kind.MARKDOWN)

    // ------------------------------------------------------------- editing state
    private var decoded: DecodedText? = null
    private var savedText = ""
    private val history = EditHistory()

    var value by mutableStateOf(TextFieldValue(""))
        private set
    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    // ------------------------------------------------------------- find & replace
    var findOpen by mutableStateOf(false)
    var query by mutableStateOf("")
        private set
    var replacement by mutableStateOf("")
    var matchCase by mutableStateOf(false)
        private set

    /** Offsets of matches in the full text. */
    var matches by mutableStateOf<List<Int>>(emptyList())
        private set
    var currentMatch by mutableIntStateOf(-1)
        private set

    val kind: Kind = file.type.kind
    val name: String = file.facts.name
    private val lang: CodeLang = if (kind == Kind.CODE || kind == Kind.DATA || kind == Kind.HTML) file.type.lang else CodeLang.NONE
    val monospace: Boolean = kind == Kind.CODE || kind == Kind.DATA || kind == Kind.HTML || forcedText && kind.group != Group.TEXT

    /** Highlighting the whole text on every key press is only affordable for smaller files. */
    val highlightWhileEditing: Boolean get() = lang != CodeLang.NONE && value.text.length <= EDIT_HIGHLIGHT_LIMIT
    val editLang: CodeLang get() = lang

    init {
        if (forcedText && kind.group != Group.TEXT) readOnlyReason = ReadOnlyReason.NOT_TEXT
        viewModelScope.launch {
            try {
                val (d, large) = withContext(Dispatchers.IO) {
                    val bytes = access.readAll(file.readUri, MAX_TEXT_BYTES)
                    TextCodec.decode(bytes) to (bytes.size > MAX_EDIT_BYTES)
                }
                if (large && readOnlyReason == null) readOnlyReason = ReadOnlyReason.LARGE
                decoded = d
                val text = d.text
                savedText = text
                value = TextFieldValue(text)
                rebuildLines(text)
            } catch (e: FileTooLargeException) {
                errorRes = R.string.error_text_too_large
            } catch (e: OutOfMemoryError) {
                errorRes = R.string.error_text_too_large
            } catch (e: Exception) {
                errorRes = R.string.error_open_failed
            } finally {
                loading = false
            }
        }
    }

    private suspend fun rebuildLines(text: String) {
        lines = withContext(Dispatchers.Default) {
            val list = text.split('\n')
            val useLang = if (text.length <= VIEW_HIGHLIGHT_LIMIT) lang else CodeLang.NONE
            val states = if (SyntaxHighlighter.supports(useLang)) SyntaxHighlighter.lineStartStates(list, useLang) else null
            TextLines(list, states, useLang)
        }
        refreshMatches()
    }

    // ------------------------------------------------------------- DocumentHost

    override val canPrintHtml: Boolean get() = !loading && errorRes == null && value.text.length <= MAX_PRINT_CHARS

    override fun printHtml(): String? {
        if (!canPrintHtml) return null
        val text = value.text
        return when (kind) {
            Kind.MARKDOWN -> HtmlExport.fromMarkdown(name, text)
            Kind.HTML -> text
            else -> HtmlExport.fromText(name, text, monospace)
        }
    }

    override val canEdit: Boolean get() = !loading && errorRes == null && readOnlyReason == null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        if (!canEdit) return
        preview = false
        editingState = true
        refreshMatches()
    }

    override fun discardChanges() {
        val changed = value.text != savedText
        value = TextFieldValue(savedText)
        history.clear()
        updateUndoState()
        dirtyState = false
        editingState = false
        viewModelScope.launch { if (changed || lines == null) rebuildLines(savedText) else refreshMatches() }
    }

    override suspend fun serialize(): ByteArray {
        val d = decoded ?: throw IllegalStateException("not loaded")
        val text = value.text
        return withContext(Dispatchers.Default) { TextCodec.encode(text, d) }
    }

    private var beforeAi: String? = null

    override val supportsAi: Boolean get() = canEdit
    override fun aiPayload() = com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TEXT, text = value.text)

    override fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val text = result.text ?: return false
        if (!editingState) startEditing()
        beforeAi = value.text
        onEdit(TextFieldValue(text))
        return true
    }

    override fun undoAi() {
        val old = beforeAi ?: return
        beforeAi = null
        onEdit(TextFieldValue(old))
    }

    override fun markSaved() {
        savedText = value.text
        dirtyState = false
        viewModelScope.launch { rebuildLines(savedText) }
    }

    // ------------------------------------------------------------- editing

    fun onEdit(newValue: TextFieldValue) {
        val old = value
        if (old.text != newValue.text) {
            history.record(old.text, newValue.text, old.selection.start, newValue.selection.start)
            value = newValue
            dirtyState = newValue.text.length != savedText.length || newValue.text != savedText
            updateUndoState()
            if (findOpen && query.isNotEmpty()) refreshMatches()
        } else {
            value = newValue
        }
    }

    fun undo() {
        val r = history.undo(value.text) ?: return
        applyHistory(r)
    }

    fun redo() {
        val r = history.redo(value.text) ?: return
        applyHistory(r)
    }

    private fun applyHistory(r: EditHistory.Result) {
        value = TextFieldValue(r.text, TextRange(r.cursor))
        dirtyState = r.text != savedText
        updateUndoState()
        refreshMatches()
    }

    private fun updateUndoState() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    // ------------------------------------------------------------- find & replace

    fun updateQuery(q: String) {
        query = q
        refreshMatches()
    }

    fun toggleMatchCase() {
        matchCase = !matchCase
        refreshMatches()
    }

    private fun refreshMatches() {
        val q = query
        if (q.isEmpty() || !findOpen) {
            matches = emptyList(); currentMatch = -1; return
        }
        val text = value.text
        val found = ArrayList<Int>()
        var i = text.indexOf(q, 0, ignoreCase = !matchCase)
        while (i >= 0 && found.size < MAX_MATCHES) {
            found.add(i)
            i = text.indexOf(q, i + q.length.coerceAtLeast(1), ignoreCase = !matchCase)
        }
        matches = found
        currentMatch = if (found.isEmpty()) -1 else currentMatch.coerceIn(0, found.size - 1)
    }

    /** Moves to the next (or previous) match and returns its offset, or null. */
    fun step(forward: Boolean): Int? {
        if (matches.isEmpty()) return null
        val cursor = value.selection.start
        currentMatch = if (currentMatch < 0) {
            if (forward) matches.indexOfFirst { it >= cursor }.takeIf { it >= 0 } ?: 0
            else matches.indexOfLast { it < cursor }.takeIf { it >= 0 } ?: (matches.size - 1)
        } else {
            (currentMatch + if (forward) 1 else -1).mod(matches.size)
        }
        val start = matches[currentMatch]
        if (editingState) value = value.copy(selection = TextRange(start, start + query.length))
        return start
    }

    /** Replaces the selected match (if the selection is a match) and moves on. Returns the next match offset. */
    fun replaceCurrent(): Int? {
        val sel = value.selection
        val text = value.text
        val selected = if (sel.collapsed) "" else text.substring(sel.min, sel.max)
        if (selected.isNotEmpty() && selected.equals(query, ignoreCase = !matchCase)) {
            val newText = text.substring(0, sel.min) + replacement + text.substring(sel.max)
            onEdit(TextFieldValue(newText, TextRange(sel.min + replacement.length)))
            currentMatch = -1
        }
        return step(true)
    }

    fun replaceAll(): Int {
        if (query.isEmpty()) return 0
        val text = value.text
        val sb = StringBuilder()
        var count = 0
        var last = 0
        var i = text.indexOf(query, 0, ignoreCase = !matchCase)
        while (i >= 0) {
            sb.append(text, last, i).append(replacement)
            last = i + query.length
            count++
            i = text.indexOf(query, last, ignoreCase = !matchCase)
        }
        if (count == 0) return 0
        sb.append(text, last, text.length)
        onEdit(TextFieldValue(sb.toString(), TextRange(0)))
        currentMatch = -1
        return count
    }

    /** Line index that contains [offset] (view mode). */
    fun lineOf(offset: Int): Int {
        val text = value.text
        var line = 0
        val end = offset.coerceAtMost(text.length)
        for (k in 0 until end) if (text[k] == '\n') line++
        return line
    }

    val matchCount by derivedStateOf { matches.size }

    companion object {
        /** Above this the file opens read-only (the editor would freeze). */
        const val MAX_EDIT_BYTES = 5L * 1024 * 1024

        /** Above this we don't load the file as text at all (offer the hex viewer). */
        const val MAX_TEXT_BYTES = 20L * 1024 * 1024
        const val VIEW_HIGHLIGHT_LIMIT = 2_000_000
        const val EDIT_HIGHLIGHT_LIMIT = 100_000
        const val MAX_PRINT_CHARS = 2_000_000
        const val MAX_MATCHES = 10_000

        fun factory(app: Application, file: OpenedFile, forcedText: Boolean) = viewModelFactory {
            initializer { TextDocViewModel(app, file, forcedText) }
        }
    }
}
