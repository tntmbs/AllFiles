package com.allfiles.app.files.misc

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One event from an .ics file. Times are epoch milliseconds; [allDay] events use the local midnight. */
data class CalEvent(
    val title: String,
    val start: Long?,
    val end: Long?,
    val allDay: Boolean,
    val location: String? = null,
    val description: String? = null,
    val rrule: String? = null,
)

object ICalParser {
    fun parse(text: String, zone: ZoneId = ZoneId.systemDefault()): List<CalEvent> {
        val out = ArrayList<CalEvent>()
        var current: MutableList<ContentLine>? = null
        var depth = 0 // nested blocks inside an event (VALARM)
        for (raw in ContentLines.unfold(text)) {
            val line = ContentLines.parse(raw) ?: continue
            when {
                line.name == "BEGIN" && line.value.equals("VEVENT", true) -> { current = ArrayList(); depth = 0 }
                line.name == "BEGIN" && current != null -> depth++
                line.name == "END" && line.value.equals("VEVENT", true) -> {
                    current?.let { out.add(toEvent(it, zone)) }
                    current = null
                }
                line.name == "END" && current != null -> depth--
                current != null && depth == 0 -> current.add(line)
            }
        }
        return out.sortedBy { it.start ?: Long.MAX_VALUE }
    }

    internal fun toEvent(lines: List<ContentLine>, zone: ZoneId): CalEvent {
        fun get(name: String) = lines.firstOrNull { it.name == name }
        val start = get("DTSTART")
        val end = get("DTEND")
        val allDay = start?.let { it.params["VALUE"] == "DATE" || it.value.length == 8 } ?: false
        return CalEvent(
            title = get("SUMMARY")?.value?.let(ContentLines::unescape)?.takeIf { it.isNotBlank() } ?: "—",
            start = start?.let { time(it, zone) },
            end = end?.let { time(it, zone) },
            allDay = allDay,
            location = get("LOCATION")?.value?.let(ContentLines::unescape)?.takeIf { it.isNotBlank() },
            description = get("DESCRIPTION")?.value?.let(ContentLines::unescape)?.takeIf { it.isNotBlank() },
            rrule = get("RRULE")?.value,
        )
    }

    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    /** Reads "20250101", "20250101T090000", "20250101T090000Z" with an optional TZID parameter. */
    fun time(line: ContentLine, zone: ZoneId): Long? = runCatching {
        val v = line.value.trim()
        when {
            v.length == 8 -> LocalDate.parse(v, DATE).atStartOfDay(zone).toInstant().toEpochMilli()
            v.endsWith("Z") -> LocalDateTime.parse(v.dropLast(1), DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli()
            else -> {
                val z = line.params["TZID"]?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zone
                LocalDateTime.parse(v.take(15), DATE_TIME).atZone(z).toInstant().toEpochMilli()
            }
        }
    }.getOrNull()
}
