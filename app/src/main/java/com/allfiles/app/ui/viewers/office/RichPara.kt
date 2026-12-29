package com.allfiles.app.ui.viewers.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocLook
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.ListKind
import com.allfiles.app.files.office.ParaAlign

enum class Mark { BOLD, ITALIC, UNDERLINE, STRIKE }

private fun DocLook.has(m: Mark) = when (m) { Mark.BOLD -> bold; Mark.ITALIC -> italic; Mark.UNDERLINE -> underline; Mark.STRIKE -> strike }

private fun DocLook.with(m: Mark, on: Boolean) = when (m) {
    Mark.BOLD -> copy(bold = on)
    Mark.ITALIC -> copy(italic = on)
    Mark.UNDERLINE -> copy(underline = on)
    Mark.STRIKE -> copy(strike = on)
}

/** How letters look on screen: Word's points are shown as sp. */
fun DocLook.span(): SpanStyle {
    val lines = listOfNotNull(TextDecoration.Underline.takeIf { underline || link != null }, TextDecoration.LineThrough.takeIf { strike })
    return SpanStyle(
        fontWeight = if (bold) FontWeight.Bold else null,
        fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = if (lines.isEmpty()) null else TextDecoration.combine(lines),
        fontSize = size?.let { it.coerceIn(6f, 72f).sp } ?: androidx.compose.ui.unit.TextUnit.Unspecified,
        color = colorOf(color) ?: if (link != null) Color(0xFF1A73E8) else Color.Unspecified,
    )
}

/** "FF0000" to a colour. Black ("000000") is left to the theme, or it couldn't be read on a dark screen. */
fun colorOf(hex: String?): Color? = hex?.takeIf { it.length == 6 && it != "000000" }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/**
 * One editable Word paragraph: its text plus the look of every character. Typing keeps the looks in step (new
 * letters take the look of the letter before them, or the one the user picked in the toolbar).
 */
class RichPara(val origIndex: Int?, text: String, looks: List<DocLook>, heading: Int, align: ParaAlign = ParaAlign.START, list: ListKind = ListKind.NONE, level: Int = 0) {
    constructor(origIndex: Int?, text: String, bold: BooleanArray, italic: BooleanArray, underline: BooleanArray, heading: Int) :
        this(origIndex, text, text.indices.map { DocLook(bold[it], italic[it], underline[it]) }, heading)

    /** Everything about the paragraph; replaced as a whole, so undo only has to keep the old one. */
    data class State(
        val value: TextFieldValue,
        val looks: List<DocLook>,
        val changed: Boolean,
        val heading: Int, val headingChanged: Boolean,
        val align: ParaAlign, val alignChanged: Boolean,
        val list: ListKind, val level: Int, val listChanged: Boolean,
    )

    private var state by mutableStateOf(State(TextFieldValue(text), looks, origIndex == null, heading, false, align, false, list, level, false))

    /** The list marker the file shows ("3."), until the list is changed here. */
    var filePrefix: String? = null
        private set

    val value: TextFieldValue get() = state.value
    val looks: List<DocLook> get() = state.looks
    val changed: Boolean get() = state.changed
    /** 0 = body text, 1..6 = heading level. */
    val heading: Int get() = state.heading
    /** The user picked a different paragraph style. */
    val headingChanged: Boolean get() = state.headingChanged
    val align: ParaAlign get() = state.align
    val list: ListKind get() = state.list
    val level: Int get() = state.level
    val listChanged: Boolean get() = state.listChanged
    val anyChange: Boolean get() = changed || headingChanged || state.alignChanged || listChanged

    val bold: BooleanArray get() = BooleanArray(looks.size) { looks[it].bold }

    fun changeHeading(level: Int) { if (level != heading) state = state.copy(heading = level, headingChanged = true) }
    fun changeAlign(a: ParaAlign) { if (a != align) state = state.copy(align = a, alignChanged = true) }
    fun changeList(kind: ListKind, level: Int = this.level) {
        val l = if (kind == ListKind.NONE) 0 else level.coerceIn(0, 8)
        if (kind != list || l != this.level) state = state.copy(list = kind, level = l, listChanged = true)
    }

    /** Look for the next typed letters, set by a toolbar button while nothing is selected. */
    private var pending by mutableStateOf<DocLook?>(null)

    fun onValueChange(new: TextFieldValue) {
        val old = value.text
        if (new.text != old) {
            var p = 0
            val maxP = minOf(old.length, new.text.length)
            while (p < maxP && old[p] == new.text[p]) p++
            var s = 0
            while (s < old.length - p && s < new.text.length - p && old[old.length - 1 - s] == new.text[new.text.length - 1 - s]) s++
            val inserted = new.text.length - p - s
            val before = lookAt(if (p > 0) p - 1 else p)
            // Typing after a link doesn't make the link longer; typing inside it does.
            val look = pending ?: if (before.link != null && lookAt(old.length - s).link != before.link) before.plain() else before
            state = state.copy(value = new, looks = looks.take(p) + List(inserted) { look } + looks.takeLast(s), changed = true)
        } else {
            if (new.selection != value.selection) pending = null
            state = state.copy(value = new)
        }
    }

    private fun lookAt(i: Int) = looks.getOrNull(i) ?: DocLook()

    /** The look at the cursor, or the one all of the selection has in common for what [same] compares. */
    private fun current(): DocLook = value.selection.let { sel -> pending?.takeIf { sel.collapsed } ?: lookAt(if (sel.collapsed) (sel.start - 1).coerceAtLeast(0) else sel.min) }

    /** True when the selection (or the typing look) has [mark]. Drives the toolbar's checked state. */
    fun has(mark: Mark): Boolean {
        val sel = value.selection
        return if (sel.collapsed) current().has(mark) else (sel.min until sel.max).all { lookAt(it).has(mark) }
    }

