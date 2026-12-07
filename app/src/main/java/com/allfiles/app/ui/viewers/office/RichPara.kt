package com.allfiles.app.ui.viewers.office

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocxIO

enum class Mark { BOLD, ITALIC, UNDERLINE }

/**
 * One editable Word paragraph: its text plus bold / italic / underline flags for every character.
 * Typing keeps the flags in step (new letters take the style of the letter before them, or the style the
 * user picked with the B / I / U buttons).
 */
class RichPara(val origIndex: Int?, text: String, bold: BooleanArray, italic: BooleanArray, underline: BooleanArray, heading: Int) {
    /** 0 = body text, 1..6 = heading level. */
    var heading by mutableStateOf(heading)
        private set
    /** The user picked a different paragraph style. */
    var headingChanged by mutableStateOf(false)
        private set

    fun changeHeading(level: Int) {
        if (level == heading) return
        heading = level
        headingChanged = true
    }

    var value by mutableStateOf(TextFieldValue(text))
        private set
    var bold by mutableStateOf(bold)
        private set
    var italic by mutableStateOf(italic)
        private set
    var underline by mutableStateOf(underline)
        private set
    var changed by mutableStateOf(origIndex == null)
        private set

    /** Style for the next typed letters, set by a toolbar button while nothing is selected. */
    private var pending by mutableStateOf<Triple<Boolean, Boolean, Boolean>?>(null)

    fun onValueChange(new: TextFieldValue) {
        val old = value.text
        if (new.text != old) {
            var p = 0
            val maxP = minOf(old.length, new.text.length)
            while (p < maxP && old[p] == new.text[p]) p++
            var s = 0
            while (s < old.length - p && s < new.text.length - p && old[old.length - 1 - s] == new.text[new.text.length - 1 - s]) s++
            val inserted = new.text.length - p - s
            val style = pending ?: styleAt(if (p > 0) p - 1 else p)
            bold = splice(bold, old.length, p, s, inserted, style.first)
            italic = splice(italic, old.length, p, s, inserted, style.second)
            underline = splice(underline, old.length, p, s, inserted, style.third)
            changed = true
        }
        if (new.selection != value.selection && new.text == old) pending = null
        value = new
    }

    private fun styleAt(i: Int) = Triple(bold.at(i), italic.at(i), underline.at(i))

    private fun BooleanArray.at(i: Int) = i in indices && this[i]

    private fun splice(a: BooleanArray, oldLen: Int, p: Int, s: Int, inserted: Int, flag: Boolean): BooleanArray {
        val out = BooleanArray(p + inserted + s)
        for (i in 0 until p) out[i] = a.at(i)
        for (i in 0 until inserted) out[p + i] = flag
        for (i in 0 until s) out[p + inserted + i] = a.at(oldLen - s + i)
        return out
    }

    /** True when the selection (or the typing style) has [mark]. Drives the toolbar's checked state. */
    fun has(mark: Mark): Boolean {
        val sel = value.selection
        if (sel.collapsed) {
            val st = pending ?: styleAt(if (sel.start > 0) sel.start - 1 else 0)
            return when (mark) { Mark.BOLD -> st.first; Mark.ITALIC -> st.second; Mark.UNDERLINE -> st.third }
        }
        val arr = array(mark)
        return (sel.min until sel.max).all { arr.at(it) }
    }

    private fun array(mark: Mark) = when (mark) { Mark.BOLD -> bold; Mark.ITALIC -> italic; Mark.UNDERLINE -> underline }

    fun toggle(mark: Mark) {
        val sel = value.selection
        if (sel.collapsed) {
            val st = pending ?: styleAt(if (sel.start > 0) sel.start - 1 else 0)
            pending = when (mark) {
                Mark.BOLD -> st.copy(first = !st.first)
                Mark.ITALIC -> st.copy(second = !st.second)
                Mark.UNDERLINE -> st.copy(third = !st.third)
            }
            return
        }
        val on = !has(mark)
        val arr = array(mark).copyOf(value.text.length)
        for (i in sel.min until sel.max) arr[i] = on
        when (mark) { Mark.BOLD -> bold = arr; Mark.ITALIC -> italic = arr; Mark.UNDERLINE -> underline = arr }
        changed = true
    }

