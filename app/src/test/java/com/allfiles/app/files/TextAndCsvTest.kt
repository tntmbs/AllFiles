package com.allfiles.app.files

import com.allfiles.app.files.csv.CsvCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCodecTest {

    @Test fun utf8WithoutBom() {
        val d = TextCodec.decode("שלום world\n".toByteArray(Charsets.UTF_8))
        assertEquals(Charsets.UTF_8, d.charset)
        assertEquals("שלום world\n", d.text)
        assertFalse(d.hasBom)
    }

    @Test fun utf8BomIsKeptOnSave() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abc".toByteArray()
        val d = TextCodec.decode(bytes)
        assertTrue(d.hasBom)
        assertEquals("abc", d.text)
        assertArrayEquals(bytes, TextCodec.encode(d.text, d))
    }

    @Test fun utf16LittleEndianWithBom() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "שלום".toByteArray(Charsets.UTF_16LE)
        val d = TextCodec.decode(bytes)
        assertEquals(Charsets.UTF_16LE, d.charset)
        assertEquals("שלום", d.text)
        assertArrayEquals(bytes, TextCodec.encode(d.text, d))
    }

    @Test fun windows1255OldHebrewFile() {
        val original = "שלום עולם, זה קובץ ישן\n"
        val bytes = original.toByteArray(TextCodec.WINDOWS_1255)
        val d = TextCodec.decode(bytes)
        assertEquals(TextCodec.WINDOWS_1255, d.charset)
        assertEquals(original, d.text)
        assertArrayEquals(bytes, TextCodec.encode(d.text, d))
    }

    @Test fun crlfIsNormalisedAndRestored() {
        val bytes = "a\r\nb\r\nc".toByteArray()
        val d = TextCodec.decode(bytes)
        assertEquals("\r\n", d.lineSeparator)
        assertEquals("a\nb\nc", d.text)
        assertArrayEquals(bytes, TextCodec.encode("a\nb\nc", d))
    }

    @Test fun emptyFile() {
        val d = TextCodec.decode(ByteArray(0))
        assertEquals("", d.text)
        assertEquals(0, TextCodec.encode("", d).size)
    }
}

class CsvCodecTest {

    @Test fun hebrewRoundTripUtf8() {
        val text = "שם,עיר,גיל\nדנה,תל אביב,30\n\"כהן, משה\",\"ירושלים\",41\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val (table, fmt) = CsvCodec.read(bytes, "csv")
        assertEquals(3, table.rows.size)
        assertEquals(listOf("כהן, משה", "ירושלים", "41"), table.rows[2])
        val out = CsvCodec.toBytes(table, fmt)
        // Only fields that need quotes are quoted when writing.
        assertEquals("שם,עיר,גיל\nדנה,תל אביב,30\n\"כהן, משה\",ירושלים,41\n", String(out, Charsets.UTF_8))
    }

    @Test fun hebrewWindows1255WithCrlfKeepsEncoding() {
        val text = "שם;עיר\r\nדנה;חיפה\r\n"
        val bytes = text.toByteArray(TextCodec.WINDOWS_1255)
        val (table, fmt) = CsvCodec.read(bytes, "csv")
        assertEquals(';', table.delimiter)
        assertEquals(listOf("דנה", "חיפה"), table.rows[1])
        assertArrayEquals(bytes, CsvCodec.toBytes(table, fmt))
    }

    @Test fun quotesNewlinesAndEscapes() {
        val text = "a,\"line1\nline2\",\"say \"\"hi\"\"\"\n"
        val table = CsvCodec.parse(text, ',')
        assertEquals(1, table.rows.size)
        assertEquals("line1\nline2", table.rows[0][1])
        assertEquals("say \"hi\"", table.rows[0][2])
        assertEquals(text, CsvCodec.write(table))
    }

    @Test fun tsv() {
        val (table, _) = CsvCodec.read("a\tb\n1\t2".toByteArray(), "tsv")
        assertEquals('\t', table.delimiter)
        assertEquals(listOf("1", "2"), table.rows[1])
        assertFalse(table.trailingNewline)
        assertEquals("a\tb\n1\t2", CsvCodec.write(table))
    }

