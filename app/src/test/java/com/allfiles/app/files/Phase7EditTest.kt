package com.allfiles.app.files

import com.allfiles.app.files.archive.ArchiveItem
import com.allfiles.app.files.archive.ArchivePlan
import com.allfiles.app.files.archive.ArchiveWriter
import com.allfiles.app.files.archive.PlanProblem
import com.allfiles.app.files.db.AccessSource
import com.allfiles.app.files.db.BadValueException
import com.allfiles.app.files.db.checkAccess
import com.allfiles.app.files.media.MidiChange
import com.allfiles.app.files.media.MidiEdit
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.files.misc.EpubEdit
import com.allfiles.app.files.misc.EpubMeta
import com.healthmarketscience.jackcess.ColumnBuilder
import com.healthmarketscience.jackcess.DataType
import com.healthmarketscience.jackcess.Database
import com.healthmarketscience.jackcess.DatabaseBuilder
import com.healthmarketscience.jackcess.TableBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

class Phase7EditTest {

    // ------------------------------------------------------------------ archives

    private val originals = mapOf(
        "readme.txt" to "hello".toByteArray(),
        "docs/a.txt" to "AAAA".toByteArray(),
        "docs/sub/b.txt" to "BB".toByteArray(),
    )

    private fun plan() = ArchivePlan.of(
        listOf(
            ArchiveItem("readme.txt", false, 5, 1_000_000, false),
            ArchiveItem("docs", true, 0, 0, false),
            ArchiveItem("docs/a.txt", false, 4, 1_000_000, false),
            ArchiveItem("docs/sub", true, 0, 0, false),
            ArchiveItem("docs/sub/b.txt", false, 2, 1_000_000, false),
        ),
    )

    private fun write(p: ArchivePlan): ByteArray {
        val out = ByteArrayOutputStream()
        ArchiveWriter.writeZip(p, out) { want, sink: (String) -> OutputStream? ->
            for ((path, data) in originals) {
                if (path !in want) continue
                sink(path)?.use { it.write(data) }
            }
        }
        return out.toByteArray()
    }

    @Test fun archiveDeleteRenameAddFolder() {
        val added = File.createTempFile("add", ".bin").apply { writeBytes(ByteArray(10) { it.toByte() }); deleteOnExit() }
        var p = plan().delete("docs/sub")
        p = p.rename("docs", "papers").plan!!
        assertEquals(PlanProblem.NAME_TAKEN, p.rename("readme.txt", "papers").problem)
        assertEquals(PlanProblem.BAD_NAME, p.rename("readme.txt", "a/b").problem)
        p = p.addFile("papers", "readme.txt", added, 1000).plan!!
        p = p.addFile("", "readme.txt", added, 1000).plan!! // name taken: becomes "readme (2).txt"
        assertEquals(PlanProblem.TOO_LARGE, p.addFile("", "big", added, 20).problem)
        p = p.newFolder("", "empty").plan!!

        val files = ArchiveWriter.zipFiles(write(p).inputStream())
        assertEquals(
            mapOf("readme.txt" to 5L, "papers/a.txt" to 4L, "papers/readme.txt" to 10L, "readme (2).txt" to 10L),
            files,
        )
        // The empty folder is kept as a folder entry.
        val names = java.util.zip.ZipInputStream(write(p).inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toList() }
        assertTrue("empty/" in names)
        assertFalse(names.any { it.startsWith("docs") })
    }

    @Test fun archiveUnchangedPlanKeepsEverything() {
        val files = ArchiveWriter.zipFiles(write(plan()).inputStream())
        assertEquals(mapOf("readme.txt" to 5L, "docs/a.txt" to 4L, "docs/sub/b.txt" to 2L), files)
    }

    // ------------------------------------------------------------------ MIDI

