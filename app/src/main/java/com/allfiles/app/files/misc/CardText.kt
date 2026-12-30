package com.allfiles.app.files.misc

import com.allfiles.app.ai.ParagraphMatch

/**
 * A .vcf / .ics file as the AI sees it: long lines the file broke up are joined, and pictures and sounds are only
 * named. [back] turns the AI's version into file text again; lines that didn't change come back exactly as they
 * were. Pure Kotlin, unit-tested.
 */
class CardText(text: String) {
    private val newline = if ("\r\n" in text) "\r\n" else "\n"

    /** Each line as shown, and as it is in the file. */
    private val shown = ArrayList<String>()
    private val raw = ArrayList<List<String>>()

    init {
        for (l in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val last = shown.lastOrNull()
            when {
                last != null && l.isNotEmpty() && (l[0] == ' ' || l[0] == '\t') -> join(last + l.substring(1), l)
                last != null && last.endsWith("=") && last.contains("QUOTED-PRINTABLE", ignoreCase = true) -> join(last.dropLast(1) + l, l)
                else -> { shown.add(l); raw.add(listOf(l)) }
            }
        }
        var n = 0
        for (i in shown.indices) {
            val s = shown[i]
            if (s.length > 200 && BINARY.containsMatchIn(s)) shown[i] = s.substringBefore(':') + ":" + "[data ${++n}: leave this line as it is]"
        }
    }

    private fun join(joined: String, line: String) {
        shown[shown.size - 1] = joined
        raw[raw.size - 1] = raw.last() + line
    }

    val text: String get() = shown.joinToString("\n")

    /** The file text for [new], a changed version of [text]. */
    fun back(new: String): String {
        val lines = new.replace("\r\n", "\n").split('\n')
        val from = ParagraphMatch.unchanged(shown, lines)
        val data = shown.indices.mapNotNull { i -> DATA.find(shown[i])?.let { it.value to raw[i] } }.toMap()
        return lines.flatMapIndexed { i, l ->
            from[i]?.let { raw[it] } ?: DATA.find(l)?.let { data[it.value] } ?: CardDocument.fold(l)
        }.joinToString(newline)
    }

    companion object {
        private val BINARY = Regex("^[^:]*(PHOTO|LOGO|SOUND|KEY|ATTACH)[^:]*:", RegexOption.IGNORE_CASE)
        private val DATA = Regex("\\[data \\d+: leave this line as it is]")

        /** True when every contact / event that starts also ends, and there is at least one. */
        fun wellFormed(text: String, calendar: Boolean): Boolean {
            val type = if (calendar) "VEVENT" else "VCARD"
            fun count(word: String) = Regex("(?im)^$word:$type\\s*$").findAll(text).count()
            val n = CardDocument.parse(text, calendar).items.size
            return n > 0 && count("BEGIN") == n && count("END") == n && (!calendar || (Regex("(?im)^BEGIN:VCALENDAR\\s*$").findAll(text).count() == Regex("(?im)^END:VCALENDAR\\s*$").findAll(text).count()))
        }
    }
}
