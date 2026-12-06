// The editor uses the value-based BasicTextField + VisualTransformation on purpose: it is the only text field
// API that can colour code with span styles (the newer state-based field's OutputTransformation can't yet).
@file:Suppress("DEPRECATION")

package com.allfiles.app.ui.viewers.text

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.allfiles.app.files.CodeLang
import com.allfiles.app.files.SyntaxHighlighter
import com.allfiles.app.files.SyntaxHighlighter.TokenType
import com.allfiles.app.ui.theme.CodeColors

fun CodeColors.styleFor(type: TokenType): SpanStyle = when (type) {
    TokenType.KEYWORD -> SpanStyle(color = keyword, fontWeight = FontWeight.SemiBold)
    TokenType.STRING -> SpanStyle(color = string)
    TokenType.COMMENT -> SpanStyle(color = comment, fontStyle = FontStyle.Italic)
    TokenType.NUMBER -> SpanStyle(color = number)
    TokenType.TAG -> SpanStyle(color = tag)
    TokenType.ATTRIBUTE -> SpanStyle(color = attribute)
    TokenType.KEY -> SpanStyle(color = key)
    TokenType.PUNCTUATION -> SpanStyle()
}

/** Highlights one line (view mode) and marks search matches. */
fun highlightLine(
    line: String,
    lang: CodeLang,
    state: SyntaxHighlighter.LineState?,
    colors: CodeColors,
    query: String,
    matchCase: Boolean,
): AnnotatedString = buildAnnotatedString {
    append(line)
    if (state != null && lang != CodeLang.NONE) {
        for (t in SyntaxHighlighter.highlightLine(line, lang, state).tokens) {
            if (t.end > t.start) addStyle(colors.styleFor(t.type), t.start, t.end.coerceAtMost(line.length))
        }
    }
    addMatches(this, line, query, matchCase, colors.searchMatch)
}

private fun addMatches(builder: AnnotatedString.Builder, text: String, query: String, matchCase: Boolean, color: Color) {
    if (query.isEmpty()) return
    var i = text.indexOf(query, 0, ignoreCase = !matchCase)
    var guard = 0
    while (i >= 0 && guard++ < 2000) {
        builder.addStyle(SpanStyle(background = color), i, i + query.length)
        i = text.indexOf(query, i + query.length, ignoreCase = !matchCase)
    }
}

/**
 * Colours code inside the editor. Only styles are added, so offsets do not change (identity mapping).
 * A data class so Compose can skip work when nothing changed.
 */
data class CodeVisualTransformation(
    val lang: CodeLang,
    val colors: CodeColors,
    val highlight: Boolean,
    val query: String,
    val matchCase: Boolean,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val s = text.text
        val out = buildAnnotatedString {
            append(s)
            if (highlight && SyntaxHighlighter.supports(lang)) {
                var state = SyntaxHighlighter.LineState.NORMAL
                var lineStart = 0
                while (lineStart <= s.length) {
                    val nl = s.indexOf('\n', lineStart).let { if (it < 0) s.length else it }
                    val line = s.substring(lineStart, nl)
                    val result = SyntaxHighlighter.highlightLine(line, lang, state)
                    for (t in result.tokens) {
                        if (t.end > t.start) addStyle(colors.styleFor(t.type), lineStart + t.start, lineStart + t.end.coerceAtMost(line.length))
                    }
                    state = result.endState
                    lineStart = nl + 1
                }
            }
            addMatches(this, s, query, matchCase, colors.searchMatch)
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}
