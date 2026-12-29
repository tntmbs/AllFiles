package com.allfiles.app.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ChatStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun chat(id: Long, vararg text: String) =
        ChatHistory(text.mapIndexed { i, t -> ChatMsg(id * 100 + i, if (i % 2 == 0) ChatMsg.ROLE_USER else ChatMsg.ROLE_AI, t, time = id * 1000 + i) }, id)

    @Test fun newChatKeepsTheOldOneAndItCanBeReopened() = runBlocking {
        val store = ChatStore(tmp.root)
        val a = chat(1, "\nשאלה ראשונה\nעוד", "answer")
        store.save(7, a)
        assertEquals(a, store.load(7))
        assertTrue(store.archive(7, a))
        store.save(7, chat(2, "second"))
        assertEquals(listOf(ChatInfo(1, "שאלה ראשונה", 1001, 2)), store.list(7))
        assertTrue(store.list(8).isEmpty())

        assertTrue(store.archive(7, chat(2, "second")))
        assertEquals(a, store.open(7, 1))
        assertEquals(a, store.load(7))
        assertEquals(listOf(2L), store.list(7).map { it.id })
    }

    @Test fun renameAndDelete() = runBlocking {
        val store = ChatStore(tmp.root)
        store.archive(7, chat(1, "one")); store.archive(7, chat(2, "two"))
        store.rename(7, 1, "  My chat ")
        assertEquals(listOf("two", "My chat"), store.list(7).map { it.title })
        store.delete(7, 2)
        assertEquals(listOf(1L), store.list(7).map { it.id })
        assertNull(store.open(7, 2))
        store.save(7, chat(3, "x"))
        store.drop(7)
        assertEquals(ChatHistory(), store.load(7))
        assertTrue(store.list(7).isEmpty())
    }

    @Test fun aHalfFinishedMoveShowsTheChatOnce() = runBlocking {
        val store = ChatStore(tmp.root)
        store.save(7, chat(1, "one")); store.archive(7, chat(1, "one"))
        assertTrue(store.list(7).isEmpty())
    }

    @Test fun chatsFromOlderVersionsLoad() = runBlocking {
        File(tmp.root, "7.json").writeText("""{"messages":[{"id":5,"role":"user","text":"hi","time":9}]}""")
        val c = ChatStore(tmp.root).load(7)
        assertEquals("hi", c.shownTitle)
        assertEquals(0L, c.id)
        assertFalse(c.messages.isEmpty())
    }
}