    /** Format 1: a tempo track and a music track with running status, a drum note and a program change. */
    private fun midi(withTempo: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        fun chunk(id: String, data: ByteArray) {
            out.write(id.toByteArray(Charsets.ISO_8859_1))
            out.write(byteArrayOf((data.size ushr 24).toByte(), (data.size ushr 16).toByte(), (data.size ushr 8).toByte(), data.size.toByte()))
            out.write(data)
        }
        chunk("MThd", byteArrayOf(0, 1, 0, 2, 0, 96))
        val tempo = if (withTempo) intArrayOf(0, 0xFF, 0x51, 3, 0x07, 0xA1, 0x20) else intArrayOf() // 500000 = 120 BPM
        chunk("MTrk", (tempo + intArrayOf(0, 0xFF, 0x2F, 0)).map { it.toByte() }.toByteArray())
        val music = intArrayOf(
            0, 0xC0, 5, // program change (one data byte)
            0, 0x90, 60, 100, // C4 on
            0, 64, 90, // running status: E4 on
            0, 0x99, 36, 110, // drum note on channel 10
            48, 0x80, 60, 0, // C4 off
            0, 0x90, 64, 0, // E4 off (velocity 0)
            0, 0xFF, 0x2F, 0,
        )
        chunk("MTrk", music.map { it.toByte() }.toByteArray())
        return out.toByteArray()
    }

    @Test fun midiInfoAndTranspose() {
        val m = midi()
        val info = MidiEdit.info(m)
        assertEquals(3, info.notes)
        assertEquals(2, info.tracks)
        assertEquals(120.0, info.bpm, 0.01)

        val up = MidiEdit.apply(m, MidiChange(transpose = 2, velocity = 2.0))
        assertEquals(m.size, up.size)
        val diff = m.indices.filter { m[it] != up[it] }.map { (m[it].toInt() and 0xFF) to (up[it].toInt() and 0xFF) }
        // 60->62, 100->127 (louder, capped), 64->66, 90->127, drums 110->127 but drum note 36 stays, offs move too.
        assertEquals(listOf(60 to 62, 100 to 127, 64 to 66, 90 to 127, 110 to 127, 60 to 62, 64 to 66), diff)
        assertEquals(3, MidiEdit.info(up).notes)
    }

    @Test fun midiTempo() {
        val faster = MidiEdit.apply(midi(), MidiChange(tempo = 2.0))
        assertEquals(240.0, MidiEdit.info(faster).bpm, 0.01)
        // A file without a tempo gets one added at the start.
        val noTempo = midi(withTempo = false)
        assertEquals(120.0, MidiEdit.info(noTempo).bpm, 0.01)
        val slower = MidiEdit.apply(noTempo, MidiChange(tempo = 0.5))
        assertEquals(noTempo.size + 7, slower.size)
        assertEquals(60.0, MidiEdit.info(slower).bpm, 0.01)
        assertEquals(3, MidiEdit.info(slower).notes)
    }

    @Test fun midiRejectsOtherFiles() {
        try {
            MidiEdit.info("not midi at all".toByteArray()); fail()
        } catch (e: Exception) { /* expected */ }
    }

    // ------------------------------------------------------------------ EPUB

    private val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="2.0">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:title>Old &amp; Gold</dc:title>
    <dc:language>en</dc:language>
  </metadata>
  <manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="c1"/></spine>
</package>"""

    private val chapter = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>T</title></head><body>
<h1>Chapter One</h1>
<p class="x">First &amp; best.</p>
<p>Has <em>bold</em> inside.</p>
<p> </p>
<p>Last one.</p>
</body></html>"""

    @Test fun epubMetadata() {
        val m = EpubEdit.metadata(opf)
        assertEquals(EpubMeta("Old & Gold", "", "en"), m)
        val new = EpubEdit.setMetadata(opf, m, EpubMeta("New <Title>", "דנה", "he"))
        assertEquals(EpubMeta("New <Title>", "דנה", "he"), EpubEdit.metadata(new))
        assertTrue(new.contains("<dc:title>New &lt;Title&gt;</dc:title>"))
        assertTrue(new.contains("<dc:creator>דנה</dc:creator>"))
        assertTrue(EpubEdit.wellFormed(new))
    }

