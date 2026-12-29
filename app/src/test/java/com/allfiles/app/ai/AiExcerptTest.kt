package com.allfiles.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiExcerptTest {
    private val lines = List(20_000) { "line number $it of a long file with some words" }
    private fun text(l: List<String>) = AiPayload(AiPayload.FORMAT_TEXT, text = l.joinToString("\n"))

    @Test fun smallFilesAreSentWhole() {
        val p = text(lines.take(10))
        val e = AiExcerpt.of(p, "x", 60_000, true)
        assertEquals(p, e.payload)
        assertFalse(e.partial)
        assertTrue(e.gaps(10).isEmpty())
        assertEquals("new", e.whole(p, AiPayload(AiPayload.FORMAT_TEXT, text = "new"))!!.text)
    }

    @Test fun largeFilesSendTheStartAndTheMatchingParts() {
        val l = lines.toMutableList().also { it[15_321] = "המחיר של הזברה הוא 40 שקלים" }
        val e = AiExcerpt.of(text(l), "כמה עולה זברה?", 60_000, true)
        val sent = e.payload.text!!.split("\n")
        assertTrue(e.payload.size <= 60_000)
        assertTrue(e.partial)
        assertTrue("line number 0 of a long file with some words" in sent)
        assertTrue(l[15_321] in sent)
        assertTrue(l[15_320] in sent && l[15_322] in sent)
        assertTrue(e.gaps(l.size).isNotEmpty())
    }

    @Test fun aChangeToThePartsGoesBackIntoTheWholeFile() {
        val rnd = java.util.Random(5)
        val full = text(lines)
        val e = AiExcerpt.of(full, "12345 777", 20_000, true)
        val sent = e.payload.text!!.split("\n")
        repeat(30) {
            val a = rnd.nextInt(sent.size - 20)
            val b = a + 5 + rnd.nextInt(10)
            val edited = sent.toMutableList()
            edited[b] = "changed"
            edited.add(a + 1, "added")
            edited.removeAt(a)
            val whole = e.whole(full, AiPayload(AiPayload.FORMAT_TEXT, text = edited.joinToString("\n")))!!.text!!.split("\n")
            val want = lines.toMutableList()
            val at = lines.indexOf(sent[b]); val del = lines.indexOf(sent[a])
            want[at] = "changed"; want[del] = "added"
            assertEquals(want, whole)
        }
        // Lines added at the very end of what was sent.
        val more = e.whole(full, AiPayload(AiPayload.FORMAT_TEXT, text = (sent + "end").joinToString("\n")))!!.text!!.split("\n")
        assertEquals(lines.size + 1, more.size)
        assertEquals("end", more[lines.indexOf(sent.last()) + 1])
    }

    @Test fun tablesKeepTheHeaderAndTooWideOnesAreReadOnly() {
        val rows = listOf(listOf("name", "value")) + List(9000) { listOf("n$it", "v$it") }
        val e = AiExcerpt.of(AiPayload(AiPayload.FORMAT_TABLE, table = rows), "n8123", 60_000, true)
        assertEquals(rows[0], e.payload.table!![0])
        assertTrue(rows[8124] in e.payload.table!!)
        assertTrue(e.payload.table!!.size <= AiExcerpt.MAX_ITEMS)
        val wide = AiExcerpt.of(AiPayload(AiPayload.FORMAT_TABLE, table = listOf(List(300) { "$it" })), "x", 60_000, true)
        assertEquals(200, wide.payload.table!![0].size)
        assertFalse(wide.canEdit)
        assertTrue(wide.partial)
    }

    @Test fun oneHugeLineCanStillBeRead() {
        val json = "{" + (0 until 30_000).joinToString(",") { "\"key$it\":$it" } + "}"
        val e = AiExcerpt.of(AiPayload(AiPayload.FORMAT_TEXT, text = json), "key29000", 60_000, true)
        assertFalse(e.canEdit)
        assertTrue(e.payload.size <= 60_000)
        assertTrue("key29000" in e.payload.text!!)
        assertTrue(AiExcerpt.LEFT_OUT in e.payload.text!!)
    }

    @Test fun largeTextsAreComparedAndMergedToo() {
        val ai = lines.toMutableList().also { it[10] = "ai"; it[19_000] = "ai too" }
        val me = lines.toMutableList().also { it.add(9_000, "mine") }
        val m = AiMerge.merge(text(lines), text(ai), text(me))!!.text!!.split("\n")
        assertEquals(me.toMutableList().also { it[10] = "ai"; it[19_001] = "ai too" }, m)
        val diff = TextDiff.lines(lines, ai)!!
        assertEquals(listOf("ai", "ai too"), diff.filter { it.kind == TextDiff.Kind.ADDED }.map { it.text })
        assertEquals(2, diff.count { it.kind == TextDiff.Kind.REMOVED })
    }
}
