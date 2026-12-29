package com.allfiles.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeEditTest {
    private fun align(old: List<String>, new: List<String>) = ParagraphMatch.align(old, new)

    @Test fun addedParagraphDoesNotShiftTheRest() {
        val old = listOf("Title", "First part", "Second heading", "Second part")
        assertEquals(listOf(0, 1, null, 2, 3), align(old, listOf("Title", "First part", "Something new", "Second heading", "Second part")))
        assertEquals(listOf(null, 0, 1, 2, 3), align(old, listOf("Something new") + old))
        assertEquals(listOf(0, 1, 2, 3, null), align(old, old + "Something new"))
    }

    @Test fun removedParagraphDoesNotShiftTheRest() {
        assertEquals(listOf(0, 2, 3), align(listOf("a", "b", "c", "d"), listOf("a", "c", "d")))
        assertEquals(emptyList<Int?>(), align(listOf("a"), emptyList()))
    }

    @Test fun editedAndAddedParagraphsNextToEachOther() {
        assertEquals(listOf(null, 0, 1), align(listOf("Helo wrld", "The secnd line here"), listOf("Brand new intro", "Hello world", "The second line here")))
        assertEquals(listOf(null, 0), align(listOf("שלום לכולם"), listOf("פתיחה חדשה", "שלום לכולם!")))
    }

    @Test fun translatedTextIsMatchedInOrder() {
        assertEquals(listOf(0, 1, 2), align(listOf("Hello", "", "Goodbye"), listOf("שלום", "", "להתראות")))
        assertEquals(listOf(0, 1), align(listOf("Hello", "Goodbye"), listOf("שלום", "להתראות")))
    }

    @Test fun orderIsKeptAndNoParagraphIsUsedTwice() {
        val rnd = java.util.Random(7)
        val words = listOf("", "a", "alpha", "alpha beta", "beta gamma", "gamma")
        repeat(500) {
            val old = List(rnd.nextInt(9)) { words[rnd.nextInt(words.size)] }
            val new = List(rnd.nextInt(9)) { words[rnd.nextInt(words.size)] }
            val r = align(old, new)
            assertEquals(new.size, r.size)
            val used = r.filterNotNull()
            assertEquals(used.distinct().sorted(), used)
            if (old == new) assertEquals(old.indices.toList(), used)
        }
    }

    @Test fun hugeDocumentsStillWork() {
        val old = List(3000) { "old $it" }
        assertEquals(old.indices.toList<Int?>(), align(old, List(3000) { "new $it" }))
    }

    private fun text(s: String) = AiPayload(AiPayload.FORMAT_TEXT, text = s)
    private fun paras(vararg p: String, keep: Boolean = false) = AiPayload(AiPayload.FORMAT_PARAGRAPHS, paragraphs = p.toList(), keepCount = keep)
    private fun table(vararg rows: List<String>) = AiPayload(AiPayload.FORMAT_TABLE, table = rows.toList())

    @Test fun mergeKeepsWhatTheUserTyped() {
        val base = text("one\ntwo\nthree\nfour")
        assertEquals(text("one!\ntwo\nadded\nthree\nfour, mine"), AiMerge.merge(base, text("one!\ntwo\nadded\nthree\nfour"), text("one\ntwo\nthree\nfour, mine")))
        // Next to each other, but not the same line.
        assertEquals(text("ONE\nTWO\nthree\nfour"), AiMerge.merge(base, text("ONE\ntwo\nthree\nfour"), text("one\nTWO\nthree\nfour")))
        assertEquals(text("x"), AiMerge.merge(base, text("x"), base))
        assertEquals(paras("new", "a", "b", "mine"), AiMerge.merge(paras("a", "b"), paras("new", "a", "b"), paras("a", "b", "mine")))
    }

    @Test fun mergeRefusesWhenBothChangedTheSamePlace() {
        assertNull(AiMerge.merge(text("one\ntwo"), text("one\n2"), text("one\ntwo...")))
        assertNull(AiMerge.merge(text("one\ntwo"), text("one"), text("one\ntwo...")))
        assertNull(AiMerge.merge(paras("a", "b", keep = true), paras("a", "B", keep = true), paras("a", keep = true)))
        assertEquals(text("one\n2"), AiMerge.merge(text("one\ntwo"), text("one\n2"), text("one\n2")))
    }

    @Test fun mergeWorksPerCellAndPerTextBox() {
        val base = table(listOf("n", "v"), listOf("a", "1"))
        assertEquals(table(listOf("n", "v"), listOf("A", "2")), AiMerge.merge(base, table(listOf("n", "v"), listOf("a", "2")), table(listOf("n", "v"), listOf("A", "1"))))
        assertNull(AiMerge.merge(base, table(listOf("n", "v"), listOf("a", "2")), table(listOf("n", "v"), listOf("a", "3"))))
        assertEquals(paras("A", "", "C", keep = true), AiMerge.merge(paras("a", "", "c", keep = true), paras("A", "", "c", keep = true), paras("a", "", "C", keep = true)))
    }

    @Test fun mergeOfRandomEditsNeverLosesOneSide() {
        val rnd = java.util.Random(3)
        repeat(500) {
            val base = List(8) { "line $it" }
            val ai = base.toMutableList().also { l -> l[rnd.nextInt(3)] = "ai" }
            val me = base.toMutableList().also { l -> l.add(4 + rnd.nextInt(5), "me") }
            val m = AiMerge.merge(text(base.joinToString("\n")), text(ai.joinToString("\n")), text(me.joinToString("\n")))!!.text!!.split("\n")
            assertEquals(9, m.size)
            assertEquals(1, m.count { it == "ai" })
            assertEquals(1, m.count { it == "me" })
        }
    }

    @Test fun chatsFromOlderVersionsStillLoad() {
        val m = aiJson.decodeFromString(ChatMsg.serializer(), """{"id":1,"role":"assistant","text":"Done","edit":{"format":"text","text":"x"},"editState":"pending","editBase":"abc"}""")
        assertNull(m.editFrom)
        assertEquals("x", m.edit?.text)
    }

    @Test fun onlyTheNewestChangesStayMergeable() {
        val all = (1..8L).map { ChatMsg(it, ChatMsg.ROLE_AI, "", edit = text("x"), editFrom = text("y")) }
        assertEquals(listOf(4L, 5L, 6L, 7L, 8L), storable(all).filter { it.editFrom != null }.map { it.id })
    }
}
