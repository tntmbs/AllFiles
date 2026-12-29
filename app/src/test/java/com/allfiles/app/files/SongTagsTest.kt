package com.allfiles.app.files

import com.allfiles.app.files.media.SongInfo
import com.allfiles.app.files.media.SongTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongTagsTest {
    private val files = listOf("v3.mp3", "v4.mp3", "none.mp3", "end.m4a", "start.m4a", "a.flac")
    private fun load(name: String) = javaClass.getResourceAsStream("/songs/$name")!!.readBytes()
    private val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 0, 7, 0xFF.toByte(), 0xD9.toByte())
    private val new = SongInfo("שיר חדש", "זמרת & co", "Älbum", "2024", "Pop", "3/12", jpg)

    @Test fun readsDetails() {
        SongTags.read(load("v3.mp3"), "mp3").let { assertEquals("Old", it.title); assertEquals("Some One", it.artist); assertEquals("Rock", it.genre); assertNull(it.cover) }
        assertEquals("שיר ישן", SongTags.read(load("v4.mp3"), "mp3").title)
        assertEquals("", SongTags.read(load("none.mp3"), "mp3").title)
        SongTags.read(load("start.m4a"), "m4a").let { assertEquals("Old", it.title); assertEquals("Jazz", it.genre); assertEquals("2/9", it.track) }
        assertEquals("Old", SongTags.read(load("a.flac"), "flac").title)
    }

    @Test fun changesEverythingButTheSound() {
        for (name in files) {
            val ext = name.substringAfter('.')
            val b = load(name)
            val old = SongTags.read(b, ext)
            val out = SongTags.write(b, ext, old, new)
            assertEquals(name, new, SongTags.read(out, ext))
            assertEquals(name, SongTags.sound(b, ext), SongTags.sound(out, ext))
            // And taking the details out again.
            val empty = SongTags.write(out, ext, new, SongInfo())
            assertEquals(name, SongInfo(), SongTags.read(empty, ext))
            assertEquals(name, SongTags.sound(b, ext), SongTags.sound(empty, ext))
            // One change leaves the others.
            assertEquals(name, new.copy(album = "B"), SongTags.read(SongTags.write(out, ext, new, new.copy(album = "B")), ext))
        }
    }

    @Test fun keepsDetailsTheAppDoesNotShow() {
        for (name in listOf("v3.mp3", "end.m4a", "a.flac")) {
            val ext = name.substringAfter('.')
            val b = load(name)
            assertTrue(name, String(SongTags.write(b, ext, SongTags.read(b, ext), new), Charsets.ISO_8859_1).contains("keep"))
        }
    }

    @Test fun oldHebrewAndOldTags() {
        val frame = "TIT2".toByteArray() + byteArrayOf(0, 0, 0, 5, 0, 0, 0) + "שלום".toByteArray(charset("windows-1255"))
        val b = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, frame.size.toByte()) + frame + load("none.mp3")
        assertEquals("שלום", SongTags.read(b, "mp3").title)
        val cafe = "TT2".toByteArray() + byteArrayOf(0, 0, 5, 0) + "café".toByteArray(Charsets.ISO_8859_1)
        val b2 = "ID3".toByteArray() + byteArrayOf(2, 0, 0, 0, 0, 0, cafe.size.toByte()) + cafe + load("none.mp3")
        assertEquals("café", SongTags.read(b2, "mp3").title)
        assertEquals(new, SongTags.read(SongTags.write(b2, "mp3", SongTags.read(b2, "mp3"), new), "mp3"))
        // Only the oldest kind of details, in the last 128 bytes.
        val v1 = ByteArray(128).also { "TAG".toByteArray().copyInto(it); "Song".toByteArray().copyInto(it, 3); "Me".toByteArray().copyInto(it, 33); it[127] = 17 }
        val b3 = load("none.mp3") + v1
        val old = SongTags.read(b3, "mp3")
        assertEquals(SongInfo("Song", "Me", genre = "Rock"), old)
        val out = SongTags.write(b3, "mp3", old, old.copy(title = "New"))
        assertEquals(old.copy(title = "New"), SongTags.read(out, "mp3"))
        assertEquals("New", String(out, out.size - 125, 3))
        assertEquals(SongTags.sound(b3, "mp3"), SongTags.sound(out, "mp3"))
    }

    @Test fun brokenFilesAreRefused() {
        for (name in files) {
            val b = load(name).copyOf(60)
            runCatching { SongTags.write(b, name.substringAfter('.'), SongInfo(), new) }.exceptionOrNull()?.let { assertTrue("$it", it is com.allfiles.app.files.media.SongFormatException) }
        }
    }
}