    @Test fun epubTextBlocks() {
        val blocks = EpubEdit.textBlocks(chapter)
        assertEquals(listOf("Chapter One", "First & best.", "Last one."), blocks.map { it.text })
        val all = EpubEdit.textBlocks(chapter, includeBlank = true)
        assertEquals(4, all.size) // the one with <em> is not plain text
        val changed = EpubEdit.replaceBlocks(chapter, mapOf(1 to "Erste < zweite", 3 to "Fin"))
        assertEquals(listOf("Chapter One", "Erste < zweite", "Fin"), EpubEdit.textBlocks(changed).map { it.text })
        assertTrue(changed.contains("<p class=\"x\">Erste &lt; zweite</p>"))
        assertTrue(changed.contains("<p>Has <em>bold</em> inside.</p>"))
        assertTrue(EpubEdit.wellFormed(changed))
        assertFalse(EpubEdit.wellFormed(changed.replace("</h1>", "")))
    }

    @Test fun epubWriteKeepsMimetypeFirstAndReads() {
        val files = linkedMapOf(
            "META-INF/container.xml" to """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
            "mimetype" to "application/epub+zip".toByteArray(),
            "OEBPS/content.opf" to opf.toByteArray(),
            "OEBPS/c1.xhtml" to chapter.toByteArray(),
        )
        val bytes = EpubEdit.write(files)
        assertEquals("mimetype", String(bytes, 30, 8, Charsets.US_ASCII))
        val book = EpubBook.read(bytes)
        assertEquals("Old & Gold", book.title)
        assertEquals(1, book.chapters.size)
        assertEquals("OEBPS/content.opf", book.opfPath)
    }

    // ------------------------------------------------------------------ Access

    private fun accessDb(): File {
        val f = File.createTempFile("people", ".accdb").apply { delete(); deleteOnExit() }
        DatabaseBuilder.create(Database.FileFormat.V2010, f).use { db ->
            TableBuilder("People")
                .addColumn(ColumnBuilder("Id", DataType.LONG).setAutoNumber(true))
                .addColumn(ColumnBuilder("Name", DataType.TEXT).setLength(100))
                .addColumn(ColumnBuilder("Age", DataType.INT))
                .addColumn(ColumnBuilder("Member", DataType.BOOLEAN))
                .toTable(db)
                .apply {
                    addRow(null, "Noa", 30.toShort(), true)
                    addRow(null, "Ari", 41.toShort(), false)
                }
        }
        return f
    }

    @Test fun accessEditRows() {
        val f = accessDb()
        // A copy for trying the editor on a device (not used by the test).
        runCatching { f.copyTo(File("build/p7-people.accdb"), overwrite = true) }
        AccessSource(f, writable = true).use { s ->
            val info = s.editInfo("People")
            assertTrue(info.editable)
            assertFalse(info.columns.first { it.name == "Id" }.editable) // AutoNumber
            val rows = s.rows("People", 0, 10)
            assertEquals(listOf("Noa", "Ari"), rows.map { it.cells[1] })
            val noa = rows[0].id!!
            s.update("People", noa, "Name", "נועה")
            s.update("People", noa, "Age", "31")
            try { s.update("People", noa, "Age", "old"); fail() } catch (e: BadValueException) { assertEquals("number", e.kind) }
            s.update("People", noa, "Member", "לא")
            s.insert("People", mapOf("Name" to "Dan", "Age" to "", "Member" to "yes"))
            s.delete("People", s.rows("People", 0, 10)[1].id!!) // Ari
            val after = s.rows("People", 0, 10)
            assertEquals(listOf("נועה", "Dan"), after.map { it.cells[1] })
            assertEquals("31", after[0].cells[2])
            assertEquals("false", after[0].cells[3])
            assertTrue(2 in after[1].nulls) // Age left empty
        }
        assertTrue(checkAccess(f, listOf("People"), mapOf("People" to 2L)))
        assertFalse(checkAccess(f, listOf("People"), mapOf("People" to 3L)))
        assertNotNull(f)
    }
}
