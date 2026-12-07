package com.allfiles.app.files.misc

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * An editable .vcf (contacts) or .ics (events) file. The original text is kept line by line: contacts / events
 * that weren't touched are written back exactly as they were, and inside an edited one only the fields that
 * changed are rewritten. Everything we don't show (photos, custom X- fields, alarms, time zones...) stays.
 * Pure Kotlin, unit-tested.
 */
class CardDocument private constructor(
    val calendar: Boolean,
    /** The file as physical lines (line breaks already normalised to "\n"). */
    private val lines: List<String>,
    private val originals: List<Block>,
    private val zone: ZoneId,
    /** The file's own line break (CRLF or LF), kept on save. */
    private val newline: String,
) {
    /** One contact / event in the file: [start]..[end] are its BEGIN and END physical lines. */
    private class Block(val start: Int, val end: Int, val props: List<Prop>, val contact: Contact?, val event: CalEvent?)

    /** One property (unfolded) and the physical lines it took. [nested] is true inside e.g. a VALARM block. */
    private class Prop(val line: ContentLine, val from: Int, val to: Int, val nested: Boolean)

    /** An item as the editor sees it. [id] stays the same while editing. */
    class Item(val id: Int, val contact: Contact?, val event: CalEvent?)

    private val edits = HashMap<Int, Item>()   // id -> edited value (original ids)
    private val deleted = HashSet<Int>()
    private val added = ArrayList<Item>()
    private var nextId = originals.size

    /** The current items: originals (edited or not, not deleted) then new ones. */
    val items: List<Item>
        get() = originals.indices.filter { it !in deleted }.map { i ->
            edits[i] ?: Item(i, originals[i].contact, originals[i].event)
        } + added

    val changed: Boolean get() = edits.isNotEmpty() || deleted.isNotEmpty() || added.isNotEmpty()

    fun update(item: Item) {
        val a = added.indexOfFirst { it.id == item.id }
        if (a >= 0) { added[a] = item; return }
        if (item.id in originals.indices) edits[item.id] = item
    }

    fun add(contact: Contact?, event: CalEvent?): Item = Item(nextId++, contact, event).also { added.add(it) }

    fun delete(id: Int) {
        if (added.removeAll { it.id == id }) return
        if (id in originals.indices) { deleted.add(id); edits.remove(id) }
    }

    // ------------------------------------------------------------- writing

    fun write(): String {
        val out = ArrayList<String>(lines.size + 16)
        var pos = 0
        val newBlocks = added.flatMap { if (calendar) newEvent(it.event!!) else newContact(it.contact!!) }
        // New events go inside the last VCALENDAR (before its END); new contacts at the end of the file.
        val calendarEnd = if (calendar) lines.indexOfLast { it.trim().equals("END:VCALENDAR", true) } else -1

        for ((i, b) in originals.withIndex()) {
            copy(out, pos, b.start, calendarEnd, newBlocks)
            pos = b.end + 1
            if (i in deleted) continue
            val e = edits[i]
            if (e == null) { for (k in b.start..b.end) out.add(lines[k]); continue }
            out.addAll(rewrite(b, e))
        }
        copy(out, pos, lines.size, calendarEnd, newBlocks)
        if (newBlocks.isNotEmpty() && (!calendar || calendarEnd < 0)) {
            // Add after the last non-empty line, keeping the file's final line break.
            while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.size - 1)
            if (calendar) {
                out.addAll(listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//AllFiles//EN"))
                out.addAll(newBlocks)
                out.add("END:VCALENDAR")
            } else {
                out.addAll(newBlocks)
            }
            out.add("")
        }
        return out.joinToString(newline)
    }

    /** Copies original lines [from, to), putting new events right before END:VCALENDAR when it is in range. */
    private fun copy(out: MutableList<String>, from: Int, to: Int, calendarEnd: Int, newBlocks: List<String>) {
        for (k in from until to) {
            if (k == calendarEnd) out.addAll(newBlocks)
            out.add(lines[k])
        }
    }

    /** The edited block: unchanged properties keep their exact lines, changed fields are rewritten in place. */
    private fun rewrite(b: Block, e: Item): List<String> {
        val replacements: Map<String, List<String>> = if (calendar) eventChanges(b, e.event!!) else contactChanges(b, e.contact!!)
        val done = HashSet<String>()
        val out = ArrayList<String>()
        out.add(lines[b.start])
        for (p in b.props) {
            val field = if (p.nested) null else fieldOf(p.line.name)
            if (field != null && field in replacements) {
                if (done.add(field)) out.addAll(replacements.getValue(field))
                continue
            }
            for (k in p.from..p.to) out.add(lines[k])
        }
        for ((field, value) in replacements) if (field !in done) out.addAll(value)
        out.add(lines[b.end])
        return out
    }

    private fun fieldOf(name: String): String? = if (calendar) when (name) {
        "SUMMARY" -> "title"
        "DTSTART", "DTEND", "DURATION" -> "time"
        "LOCATION" -> "location"
        "DESCRIPTION" -> "description"
        else -> null
    } else when (name) {
        "FN", "N" -> "name"
        "TEL" -> "phones"
        "EMAIL" -> "emails"
        "ORG" -> "org"
        "TITLE" -> "title"
        "ADR" -> "addresses"
        "BDAY" -> "birthday"
        "NOTE" -> "note"
        "URL" -> "urls"
        else -> null
    }

    // ------------------------------------------------------------- contacts

    private fun versionOf(b: Block): String =
        b.props.firstOrNull { it.line.name == "VERSION" }?.line?.value?.trim() ?: "3.0"

    private fun contactChanges(b: Block, c: Contact): Map<String, List<String>> {
        val old = b.contact!!
        val v = versionOf(b)
        val m = LinkedHashMap<String, List<String>>()
        fun lines(vararg values: String) = values.flatMap { fold(it) }
        if (c.name != old.name) m["name"] = nameLines(c.name, v)
        if (c.phones != old.phones) m["phones"] = c.phones.filter { it.second.isNotBlank() }.flatMap { (type, number) -> lines(prop(telName(type, v), escape(number), v)) }
        if (c.emails != old.emails) m["emails"] = c.emails.filter { it.isNotBlank() }.flatMap { lines(prop("EMAIL", escape(it), v)) }
        if (c.organization != old.organization) m["org"] = c.organization?.takeIf { it.isNotBlank() }?.let { lines(prop("ORG", escape(it), v)) } ?: emptyList()
        if (c.title != old.title) m["title"] = c.title?.takeIf { it.isNotBlank() }?.let { lines(prop("TITLE", escape(it), v)) } ?: emptyList()
        if (c.addresses != old.addresses) m["addresses"] = c.addresses.filter { it.isNotBlank() }.flatMap { lines(prop("ADR", ";;" + escape(it) + ";;;;", v)) }
        if (c.birthday != old.birthday) m["birthday"] = c.birthday?.takeIf { it.isNotBlank() }?.let { lines(prop("BDAY", it.trim(), v)) } ?: emptyList()
        if (c.note != old.note) m["note"] = c.note?.takeIf { it.isNotBlank() }?.let { lines(prop("NOTE", escape(it), v)) } ?: emptyList()
        if (c.urls != old.urls) m["urls"] = c.urls.filter { it.isNotBlank() }.flatMap { lines(prop("URL", it.trim(), v)) }
        return m
    }

    private fun newContact(c: Contact): List<String> {
        val v = "3.0"
        val out = arrayListOf("BEGIN:VCARD", "VERSION:3.0")
        out.addAll(nameLines(c.name, v))
        c.organization?.takeIf { it.isNotBlank() }?.let { out.addAll(fold(prop("ORG", escape(it), v))) }
        c.title?.takeIf { it.isNotBlank() }?.let { out.addAll(fold(prop("TITLE", escape(it), v))) }
        c.phones.filter { it.second.isNotBlank() }.forEach { (t, n) -> out.addAll(fold(prop(telName(t, v), escape(n), v))) }
        c.emails.filter { it.isNotBlank() }.forEach { out.addAll(fold(prop("EMAIL", escape(it), v))) }
        c.addresses.filter { it.isNotBlank() }.forEach { out.addAll(fold(prop("ADR", ";;" + escape(it) + ";;;;", v))) }
        c.birthday?.takeIf { it.isNotBlank() }?.let { out.addAll(fold(prop("BDAY", it.trim(), v))) }
        c.urls.filter { it.isNotBlank() }.forEach { out.addAll(fold(prop("URL", it.trim(), v))) }
        c.note?.takeIf { it.isNotBlank() }?.let { out.addAll(fold(prop("NOTE", escape(it), v))) }
        out.add("END:VCARD")
        return out
    }

    /** FN plus a structured N: the last word as family name, the rest as given names. */
    private fun nameLines(name: String, v: String): List<String> {
        val n = name.trim()
        val words = n.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val family = if (words.size > 1) words.last() else n
        val given = if (words.size > 1) words.dropLast(1).joinToString(" ") else ""
        return fold(prop("FN", escape(n), v)) + fold(prop("N", escape(family) + ";" + escape(given) + ";;;", v))
    }

    private fun telName(type: String, v: String): String {
        val t = type.trim().split(',').firstOrNull()?.trim().orEmpty()
        if (t.isEmpty()) return "TEL"
        return when {
            v.startsWith("2") -> "TEL;" + t.uppercase()
            v.startsWith("4") -> "TEL;TYPE=" + t.lowercase()
            else -> "TEL;TYPE=" + t.uppercase()
        }
    }

    /** NAME:value; vCard 2.1 needs CHARSET=UTF-8 for non-ASCII text. */
    private fun prop(name: String, value: String, v: String): String {
        val charset = if (v.startsWith("2") && value.any { it.code > 127 }) ";CHARSET=UTF-8" else ""
        return "$name$charset:$value"
    }

    // ------------------------------------------------------------- events

    private enum class TimeStyle { UTC, ZONED, FLOATING }

    private fun eventChanges(b: Block, e: CalEvent): Map<String, List<String>> {
        val old = b.event!!
        val m = LinkedHashMap<String, List<String>>()
        if (e.title != old.title) m["title"] = fold("SUMMARY:" + escape(e.title))
        if (e.start != old.start || e.end != old.end || e.allDay != old.allDay) {
            val dt = b.props.firstOrNull { it.line.name == "DTSTART" }?.line
            val tz = dt?.params?.get("TZID")?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            val style = when {
                tz != null -> TimeStyle.ZONED
                dt != null && !dt.value.trim().endsWith("Z") && dt.value.trim().length > 8 -> TimeStyle.FLOATING
                else -> TimeStyle.UTC
            }
            m["time"] = timeLines(e, style, tz?.id)
        }
        if (e.location != old.location) m["location"] = listOfNotNull(e.location?.takeIf { it.isNotBlank() }).flatMap { fold("LOCATION:" + escape(it)) }
        if (e.description != old.description) m["description"] = listOfNotNull(e.description?.takeIf { it.isNotBlank() }).flatMap { fold("DESCRIPTION:" + escape(it)) }
        return m
    }

    private fun newEvent(e: CalEvent): List<String> {
        val out = arrayListOf(
            "BEGIN:VEVENT",
            "UID:" + UUID.randomUUID() + "@allfiles",
            "DTSTAMP:" + UTC.format(Instant.now().atZone(ZoneOffset.UTC)),
        )
        out.addAll(fold("SUMMARY:" + escape(e.title)))
        out.addAll(timeLines(e, TimeStyle.UTC, null))
        e.location?.takeIf { it.isNotBlank() }?.let { out.addAll(fold("LOCATION:" + escape(it))) }
        e.description?.takeIf { it.isNotBlank() }?.let { out.addAll(fold("DESCRIPTION:" + escape(it))) }
        e.rrule?.let { out.add("RRULE:$it") }
        out.add("END:VEVENT")
        return out
    }

    private fun timeLines(e: CalEvent, style: TimeStyle, tzid: String?): List<String> {
        val start = e.start ?: return emptyList()
        val end = (e.end ?: start).coerceAtLeast(start)
        if (e.allDay) {
            val d1 = Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
            var d2 = Instant.ofEpochMilli(end).atZone(zone).toLocalDate()
            if (!d2.isAfter(d1)) d2 = d1.plusDays(1) // DTEND of an all-day event is the day after
            return listOf("DTSTART;VALUE=DATE:" + DATE.format(d1), "DTEND;VALUE=DATE:" + DATE.format(d2))
        }
        fun f(ms: Long): String = when (style) {
            TimeStyle.UTC -> ":" + UTC.format(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC))
            TimeStyle.ZONED -> ";TZID=$tzid:" + LOCAL.format(Instant.ofEpochMilli(ms).atZone(ZoneId.of(tzid)))
            TimeStyle.FLOATING -> ":" + LOCAL.format(Instant.ofEpochMilli(ms).atZone(zone))
        }
        return listOf("DTSTART" + f(start), "DTEND" + f(end))
    }

    companion object {
        private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd")
        private val LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
        private val UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        fun parse(text: String, calendar: Boolean, zone: ZoneId = ZoneId.systemDefault()): CardDocument {
            val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            // Logical (unfolded) lines with their physical range.
            data class Logical(val text: String, val from: Int, val to: Int)
            val logical = ArrayList<Logical>()
            for ((i, raw) in lines.withIndex()) {
                val last = logical.lastOrNull()
                if ((raw.startsWith(" ") || raw.startsWith("\t")) && last != null && last.to == i - 1) {
                    logical[logical.size - 1] = Logical(last.text + raw.substring(1), last.from, i)
                } else if (last != null && last.to == i - 1 && last.text.endsWith("=") &&
                    last.text.contains("QUOTED-PRINTABLE", ignoreCase = true)
                ) {
                    logical[logical.size - 1] = Logical(last.text.dropLast(1) + raw, last.from, i)
                } else {
                    logical.add(Logical(raw, i, i))
                }
            }
            val type = if (calendar) "VEVENT" else "VCARD"
            val blocks = ArrayList<Block>()
            var startLine = -1
            var depth = 0
            var props = ArrayList<Prop>()
            for (l in logical) {
                if (l.text.isBlank()) continue
                val cl = ContentLines.parse(l.text) ?: continue
                val isBegin = cl.name == "BEGIN"
                val isEnd = cl.name == "END"
                when {
                    startLine < 0 && isBegin && cl.value.trim().equals(type, true) -> {
                        startLine = l.from; depth = 0; props = ArrayList()
                    }
                    startLine >= 0 && isEnd && depth == 0 && cl.value.trim().equals(type, true) -> {
                        val contentLines = props.filter { it.line.name != "BEGIN" && it.line.name != "END" }.map { it.line }
                        val nested = nestedOnlyTop(props)
                        val contact = if (calendar) null else VCardParser.toContact(contentLines)
                        val event = if (calendar) ICalParser.toEvent(nested, zone) else null
                        blocks.add(Block(startLine, l.to, props, contact, event))
                        startLine = -1
                    }
                    startLine >= 0 -> {
                        if (isBegin) depth++
                        props.add(Prop(cl, l.from, l.to, nested = depth > 0 || isEnd))
                        if (isEnd) depth--
                    }
                }
            }
            val newline = if (text.contains("\r\n")) "\r\n" else "\n"
            return CardDocument(calendar, lines, blocks, zone, newline)
        }

        /** Event fields come only from the event's own lines, not from nested VALARM blocks. */
        private fun nestedOnlyTop(props: List<Prop>): List<ContentLine> = props.filter { !it.nested }.map { it.line }

        /** Escapes a text value: backslash, comma, semicolon and line breaks. */
        fun escape(s: String): String = buildString {
            for (c in s) when (c) {
                '\\' -> append("\\\\")
                ',' -> append("\\,")
                ';' -> append("\\;")
                '\n' -> append("\\n")
                '\r' -> {}
                else -> append(c)
            }
        }

        /** Folds a line to at most 75 bytes (UTF-8) per physical line, as the standards ask. */
        fun fold(line: String): List<String> {
            val out = ArrayList<String>()
            val sb = StringBuilder()
            var bytes = 0
            var limit = 75
            var i = 0
            while (i < line.length) {
                val cp = line.codePointAt(i)
                val n = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if (bytes + n > limit) {
                    out.add(sb.toString())
                    sb.setLength(0)
                    sb.append(' ')
                    bytes = 1
                    limit = 75
                }
                sb.appendCodePoint(cp)
                bytes += n
                i += Character.charCount(cp)
            }
            out.add(sb.toString())
            return out
        }
    }
}
