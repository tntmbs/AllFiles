package com.allfiles.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    @Test fun fingerprintChangesWithAnyEdit() {
        fun text(s: String) = AiPayload(AiPayload.FORMAT_TEXT, text = s).fingerprint()
        fun table(vararg rows: List<String>) = AiPayload(AiPayload.FORMAT_TABLE, table = rows.toList()).fingerprint()
        assertEquals(text("שלום"), text("שלום"))
        assertNotEquals(text("a"), text("a "))
        assertNotEquals(table(listOf("ab", "c")), table(listOf("a", "bc")))
        assertNotEquals(table(listOf("a", "b")), table(listOf("a"), listOf("b")))
        assertNotEquals(table(listOf("a")), table(listOf("a"), emptyList()))
    }

    @Test fun chatsFromOlderVersionsStillLoad() {
        val m = aiJson.decodeFromString(ChatMsg.serializer(), """{"id":1,"role":"assistant","text":"Done","edit":{"format":"text","text":"x"},"editState":"pending"}""")
        assertNull(m.editBase)
        assertEquals("x", m.edit?.text)
    }
}
