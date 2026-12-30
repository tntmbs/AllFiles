package com.allfiles.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiChatTest {
    private fun user(id: Long, t: String) = ChatMsg(id, ChatMsg.ROLE_USER, t)
    private fun ai(id: Long, t: String, error: String? = null, edit: AiPayload? = null) = ChatMsg(id, ChatMsg.ROLE_AI, t, edit = edit, error = error)

    @Test fun historyLeavesOutFailedAnswersAndJoinsSameSide() {
        val h = wireHistory(listOf(user(1, "a"), ai(2, "", error = AiErrors.BUSY), user(3, "b")))
        assertEquals(listOf(ChatWireMessage("user", "a\n\nb")), h)
    }

    @Test fun historyMentionsAChangeWithoutTheWholeFile() {
        val edit = AiPayload(AiPayload.FORMAT_TEXT, text = "x".repeat(50_000))
        val h = wireHistory(listOf(user(1, "fix"), ai(2, "Fixed.", edit = edit), user(3, "thanks")))
        assertEquals(3, h.size)
        assertEquals("Fixed.\n[I suggested a change to the file.]", h[1].content)
    }

    @Test fun historyDropsTheOldestToFitAndStartsWithTheUser() {
        val msgs = (1..40L).map { if (it % 2 == 1L) user(it, "q$it " + "y".repeat(2000)) else ai(it, "a$it " + "z".repeat(2000)) }
        val h = wireHistory(msgs)
        assertTrue(h.size <= ChatLimits.MAX_HISTORY_MESSAGES)
        assertTrue(h.sumOf { it.content.length } <= ChatLimits.MAX_HISTORY_CHARS)
        assertEquals("user", h.first().role)
        assertTrue(h.last().content.startsWith("a40"))
    }

    @Test fun readsServerEvents() {
        assertEquals(ChatEvent.Delta("שלום"), ChatClient.parseEvent("delta", """{"text":"שלום"}"""))
        val e = ChatClient.parseEvent("edit", """{"format":"table","table":[["a","b"]],"provider":"x"}""") as ChatEvent.Edit
        assertEquals(listOf(listOf("a", "b")), e.payload.table)
        assertEquals(ChatEvent.Error(AiErrors.BUSY), ChatClient.parseEvent("error", """{"error":"ai_busy"}"""))
        assertEquals(ChatEvent.Error(ChatErrors.INTERRUPTED), ChatClient.parseEvent("error", """{"error":"interrupted"}"""))
        assertEquals(ChatEvent.Error(AiErrors.BAD_RESULT), ChatClient.parseEvent("delta", "not json"))
        assertNull(ChatClient.parseEvent("ping", "{}"))
    }
}

class TextDiffTest {
    @Test fun marksRemovedAndAddedLines() {
        val d = TextDiff.lines(listOf("a", "b", "c", "d"), listOf("a", "B", "c", "d", "e"))!!
        assertEquals(
            listOf("=a", "-b", "+B", "=c", "=d", "+e"),
            d.map { (when (it.kind) { TextDiff.Kind.SAME -> "="; TextDiff.Kind.REMOVED -> "-"; TextDiff.Kind.ADDED -> "+" }) + it.text },
        )
    }

    @Test fun compactHidesLongUnchangedRuns() {
        val old = (1..20).map { "line $it" }
        val new = old.toMutableList().also { it[10] = "changed" }
        val c = TextDiff.compact(TextDiff.lines(old, new)!!, context = 1)
        assertEquals(listOf(null, "line 10", "line 11", "changed", "line 12", null), c.map { it?.text })
    }

    @Test fun givesUpOnHugeTexts() {
        val a = (1..301_000).map { "a$it" }
        assertNull(TextDiff.lines(a, a.reversed()))
        // Same start and end are skipped, so a small change in a big text still works.
        val big = a.take(3000)
        assertEquals(3001, TextDiff.lines(big, big + "x")!!.size)
    }

    @Test fun tableRowsAreLines() {
        assertEquals(listOf("a  |  b"), TextDiff.linesOf(AiPayload(AiPayload.FORMAT_TABLE, table = listOf(listOf("a", "b")))))
    }
}