    @Test fun emptyFieldsAndEmptyFile() {
        assertEquals(listOf("a", "", ""), CsvCodec.parse("a,,\n", ',').rows[0])
        assertEquals(0, CsvCodec.parse("", ',').rows.size)
    }
}

class EditHistoryTest {

    @Test fun typingIsMergedAndUndone() {
        val h = EditHistory()
        h.record("", "a", 0, 1, now = 0)
        h.record("a", "ab", 1, 2, now = 100)
        h.record("ab", "abc", 2, 3, now = 200)
        val r = h.undo("abc")!!
        assertEquals("", r.text)
        assertFalse(h.canUndo)
        assertEquals("abc", h.redo("")!!.text)
    }

    @Test fun pausesMakeSeparateSteps() {
        val h = EditHistory()
        h.record("", "a", 0, 1, now = 0)
        h.record("a", "ab", 1, 2, now = 5000)
        assertEquals("a", h.undo("ab")!!.text)
        assertEquals("", h.undo("a")!!.text)
    }

    @Test fun replaceInMiddleWithHebrew() {
        val h = EditHistory()
        h.record("שלום עולם", "שלום חבר", 5, 8, now = 0)
        assertEquals("שלום עולם", h.undo("שלום חבר")!!.text)
        assertEquals("שלום חבר", h.redo("שלום עולם")!!.text)
    }

    @Test fun newEditClearsRedo() {
        val h = EditHistory()
        h.record("", "x", 0, 1, now = 0)
        h.undo("x")
        h.record("", "y", 0, 1, now = 10_000)
        assertFalse(h.canRedo)
    }
}

class SyntaxHighlighterTest {

    @Test fun kotlinKeywordsStringsComments() {
        val r = SyntaxHighlighter.highlightLine("val s = \"hi\" // note", CodeLang.KOTLIN, SyntaxHighlighter.LineState.NORMAL)
        val types = r.tokens.map { it.type }
        assertTrue(SyntaxHighlighter.TokenType.KEYWORD in types)
        assertTrue(SyntaxHighlighter.TokenType.STRING in types)
        assertEquals(SyntaxHighlighter.TokenType.COMMENT, r.tokens.last().type)
    }

    @Test fun blockCommentCarriesToNextLine() {
        val states = SyntaxHighlighter.lineStartStates(listOf("int a; /* start", "still comment", "end */ int b;"), CodeLang.JAVA)
        assertEquals(SyntaxHighlighter.LineState.BLOCK_COMMENT, states[1])
        assertEquals(SyntaxHighlighter.LineState.BLOCK_COMMENT, states[2])
    }

    @Test fun jsonKeys() {
        val r = SyntaxHighlighter.highlightLine("  \"name\": \"דנה\",", CodeLang.JSON, SyntaxHighlighter.LineState.NORMAL)
        assertEquals(SyntaxHighlighter.TokenType.KEY, r.tokens[0].type)
        assertEquals(SyntaxHighlighter.TokenType.STRING, r.tokens[1].type)
    }

    @Test fun htmlTags() {
        val r = SyntaxHighlighter.highlightLine("<p class=\"x\">שלום</p>", CodeLang.HTML, SyntaxHighlighter.LineState.NORMAL)
        assertTrue(r.tokens.any { it.type == SyntaxHighlighter.TokenType.TAG })
        assertTrue(r.tokens.any { it.type == SyntaxHighlighter.TokenType.ATTRIBUTE })
    }
}

class HtmlExportTest {
    @Test fun escapesAndSetsDirection() {
        val html = HtmlExport.fromText("t", "<b>שלום</b>", monospace = false)
        assertTrue(html.contains("&lt;b&gt;שלום&lt;/b&gt;"))
        assertTrue(html.contains("dir=\"auto\""))
    }

    @Test fun markdownRawHtmlIsEscaped() {
        val html = HtmlExport.fromMarkdown("t", "# כותרת\n<script>alert(1)</script>")
        assertTrue(html.contains("<h1 dir=\"auto\">כותרת</h1>"))
        assertFalse(html.contains("<script>alert"))
    }
}