    val currentSize: Float? get() = current().size
    val currentColor: String? get() = current().color
    val currentLink: String? get() = current().link

    fun toggle(mark: Mark) { val on = !has(mark); change { it.with(mark, on) } }

    /** Changes the look of the selected letters, or of the next typed ones when nothing is selected. */
    fun change(block: (DocLook) -> DocLook) {
        val sel = value.selection
        if (sel.collapsed) pending = block(current()) else changeRange(sel.min, sel.max, block)
    }

    private fun changeRange(from: Int, to: Int, block: (DocLook) -> DocLook) {
        state = state.copy(looks = looks.mapIndexed { i, l -> if (i in from until to) block(l) else l }, changed = true)
    }

    /** Text of the selection, or of the link the cursor is in. */
    fun linkText(): String = linkRange().let { value.text.substring(it.min, it.max) }

    private fun linkRange(): TextRange {
        val sel = value.selection
        val url = currentLink
        if (!sel.collapsed || url == null) return TextRange(sel.min, sel.max)
        var a = (sel.start - 1).coerceAtLeast(0)
        var b = a
        while (a > 0 && lookAt(a - 1).link == url) a--
        while (b < value.text.length && lookAt(b).link == url) b++
        return TextRange(a, b)
    }

    /** Makes the selection (or the link the cursor is in) a link that shows [text]; an empty [url] removes the link. */
    fun setLink(text: String, url: String) {
        val r = linkRange()
        val before = lookAt(if (r.collapsed) r.min - 1 else r.min).plain()
        val look = if (url.isEmpty()) before else before.copy(link = url)
        val old = value.text.substring(r.min, r.max)
        val shown = text.ifEmpty { url }
        if (shown == old) { changeRange(r.min, r.max) { if (url.isEmpty()) it.plain() else it.copy(link = url) }; return }
        val t = value.text.replaceRange(r.min, r.max, shown)
        state = state.copy(value = TextFieldValue(t, TextRange(r.min + shown.length)), looks = looks.take(r.min) + List(shown.length) { look } + looks.drop(r.max), changed = true)
    }

    /**
     * Replaces every [find] with [replacement]; the new letters take the look of the first letter they
     * replace. Returns how many were replaced.
     */
    fun replaceAll(find: String, replacement: String, ignoreCase: Boolean): Int {
        if (find.isEmpty()) return 0
        val old = value.text
        val sb = StringBuilder()
        val new = ArrayList<DocLook>()
        var count = 0
        var i = 0
        while (i < old.length) {
            val at = old.indexOf(find, i, ignoreCase)
            val end = if (at < 0) old.length else at
            for (k in i until end) { sb.append(old[k]); new.add(lookAt(k)) }
            if (at < 0) break
            sb.append(replacement)
            repeat(replacement.length) { new.add(lookAt(at)) }
            count++
            i = at + find.length
        }
        if (count == 0) return 0
        state = state.copy(value = TextFieldValue(sb.toString(), TextRange(sb.length)), looks = new, changed = true)
        return count
    }

    fun select(range: TextRange) = onValueChange(value.copy(selection = range))

    fun snapshot(): State = state
    fun restore(s: State) { state = s; pending = null }

    fun toEdit() = DocxIO.EditPara(
        origIndex, value.text, looks, changed,
        heading = if (headingChanged || origIndex == null && heading > 0) heading else null,
        align = if (state.alignChanged) align else null,
        list = if (listChanged) list else null,
        level = level,
    )

    /** Shows the looks while typing. */
    fun transformation(): VisualTransformation = RichTransformation(looks)

    companion object {
        fun from(p: DocBlock.Para): RichPara {
            val looks = p.runs.flatMap { r -> List(r.text.length) { r.look } }
            val list = when { p.listPrefix == null -> ListKind.NONE; p.listPrefix == "•" -> ListKind.BULLET; else -> ListKind.NUMBER }
            return RichPara(p.editIndex, p.text, looks, p.heading, p.align, list, p.listLevel).also { it.filePrefix = p.listPrefix }
        }

        fun empty(like: RichPara? = null) =
            RichPara(null, "", emptyList(), 0, like?.align ?: ParaAlign.START, like?.list ?: ListKind.NONE, like?.level ?: 0)
                .also { if (like != null) it.state = it.state.copy(alignChanged = like.align != ParaAlign.START, listChanged = like.list != ListKind.NONE) }

        /** The marker each paragraph shows: the file's own for untouched lists, counted here for changed ones. */
        fun prefixes(paras: List<RichPara?>): List<String?> {
            val counts = IntArray(9)
            val out = ArrayList<String?>(paras.size)
            for (p in paras) {
                if (p == null || p.list != ListKind.NUMBER) {
                    if (p == null || p.list == ListKind.NONE) counts.fill(0)
                    out.add(if (p?.list == ListKind.BULLET) "•" else null)
                    continue
                }
                counts[p.level]++
                for (d in p.level + 1 until 9) counts[d] = 0
                val file = p.filePrefix.takeIf { !p.listChanged }
                file?.trimEnd('.')?.toIntOrNull()?.let { counts[p.level] = it }
                out.add(file ?: "${counts[p.level]}.")
            }
            return out
        }
    }
}

private data class RichTransformation(val looks: List<DocLook>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val styled = buildAnnotatedString {
            append(s)
            var start = 0
            while (start < s.length && start < looks.size) {
                val look = looks[start]
                var end = start + 1
                while (end < s.length && end < looks.size && looks[end] == look) end++
                addStyle(look.span(), start, end)
                start = end
            }
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }
}
