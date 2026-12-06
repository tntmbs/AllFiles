package com.allfiles.app.files

import com.allfiles.app.files.archive.ArchiveReader
import com.allfiles.app.files.image.Bmp
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.files.misc.ICalParser
import com.allfiles.app.files.misc.VCardParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MiscFormatsTest {

    @Test fun vcardFoldedAndQuotedPrintable() {
        val vcf = """
            BEGIN:VCARD
            VERSION:2.1
            N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:=D7=9B=D7=94=D7=9F;=D7=93=D7=A0=D7=94
            TEL;CELL:+972501234567
            TEL;WORK:03-1234567
            EMAIL:dana@example.com
            END:VCARD
            BEGIN:VCARD
            VERSION:3.0
            FN:John
              Smith
            ORG:Acme\, Inc.;Sales
            NOTE:Line1\nLine2
            END:VCARD
        """.trimIndent()
        val list = VCardParser.parse(vcf)
        assertEquals(2, list.size)
        assertEquals("דנה כהן", list[0].name)
        assertEquals(2, list[0].phones.size)
        assertEquals("cell", list[0].phones[0].first)
        assertEquals("John Smith", list[1].name)
        assertEquals("Acme, Inc. Sales", list[1].organization)
        assertEquals("Line1\nLine2", list[1].note)
    }

    @Test fun icalEvents() {
        val ics = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            SUMMARY:Meeting\, team
            DTSTART:20250105T090000Z
            DTEND:20250105T100000Z
            LOCATION:Room 1
            BEGIN:VALARM
            SUMMARY:alarm text
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            SUMMARY:Holiday
            DTSTART;VALUE=DATE:20250101
            DTEND;VALUE=DATE:20250102
            RRULE:FREQ=YEARLY
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val events = ICalParser.parse(ics, ZoneOffset.UTC)
        assertEquals(2, events.size)
        assertEquals("Holiday", events[0].title) // sorted by start
        assertTrue(events[0].allDay)
        assertEquals("FREQ=YEARLY", events[0].rrule)
        assertEquals("Meeting, team", events[1].title)
        assertEquals(1736067600000L, events[1].start)
        assertEquals(3_600_000L, events[1].end!! - events[1].start!!)
    }

    @Test fun epubSpineAndToc() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(name: String, text: String) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf"/></rootfiles></container>""")
            put("OEBPS/book.opf", """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>My Book</dc:title></metadata>
                <manifest><item id="c1" href="Text/one.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="Text/two%20b.xhtml" media-type="application/xhtml+xml"/>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            put("OEBPS/toc.ncx", """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint><navLabel><text>Start</text></navLabel><content src="Text/one.xhtml#a"/></navPoint></navMap></ncx>""")
            put("OEBPS/Text/one.xhtml", "<html><body>1</body></html>")
            put("OEBPS/Text/two b.xhtml", "<html><body>2</body></html>")
        }
        val book = EpubBook.read(out.toByteArray())
        assertEquals("My Book", book.title)
        assertEquals(listOf("OEBPS/Text/one.xhtml", "OEBPS/Text/two b.xhtml"), book.chapters.map { it.path })
        assertEquals("Start", book.chapters[0].label)
        assertEquals("OEBPS/Images/a.png", EpubBook.resolve("OEBPS/Text/", "../Images/a.png"))
    }

    @Test fun archivePathsAreMadeSafe() {
        assertEquals("a/b.txt", ArchiveReader.clean("../../a/./b.txt"))
        assertEquals("x/y", ArchiveReader.clean("/x\\y"))
        assertNull(ArchiveReader.clean("../.."))
    }

    @Test fun bmpHeader() {
        val out = ByteArrayOutputStream()
        Bmp.write(out, 3, 2, IntArray(6) { 0xFF112233.toInt() })
        val b = out.toByteArray()
        assertEquals('B'.code.toByte(), b[0])
        assertEquals(54 + 12 * 2, b.size) // rows padded to 12 bytes
        assertEquals(0x33.toByte(), b[54]) // blue first
    }
}
