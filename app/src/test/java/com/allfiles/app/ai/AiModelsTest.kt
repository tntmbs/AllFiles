package com.allfiles.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiModelsTest {

    @Test fun requestLeavesOutEmptyFields() {
        val payload = AiPayload(AiPayload.FORMAT_TEXT, text = "שלום")
        val json = aiJson.encodeToString(AiRequest.serializer(), AiRequest.of(payload, "Fix", "a.txt", "he"))
        assertTrue(json.contains("\"format\":\"text\""))
        assertTrue(json.contains("\"text\":\"שלום\""))
        assertFalse(json.contains("paragraphs"))
        assertFalse(json.contains("keepCount"))
    }

    @Test fun responseIgnoresUnknownKeys() {
        val r = aiJson.decodeFromString(AiResponse.serializer(), """{"format":"table","table":[["a","b"]],"provider":"groq","extra":1}""")
        assertEquals(listOf(listOf("a", "b")), r.table)
        assertNull(r.text)
    }

    @Test fun shapeChecks() {
        val slides = AiPayload(AiPayload.FORMAT_PARAGRAPHS, paragraphs = listOf("Title", "Body"), keepCount = true)
        assertTrue(AiResponse("paragraphs", paragraphs = listOf("T", "B")).matches(slides))
        assertFalse(AiResponse("paragraphs", paragraphs = listOf("T")).matches(slides))
        assertFalse(AiResponse("text", text = "T").matches(slides))

        val doc = slides.copy(keepCount = false)
        assertTrue(AiResponse("paragraphs", paragraphs = listOf("One")).matches(doc))

        val text = AiPayload(AiPayload.FORMAT_TEXT, text = "x")
        assertFalse(AiResponse("text").matches(text))
    }

    @Test fun sizeCountsCharacters() {
        assertEquals(5, AiPayload(AiPayload.FORMAT_TEXT, text = "hello").size)
        assertEquals(4, AiPayload(AiPayload.FORMAT_TABLE, table = listOf(listOf("a", "b"))).size)
    }

    @Test fun outcomeRoundTrip() {
        val o = AiOutcome(7, "Shorter", result = AiPayload(AiPayload.FORMAT_TEXT, text = "hi"))
        val back = aiJson.decodeFromString(AiOutcome.serializer(), aiJson.encodeToString(AiOutcome.serializer(), o))
        assertEquals(o, back)
    }
}
