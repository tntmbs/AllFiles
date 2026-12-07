package com.allfiles.app.files

import com.allfiles.app.files.misc.CalEvent
import com.allfiles.app.files.misc.CardDocument
import com.allfiles.app.files.misc.Contact
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class CardDocumentTest {
    private val crlf = "\r\n"

    private val vcf = listOf(
        "BEGIN:VCARD", "VERSION:3.0", "FN:Dana Levi", "N:Levi;Dana;;;", "TEL;TYPE=CELL:050-1111111",
        "PHOTO;ENCODING=b;TYPE=JPEG:AAAA", " BBBB", "X-CUSTOM:keep me", "END:VCARD",
        "BEGIN:VCARD", "VERSION:3.0", "FN:Avi Cohen", "TEL;TYPE=HOME:03-2222222", "EMAIL:avi@example.com", "END:VCARD", "",
    ).joinToString(crlf)

    @Test fun untouchedFileIsWrittenBackExactly() {
        assertEquals(vcf, CardDocument.parse(vcf, calendar = false).write())
    }

    @Test fun editOnlyChangesThatField() {
        val doc = CardDocument.parse(vcf, calendar = false)
        val avi = doc.items[1]
        doc.update(CardDocument.Item(avi.id, avi.contact!!.copy(emails = listOf("new@example.com")), null))
        val out = doc.write()
        assertFalse(out.replace(crlf, "").contains("\n")) // still CRLF everywhere, no mixed line breaks
        val firstCard = vcf.substring(0, vcf.indexOf("END:VCARD") + "END:VCARD".length + 2)
        assertTrue(out.startsWith(firstCard)) // photo and custom field kept byte for byte
        assertTrue(out.contains("TEL;TYPE=HOME:03-2222222"))
        assertTrue(out.contains("new@example.com"))
        assertFalse(out.contains("avi@example.com"))
        val again = CardDocument.parse(out, calendar = false).items
        assertEquals(listOf("Dana Levi", "Avi Cohen"), again.map { it.contact!!.name })
    }

    @Test fun addAndDeleteContacts() {
        val doc = CardDocument.parse(vcf, calendar = false)
        doc.delete(doc.items[0].id)
        doc.add(Contact(name = "נועה ברק", phones = listOf("CELL" to "052-3333333")), null)
        val out = doc.write()
        val items = CardDocument.parse(out, calendar = false).items
        assertEquals(listOf("Avi Cohen", "נועה ברק"), items.map { it.contact!!.name })
        assertEquals("052-3333333", items[1].contact!!.phones.single().second)
        assertFalse(out.contains("PHOTO"))
    }

    @Test fun longLinesAreFoldedAt75Bytes() {
        val doc = CardDocument.parse("", calendar = false)
        val note = "שלום עולם ".repeat(30).trim()
        doc.add(Contact(name = "X", note = note), null)
        val out = doc.write()
        for (l in out.split("\n")) assertTrue(l, l.toByteArray(Charsets.UTF_8).size <= 75)
        assertEquals(note, CardDocument.parse(out, calendar = false).items.single().contact!!.note)
    }

    private val ics = listOf(
        "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Test//EN",
        "BEGIN:VEVENT", "UID:1@test", "SUMMARY:Meeting", "DTSTART:20261201T080000Z", "DTEND:20261201T090000Z",
        "BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:Reminder", "TRIGGER:-PT15M", "END:VALARM", "END:VEVENT",
        "END:VCALENDAR", "",
    ).joinToString("\n")

    @Test fun editEventKeepsAlarmAndTimeStyle() {
        assertEquals(ics, CardDocument.parse(ics, calendar = true).write())
        val doc = CardDocument.parse(ics, calendar = true, zone = ZoneOffset.UTC)
        val e = doc.items.single().event!!
        val hour = 3_600_000L
        doc.update(CardDocument.Item(doc.items.single().id, null, e.copy(title = "פגישה", start = e.start!! + hour, end = e.end!! + hour)))
        val out = doc.write()
        assertTrue(out.contains("SUMMARY:פגישה"))
        assertTrue(out.contains("DTSTART:20261201T090000Z"))
        assertTrue(out.contains("DTEND:20261201T100000Z"))
        assertTrue(out.contains("DESCRIPTION:Reminder")) // the alarm's own field wasn't touched
        assertTrue(out.contains("UID:1@test"))
        assertFalse(out.contains("\r"))
    }

    @Test fun newEventGoesInsideTheCalendar() {
        val doc = CardDocument.parse(ics, calendar = true, zone = ZoneOffset.UTC)
        val start = Instant.parse("2026-12-24T00:00:00Z").toEpochMilli()
        doc.add(null, CalEvent("Holiday", start, start, allDay = true))
        val out = doc.write()
        assertTrue(out.indexOf("SUMMARY:Holiday") < out.lastIndexOf("END:VCALENDAR"))
        assertTrue(out.contains("DTSTART;VALUE=DATE:20261224"))
        assertTrue(out.contains("DTEND;VALUE=DATE:20261225"))
        assertTrue(out.contains("DTSTAMP:"))
        val events = CardDocument.parse(out, calendar = true, zone = ZoneOffset.UTC).items
        assertEquals(2, events.size)
        assertTrue(events[1].event!!.allDay)
    }
}
