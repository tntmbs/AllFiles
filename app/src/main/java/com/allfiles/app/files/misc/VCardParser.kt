package com.allfiles.app.files.misc

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** One contact from a .vcf file. */
data class Contact(
    val name: String,
    val phones: List<Pair<String, String>> = emptyList(), // type to number
    val emails: List<String> = emptyList(),
    val organization: String? = null,
    val title: String? = null,
    val addresses: List<String> = emptyList(),
    val birthday: String? = null,
    val note: String? = null,
    val urls: List<String> = emptyList(),
)

/** A content line of a vCard / iCalendar file: NAME;PARAM=x:value (already unfolded). */
data class ContentLine(val name: String, val params: Map<String, String>, val value: String)

object ContentLines {
    /** Joins folded lines (a line starting with a space or tab continues the previous one). */
    fun unfold(text: String): List<String> {
        val out = ArrayList<String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && out.isNotEmpty()) {
                out[out.size - 1] = out.last() + raw.substring(1)
            } else if (out.isNotEmpty() && out.last().endsWith("=") && out.last().contains("QUOTED-PRINTABLE", ignoreCase = true)) {
                // vCard 2.1 quoted-printable soft line break.
                out[out.size - 1] = out.last().dropLast(1) + raw
            } else {
                out.add(raw)
            }
        }
        return out.filter { it.isNotBlank() }
    }

    fun parse(line: String): ContentLine? {
        // Find the ':' that ends the name/params part (params may be quoted).
        var inQuote = false
        var colon = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuote = !inQuote
            if (c == ':' && !inQuote) { colon = i; break }
        }
        if (colon <= 0) return null
        val head = line.substring(0, colon).split(';')
        val name = head[0].substringAfter('.').uppercase() // drop "item1." group prefixes
        val params = HashMap<String, String>()
        for (p in head.drop(1)) {
            val eq = p.indexOf('=')
            if (eq < 0) params["TYPE"] = listOfNotNull(params["TYPE"], p).joinToString(",") // vCard 2.1 bare types
            else params[p.substring(0, eq).uppercase()] = p.substring(eq + 1).trim('"')
        }
        var value = line.substring(colon + 1)
        if (params["ENCODING"].equals("QUOTED-PRINTABLE", ignoreCase = true)) {
            val cs = runCatching { Charset.forName(params["CHARSET"] ?: "UTF-8") }.getOrDefault(Charsets.UTF_8)
            value = decodeQuotedPrintable(value, cs)
        }
        return ContentLine(name, params, value)
    }

    fun decodeQuotedPrintable(s: String, charset: Charset): String {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '=' && i + 3 <= s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) { out.write(hex); i += 3; continue }
            }
            out.write(c.code and 0xFF)
            i++
        }
        return String(out.toByteArray(), charset)
    }

    /** Removes vCard/iCalendar escapes: \n, \, \; \\ */
    fun unescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}

object VCardParser {
    fun parse(text: String): List<Contact> {
        val out = ArrayList<Contact>()
        var lines: MutableList<ContentLine>? = null
        for (raw in ContentLines.unfold(text)) {
            val line = ContentLines.parse(raw) ?: continue
            when {
                line.name == "BEGIN" && line.value.equals("VCARD", true) -> lines = ArrayList()
                line.name == "END" && line.value.equals("VCARD", true) -> {
                    lines?.let { out.add(toContact(it)) }
                    lines = null
                }
                else -> lines?.add(line)
            }
        }
        return out
    }

    internal fun toContact(lines: List<ContentLine>): Contact {
        fun first(name: String) = lines.firstOrNull { it.name == name }?.value?.let(ContentLines::unescape)?.takeIf { it.isNotBlank() }
        val n = lines.firstOrNull { it.name == "N" }?.value?.split(';')?.map(ContentLines::unescape)
        val fromN = n?.let { listOf(it.getOrNull(3), it.getOrNull(1), it.getOrNull(2), it.getOrNull(0), it.getOrNull(4)) }
            ?.filterNotNull()?.filter { it.isNotBlank() }?.joinToString(" ")
        val name = first("FN") ?: fromN?.takeIf { it.isNotBlank() } ?: first("ORG") ?: "?"
        return Contact(
            name = name,
            phones = lines.filter { it.name == "TEL" }.map { (it.params["TYPE"] ?: "").lowercase() to ContentLines.unescape(it.value) },
            emails = lines.filter { it.name == "EMAIL" }.map { ContentLines.unescape(it.value) },
            organization = first("ORG")?.replace(';', ' ')?.trim(),
            title = first("TITLE"),
            addresses = lines.filter { it.name == "ADR" }.map { l ->
                l.value.split(';').map(ContentLines::unescape).filter { it.isNotBlank() }.joinToString(", ")
            }.filter { it.isNotBlank() },
            birthday = first("BDAY"),
            note = first("NOTE"),
            urls = lines.filter { it.name == "URL" }.map { ContentLines.unescape(it.value) },
        )
    }
}
