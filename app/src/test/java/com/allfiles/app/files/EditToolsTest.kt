package com.allfiles.app.files

import com.allfiles.app.files.csv.CsvOps
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class JsonToolsTest {
    @Test fun validJson() {
        assertNull(JsonTools.check("""{"a": [1, 2.5e3, -0, true, null], "b": {"c": "x\"yא"}}"""))
        assertNull(JsonTools.check("  []  "))
    }

    @Test fun reportsWhereItBreaks() {
        val e = JsonTools.check("{\n  \"a\": 1,\n  \"b\" 2\n}")
        assertNotNull(e)
        assertEquals(3, e!!.line)
        assertEquals(7, e.column)
        assertNotNull(JsonTools.check("{\"a\": 01}"))
        assertNotNull(JsonTools.check("[1, 2,]"))
        assertNotNull(JsonTools.check("{\"a\": 1} x"))
        assertNotNull(JsonTools.check("\"line\nbreak\""))
    }

    @Test fun prettyKeepsTokensExactly() {
        val src = """{"n":1.50,"s":"a, {b}: [c]","e":[],"o":{},"h":"שלום"}"""
        val pretty = JsonTools.pretty(src)!!
        assertEquals(
            "{\n  \"n\": 1.50,\n  \"s\": \"a, {b}: [c]\",\n  \"e\": [],\n  \"o\": {},\n  \"h\": \"שלום\"\n}",
            pretty,
        )
        assertEquals(src, JsonTools.minify(pretty))
        assertNull(JsonTools.pretty("{bad"))
    }
}

class MarkdownEditTest {
    @Test fun wrapAndUnwrap() {
        val e = MarkdownEdit.wrap("hello world", 6, 11, "**")
        assertEquals("hello **world**", e.text)
        assertEquals(8, e.start); assertEquals(13, e.end)
        val back = MarkdownEdit.wrap(e.text, e.start, e.end, "**")
        assertEquals("hello world", back.text)
        assertEquals("a **text** b", MarkdownEdit.wrap("a  b", 2, 2, "**", "text").text)
    }

    @Test fun linePrefixes() {
        val t = "one\ntwo\nthree"
        val list = MarkdownEdit.line(t, 0, t.length, MarkdownEdit.Line.NUMBERED)
        assertEquals("1. one\n2. two\n3. three", list.text)
        val bullets = MarkdownEdit.line(list.text, 0, list.text.length, MarkdownEdit.Line.BULLET)
        assertEquals("- one\n- two\n- three", bullets.text)
        val off = MarkdownEdit.line(bullets.text, 0, bullets.text.length, MarkdownEdit.Line.BULLET)
        assertEquals(t, off.text)
        // Only the line with the cursor.
        assertEquals("one\n## two\nthree", MarkdownEdit.line(t, 5, 5, MarkdownEdit.Line.HEADING2).text)
        assertEquals("one\n# two\nthree", MarkdownEdit.line("one\n## two\nthree", 6, 6, MarkdownEdit.Line.HEADING1).text)
    }

    @Test fun linkAndTable() {
        assertEquals("see [here](https://x.com)", MarkdownEdit.link("see here", 4, 8, "https://x.com", "t").text)
        val tbl = MarkdownEdit.table("", 0, 2, 1, "Col").text
        assertEquals("| Col 1 | Col 2 |\n| --- | --- |\n|  |  |\n", tbl)
    }
}

class CsvOpsTest {
    private val rows = listOf(
        listOf("name", "amount"),
        listOf("בננה", "10"),
        listOf("apple", "9"),
        listOf("", "100"),
        listOf("Cherry", ""),
    )

    @Test fun sortNumbersAndTextKeepingHeader() {
        val byAmount = CsvOps.sort(rows, 1, ascending = true, keepHeader = true, locale = Locale.ENGLISH)
        assertEquals(listOf("amount", "9", "10", "100", ""), byAmount.map { it[1] })
        val down = CsvOps.sort(rows, 1, ascending = false, keepHeader = true, locale = Locale.ENGLISH)
        assertEquals(listOf("amount", "100", "10", "9", ""), down.map { it[1] }) // empty cells stay last
        val byName = CsvOps.sort(rows, 0, ascending = true, keepHeader = true, locale = Locale.ENGLISH)
        assertEquals("name", byName[0][0])
        assertEquals(listOf("apple", "Cherry"), byName.drop(1).map { it[0] }.filter { it.isNotEmpty() && it[0] < '\u0590' })
        assertEquals("", byName.last()[0])
    }

    @Test fun numbers() {
        assertEquals(1234.5, CsvOps.number("1,234.5")!!, 0.0)
        assertEquals(12.0, CsvOps.number("12%")!!, 0.0)
        assertEquals(40.0, CsvOps.number("₪40")!!, 0.0)
        assertNull(CsvOps.number("abc"))
    }

    @Test fun moveFilterReplace() {
        assertEquals(listOf("amount", "name"), CsvOps.moveColumn(rows, 0, 1, 2)[0])
        assertEquals(rows[2], CsvOps.moveRow(rows, 2, 1)[1])
        assertEquals(listOf(2), CsvOps.filter(rows, "APP", skipHeader = true))
        val (out, n) = CsvOps.replaceAll(rows, "a", "A", matchCase = true)
        assertEquals(3, n) // name, amount, apple
        assertEquals("nAme", out[0][0])
        assertEquals("AA", CsvOps.columnName(26))
    }
}

class HexBufferTest {
    @Test fun editUndoRedo() {
        val b = HexBuffer(byteArrayOf(1, 2, 3, 4))
        b.overwrite(1, byteArrayOf(9))
        b.insert(0, byteArrayOf(7, 7))
        b.delete(5, 1)
        assertArrayEquals(byteArrayOf(7, 7, 1, 9, 3), b.toByteArray())
        assertTrue(b.isChanged(0)); assertTrue(b.isChanged(3)); assertFalse(b.isChanged(2))
        b.undo(); b.undo(); b.undo()
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), b.toByteArray())
        b.redo()
        assertArrayEquals(byteArrayOf(1, 9, 3, 4), b.toByteArray())
    }

    @Test fun overwritePastTheEndIsOneUndoStep() {
        val b = HexBuffer(byteArrayOf(1, 2))
        b.overwrite(1, byteArrayOf(5, 6, 7))
        assertArrayEquals(byteArrayOf(1, 5, 6, 7), b.toByteArray())
        b.undo()
        assertArrayEquals(byteArrayOf(1, 2), b.toByteArray())
        b.redo()
        assertArrayEquals(byteArrayOf(1, 5, 6, 7), b.toByteArray())
    }

    @Test fun findAndParse() {
        val b = HexBuffer("hello hello".toByteArray())
        assertEquals(6, b.find("hello".toByteArray(), 1))
        assertEquals(-1, b.find("xyz".toByteArray(), 0))
        assertArrayEquals(byteArrayOf(0x41, 0x0A), HexBuffer.parseHex("41 0a"))
        assertNull(HexBuffer.parseHex("4"))
        assertNull(HexBuffer.parseHex("zz"))
    }
}

class TextCodecEncodeTest {
    @Test fun canEncode() {
        assertTrue(TextCodec.canEncode("שלום", TextCodec.WINDOWS_1255))
        assertFalse(TextCodec.canEncode("שלום", TextCodec.WINDOWS_1252))
        assertTrue(TextCodec.canEncode("שלום 😀", Charsets.UTF_8))
    }
}