    /**
     * Replaces every [find] with [replacement]; the new letters take the style of the first letter they
     * replace. Returns how many were replaced.
     */
    fun replaceAll(find: String, replacement: String, ignoreCase: Boolean): Int {
        if (find.isEmpty()) return 0
        val old = value.text
        val sb = StringBuilder()
        val nb = ArrayList<Boolean>(); val ni = ArrayList<Boolean>(); val nu = ArrayList<Boolean>()
        var count = 0
        var i = 0
        while (i < old.length) {
            val at = old.indexOf(find, i, ignoreCase)
            val end = if (at < 0) old.length else at
            for (k in i until end) { sb.append(old[k]); nb.add(bold.at(k)); ni.add(italic.at(k)); nu.add(underline.at(k)) }
            if (at < 0) break
            sb.append(replacement)
            repeat(replacement.length) { nb.add(bold.at(at)); ni.add(italic.at(at)); nu.add(underline.at(at)) }
            count++
            i = at + find.length
        }
        if (count == 0) return 0
        bold = nb.toBooleanArray(); italic = ni.toBooleanArray(); underline = nu.toBooleanArray()
        value = TextFieldValue(sb.toString(), TextRange(sb.length))
        changed = true
        return count
    }

    fun select(range: TextRange) {
        value = value.copy(selection = range)
    }

    /** Everything needed to put this paragraph back as it was (used by "Undo AI"). */
    class Snapshot(
        val value: TextFieldValue, val bold: BooleanArray, val italic: BooleanArray, val underline: BooleanArray,
        val changed: Boolean, val heading: Int, val headingChanged: Boolean,
    )

    fun snapshot() = Snapshot(value, bold, italic, underline, changed, heading, headingChanged)

    fun restore(s: Snapshot) {
        value = s.value; bold = s.bold; italic = s.italic; underline = s.underline; changed = s.changed
        heading = s.heading; headingChanged = s.headingChanged
    }

    fun toEdit() = DocxIO.EditPara(
        origIndex, value.text, bold, italic, underline, changed,
        heading = if (headingChanged || origIndex == null && heading > 0) heading else null,
    )

    /** Shows the flags as styles while typing. */
    fun transformation(): VisualTransformation = RichTransformation(bold, italic, underline)

    companion object {
        fun from(p: DocBlock.Para): RichPara {
            val text = p.text
            val b = BooleanArray(text.length)
            val i = BooleanArray(text.length)
            val u = BooleanArray(text.length)
            var pos = 0
            for (r in p.runs) {
                for (k in r.text.indices) {
                    b[pos + k] = r.bold; i[pos + k] = r.italic; u[pos + k] = r.underline
                }
                pos += r.text.length
            }
            return RichPara(p.editIndex, text, b, i, u, p.heading)
        }

        fun empty() = RichPara(null, "", BooleanArray(0), BooleanArray(0), BooleanArray(0), 0)
    }
}

private class RichTransformation(val bold: BooleanArray, val italic: BooleanArray, val underline: BooleanArray) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val styled = buildAnnotatedString {
            append(s)
            var start = 0
            fun flag(a: BooleanArray, i: Int) = i < a.size && a[i]
            while (start < s.length) {
                var end = start + 1
                while (end < s.length && flag(bold, end) == flag(bold, start) && flag(italic, end) == flag(italic, start) &&
                    flag(underline, end) == flag(underline, start)
                ) end++
                val b = flag(bold, start)
                val it = flag(italic, start)
                val u = flag(underline, start)
                if (b || it || u) {
                    addStyle(
                        SpanStyle(
                            fontWeight = if (b) FontWeight.Bold else null,
                            fontStyle = if (it) FontStyle.Italic else null,
                            textDecoration = if (u) TextDecoration.Underline else null,
                        ),
                        start, end,
                    )
                }
                start = end
            }
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is RichTransformation && other.bold === bold && other.italic === italic && other.underline === underline
    override fun hashCode() = System.identityHashCode(bold) * 31 + System.identityHashCode(italic) * 7 + System.identityHashCode(underline)
}
