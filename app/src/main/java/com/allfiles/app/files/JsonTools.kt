package com.allfiles.app.files

/**
 * JSON helpers for the text editor. They work on the text's own tokens (never re-printing numbers or strings),
 * so "Tidy up" only changes spaces and line breaks, never the data. Pure Kotlin, unit-tested.
 */
object JsonTools {

    /** Where a JSON text is broken: 1-based line and column, and a short English reason. */
    data class JsonError(val offset: Int, val line: Int, val column: Int, val reason: String)

    /** Returns null when [text] is valid JSON, otherwise where it first goes wrong. */
    fun check(text: String): JsonError? {
        val p = Parser(text)
        return try {
            p.skipWs()
            p.value()
            p.skipWs()
            if (p.i < text.length) p.fail("extra text after the end")
            null
        } catch (e: Fail) {
            val before = text.substring(0, e.offset.coerceIn(0, text.length))
            val line = before.count { it == '\n' } + 1
            val column = e.offset - (before.lastIndexOf('\n') + 1) + 1
            JsonError(e.offset, line, column, e.reason)
        }
    }

    /** Re-indents valid JSON with [indent] spaces. Returns null if the text isn't valid JSON. */
    fun pretty(text: String, indent: Int = 2): String? = reflow(text, indent)

    /** Removes all spaces and line breaks outside strings. Returns null if the text isn't valid JSON. */
    fun minify(text: String): String? = reflow(text, -1)

    private fun reflow(text: String, indent: Int): String? {
        if (check(text) != null) return null
        val out = StringBuilder(text.length + 16)
        var depth = 0
        var i = 0
        val pad = if (indent > 0) " ".repeat(indent) else ""
        fun newline() {
            if (indent < 0) return
            out.append('\n')
            repeat(depth) { out.append(pad) }
        }
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    val start = i
                    i++
                    while (i < text.length) {
                        if (text[i] == '\\') i += 2
                        else if (text[i] == '"') { i++; break }
                        else i++
                    }
                    out.append(text, start, i)
                    continue
                }
                c == '{' || c == '[' -> {
                    // Keep empty {} and [] on one line.
                    var j = i + 1
                    while (j < text.length && text[j].isWhitespace()) j++
                    val close = if (c == '{') '}' else ']'
                    if (j < text.length && text[j] == close) {
                        out.append(c).append(close)
                        i = j + 1
                        continue
                    }
                    out.append(c)
                    depth++
                    newline()
                }
                c == '}' || c == ']' -> {
                    depth--
                    newline()
                    out.append(c)
                }
                c == ',' -> {
                    out.append(c)
                    newline()
                }
                c == ':' -> out.append(if (indent < 0) ":" else ": ")
                c.isWhitespace() -> {}
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private class Fail(val offset: Int, val reason: String) : Exception(reason)

    /** A strict RFC 8259 checker that only reports where the text breaks. */
    private class Parser(val s: String) {
        var i = 0
        private var depth = 0

        fun fail(reason: String): Nothing = throw Fail(i, reason)

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun value() {
            if (i >= s.length) fail("unexpected end")
            when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> word("true")
                'f' -> word("false")
                'n' -> word("null")
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected character '$c'")
            }
        }

        private fun nest() {
            depth++
            if (depth > 500) fail("nested too deeply")
        }

        private fun obj() {
            nest(); i++; skipWs()
            if (i < s.length && s[i] == '}') { i++; depth--; return }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') fail("expected a name in quotes")
                str(); skipWs()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++; skipWs(); value(); skipWs()
                if (i >= s.length) fail("missing '}'")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; depth--; return }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun arr() {
            nest(); i++; skipWs()
            if (i < s.length && s[i] == ']') { i++; depth--; return }
            while (true) {
                skipWs(); value(); skipWs()
                if (i >= s.length) fail("missing ']'")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; depth--; return }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun str() {
            i++
            while (true) {
                if (i >= s.length) fail("unclosed text in quotes")
                val c = s[i]
                when {
                    c == '"' -> { i++; return }
                    c == '\\' -> {
                        if (i + 1 >= s.length) fail("unclosed text in quotes")
                        when (s[i + 1]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> i += 2
                            'u' -> {
                                if (i + 6 > s.length || !s.substring(i + 2, i + 6).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) fail("bad \\u escape")
                                i += 6
                            }
                            else -> fail("bad escape")
                        }
                    }
                    c < ' ' -> fail("line break or control character inside quotes")
                    else -> i++
                }
            }
        }

        private fun word(w: String) {
            if (!s.startsWith(w, i)) fail("unexpected word")
            i += w.length
        }

        private fun num() {
            if (s[i] == '-') i++
            if (i >= s.length) fail("bad number")
            if (s[i] == '0') i++
            else if (s[i] in '1'..'9') while (i < s.length && s[i].isDigit()) i++
            else fail("bad number")
            if (i < s.length && s[i] == '.') {
                i++
                if (i >= s.length || !s[i].isDigit()) fail("bad number")
                while (i < s.length && s[i].isDigit()) i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || !s[i].isDigit()) fail("bad number")
                while (i < s.length && s[i].isDigit()) i++
            }
        }
    }
}
