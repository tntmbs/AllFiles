package com.allfiles.app.files.office

import java.nio.charset.Charset

/**
 * A small RTF reader: paragraphs with bold / italic / underline, Unicode (\uN) and code-page characters
 * (\'hh, using \ansicpg — e.g. 1255 for Hebrew). Pictures, fonts, colours and other "destinations" are
 * skipped. Good enough to read RTF files, which are view-only in AllFiles. Pure Kotlin.
 */
object RtfParser {

    private data class State(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var skip: Boolean = false,
        var ucSkip: Int = 1,
    )

    private val SKIP_DESTINATIONS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "headerl", "headerr", "footerl",
        "footerr", "footnote", "listtable", "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "themedata",
        "colorschememapping", "datastore", "latentstyles", "object", "fldinst", "filetbl", "revtbl", "pgdsctbl",
    )

    fun parse(rtf: String): List<DocBlock> {
        val blocks = ArrayList<DocBlock>()
        val runs = ArrayList<DocRun>()
        val text = StringBuilder()
        val stack = ArrayDeque<State>()
        var st = State()
        var charset: Charset = Charset.forName("windows-1252")
        var pendingBytes = java.io.ByteArrayOutputStream()
        var skipChars = 0

        fun flushBytes() {
            if (pendingBytes.size() > 0) {
                text.append(String(pendingBytes.toByteArray(), charset))
                pendingBytes = java.io.ByteArrayOutputStream()
            }
        }

        fun flushRun() {
            flushBytes()
            if (text.isNotEmpty()) {
                runs.add(DocRun(text.toString(), st.bold, st.italic, st.underline))
                text.setLength(0)
            }
        }

        fun endParagraph() {
            flushRun()
            blocks.add(DocBlock.Para(mergeRuns(runs)))
            runs.clear()
        }

        var i = 0
        val n = rtf.length
        while (i < n) {
            val c = rtf[i]
            when (c) {
                '{' -> {
                    flushRun()
                    stack.addLast(st.copy())
                    i++
                    // "{\*\dest ...}" is an optional destination we don't understand: skip it.
                    if (rtf.startsWith("\\*", i)) st.skip = true
                }
                '}' -> {
                    flushRun()
                    st = stack.removeLastOrNull() ?: State()
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= n) break
                    val next = rtf[i]
                    when {
                        next == '\'' -> {
                            val hex = rtf.substring(i + 1, minOf(i + 3, n))
                            i += 3
                            if (skipChars > 0) { skipChars--; continue }
                            if (!st.skip) hex.toIntOrNull(16)?.let { pendingBytes.write(it) }
                        }
                        next == '\\' || next == '{' || next == '}' -> {
                            if (!st.skip) { flushBytes(); text.append(next) }
                            i++
                        }
                        next == '~' -> { if (!st.skip) { flushBytes(); text.append(' ') }; i++ }
                        next == '-' || next == '_' -> { i++ }
                        next == '\n' || next == '\r' -> { if (!st.skip) endParagraph(); i++ }
                        next.isLetter() -> {
                            var j = i
                            while (j < n && rtf[j].isLetter()) j++
                            val word = rtf.substring(i, j)
                            var k = j
                            if (k < n && (rtf[k] == '-' || rtf[k].isDigit())) {
                                k++
                                while (k < n && rtf[k].isDigit()) k++
                            }
                            val param = if (k > j) rtf.substring(j, k).toIntOrNull() else null
                            if (k < n && rtf[k] == ' ') k++ // the delimiter space belongs to the control word
                            i = k
                            when (word) {
                                "par", "sect", "page" -> if (!st.skip) endParagraph()
                                "line" -> if (!st.skip) { flushBytes(); text.append('\n') }
                                "tab", "cell" -> if (!st.skip) { flushBytes(); text.append('\t') }
                                "row" -> if (!st.skip) endParagraph()
                                "b" -> { flushRun(); st.bold = param != 0 }
                                "i" -> { flushRun(); st.italic = param != 0 }
                                "ul" -> { flushRun(); st.underline = param != 0 }
                                "ulnone" -> { flushRun(); st.underline = false }
                                "plain" -> { flushRun(); st.bold = false; st.italic = false; st.underline = false }
                                "ansicpg" -> param?.let { p -> runCatching { charset = Charset.forName("windows-$p") } }
                                "uc" -> st.ucSkip = param ?: 1
                                "u" -> if (param != null) {
                                    if (!st.skip) {
                                        flushBytes()
                                        val code = if (param < 0) param + 65536 else param
                                        text.append(code.toChar())
                                    }
                                    skipChars = st.ucSkip
                                }
                                "emdash" -> if (!st.skip) { flushBytes(); text.append('—') }
                                "endash" -> if (!st.skip) { flushBytes(); text.append('–') }
                                "bullet" -> if (!st.skip) { flushBytes(); text.append('•') }
                                "lquote" -> if (!st.skip) { flushBytes(); text.append('‘') }
                                "rquote" -> if (!st.skip) { flushBytes(); text.append('’') }
                                "ldblquote" -> if (!st.skip) { flushBytes(); text.append('“') }
                                "rdblquote" -> if (!st.skip) { flushBytes(); text.append('”') }
                                else -> if (word in SKIP_DESTINATIONS) st.skip = true
                            }
                        }
                        else -> i++
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (skipChars > 0) skipChars--
                    else if (!st.skip) { flushBytes(); text.append(c) }
                    i++
                }
            }
        }
        flushRun()
        if (runs.isNotEmpty()) blocks.add(DocBlock.Para(mergeRuns(runs)))
        // Drop trailing empty paragraphs.
        while (blocks.isNotEmpty() && (blocks.last() as? DocBlock.Para)?.text?.isBlank() == true) blocks.removeAt(blocks.size - 1)
        return blocks
    }

    /** Joins neighbouring runs that have the same formatting. */
    fun mergeRuns(runs: List<DocRun>): List<DocRun> {
        val out = ArrayList<DocRun>()
        for (r in runs) {
            val last = out.lastOrNull()
            if (last != null && last.bold == r.bold && last.italic == r.italic && last.underline == r.underline) {
                out[out.size - 1] = last.copy(text = last.text + r.text)
            } else if (r.text.isNotEmpty()) {
                out.add(r)
            }
        }
        return out
    }
}
