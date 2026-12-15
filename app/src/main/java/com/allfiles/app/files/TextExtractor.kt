package com.allfiles.app.files

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Pulls the readable text out of a file, for search inside files. Quick and forgiving: it reads the text parts of
 * Office / OpenDocument / EPUB files straight from their XML and never fails (an unreadable file gives null).
 * PDFs are read by [pdfText], supplied by the caller (it needs the PDF library to be set up first).
 */
object TextExtractor {
    /** Files bigger than this aren't read for their words (names are still searchable). */
    const val MAX_FILE_BYTES = 25L * 1024 * 1024

    /** At most this much text is kept per file. */
    const val MAX_CHARS = 300_000

    private val TEXT_KINDS = setOf(
        Kind.PLAIN_TEXT, Kind.MARKDOWN, Kind.HTML, Kind.CODE, Kind.DATA, Kind.CSV, Kind.TSV, Kind.VCARD, Kind.ICALENDAR,
    )

    /** Kinds whose words can be searched. */
    val SEARCHABLE: Set<Kind> = TEXT_KINDS + setOf(
        Kind.DOCX, Kind.XLSX, Kind.PPTX, Kind.ODT, Kind.ODS, Kind.ODP, Kind.EPUB, Kind.RTF, Kind.DOC, Kind.PDF,
    )

    fun canRead(kind: Kind) = kind in SEARCHABLE

    fun extract(kind: Kind, bytes: ByteArray, pdfText: ((ByteArray) -> String?)? = null): String? = try {
        val text = when (kind) {
            in TEXT_KINDS -> TextCodec.decode(bytes).text.let { if (kind == Kind.HTML) stripTags(it) else it }
            Kind.DOCX -> fromZip(bytes) { it == "word/document.xml" || it.startsWith("word/header") || it.startsWith("word/footer") || it == "word/footnotes.xml" }
            Kind.XLSX -> fromZip(bytes) { it == "xl/sharedStrings.xml" || (it.startsWith("xl/worksheets/") && it.endsWith(".xml")) }
            Kind.PPTX -> fromZip(bytes) { (it.startsWith("ppt/slides/") || it.startsWith("ppt/notesSlides/")) && it.endsWith(".xml") }
            Kind.ODT, Kind.ODS, Kind.ODP -> fromZip(bytes) { it == "content.xml" }
            Kind.EPUB -> fromZip(bytes) { it.endsWith(".xhtml") || it.endsWith(".html") || it.endsWith(".htm") }
            Kind.RTF -> rtfText(TextCodec.decode(bytes).text)
            Kind.DOC -> docText(bytes)
            Kind.PDF -> pdfText?.invoke(bytes)
            else -> null
        }
        text?.let { tidy(it) }?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    private fun fromZip(bytes: ByteArray, wanted: (String) -> Boolean): String {
        val out = StringBuilder()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory && wanted(e.name)) {
                    out.append(xmlText(readLimited(zip, 30L * 1024 * 1024).toString(Charsets.UTF_8))).append('\n')
                    if (out.length > MAX_CHARS) break
                }
            }
        }
        return out.toString()
    }

    private fun readLimited(input: InputStream, limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private val BREAK_TAGS = Regex("</(w:p|a:p|text:p|text:h|p|h[1-6]|li|tr|div|si|row|br)>|<(br|w:br|text:line-break)\\s*/?>", RegexOption.IGNORE_CASE)
    private val CELL_TAGS = Regex("</(w:tc|c|td|th|table:table-cell)>|<(w:tab|text:tab)\\s*/>", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]*>")
    private val SCRIPT = Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** The text of an XML / HTML document, with line breaks where paragraphs end. */
    fun xmlText(xml: String): String {
        var s = SCRIPT.replace(xml, " ")
        s = BREAK_TAGS.replace(s, "\n")
        s = CELL_TAGS.replace(s, " ")
        s = TAG.replace(s, "")
        return decodeEntities(s)
    }

    fun stripTags(html: String) = xmlText(html)

    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

    private fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        when (val v = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> runCatching {
                val code = if (v.startsWith("#x")) v.substring(2).toInt(16) else v.substring(1).toInt()
                String(Character.toChars(code))
            }.getOrDefault(" ")
        }
    }

    /** Rough RTF to text: drops control words and groups like fonts and pictures. */
    fun rtfText(rtf: String): String {
        var s = Regex("\\{\\\\(\\*|fonttbl|colortbl|stylesheet|info|pict)[^{}]*(\\{[^{}]*\\}[^{}]*)*\\}").replace(rtf, " ")
        s = Regex("\\\\'([0-9a-fA-F]{2})").replace(s) { m -> m.groupValues[1].toInt(16).toChar().toString() }
        s = Regex("\\\\u(-?\\d+)\\??").replace(s) { m -> val c = m.groupValues[1].toInt(); (if (c < 0) c + 65536 else c).toChar().toString() }
        s = Regex("\\\\(par|line)\\b").replace(s, "\n")
        s = Regex("\\\\[a-zA-Z]+-?\\d* ?").replace(s, "")
        return s.replace("{", "").replace("}", "")
    }

    private fun docText(bytes: ByteArray): String? =
        org.apache.poi.hwpf.extractor.WordExtractor(ByteArrayInputStream(bytes)).use { it.text }

    private val SPACES = Regex("[ \\t\\u00A0]+")
    private val BLANK_LINES = Regex("\\n\\s*\\n+")

    private fun tidy(s: String): String {
        val t = BLANK_LINES.replace(SPACES.replace(s, " "), "\n").trim()
        return if (t.length > MAX_CHARS) t.substring(0, MAX_CHARS) else t
    }

    // ---------------------------------------------------------------- search helpers (Hebrew aware)

    private val NIKUD = Regex("[\\u0591-\\u05C7]")

    /** Removes Hebrew vowel points and cantillation marks, so words match with or without them. */
    fun normalize(s: String): String = NIKUD.replace(s, "")

    private const val HEB_PREFIXES = "הובלמשכ"
    private val WORD = Regex("[\\p{L}\\p{N}]+")

    /**
     * Extra word forms for Hebrew words with one-letter prefixes: "ובבית" → "בבית בית". Kept in a second column
     * so a search for "בית" also finds the prefixed forms.
     */
    fun hebrewVariants(text: String): String {
        val out = LinkedHashSet<String>()
        for (m in WORD.findAll(text)) {
            var w = m.value
            var steps = 0
            while (w.length > 3 && w[0] in HEB_PREFIXES && steps < 3) {
                w = w.substring(1)
                steps++
                out.add(w)
            }
            if (out.size > 50_000) break
        }
        return out.joinToString(" ")
    }

    /**
     * Turns what the user typed into an FTS MATCH expression: every word must appear (word start matches, so
     * "photo" finds "photosynthesis"); text in "quotes" is a phrase. Returns null when nothing searchable is left.
     */
    fun matchQuery(input: String): String? {
        val q = normalize(input).trim()
        if (q.isEmpty()) return null
        val parts = mutableListOf<String>()
        Regex("\"([^\"]+)\"|(\\S+)").findAll(q).forEach { m ->
            val phrase = m.groupValues[1]
            if (phrase.isNotBlank()) {
                val words = WORD.findAll(phrase).map { it.value.lowercase() }.toList()
                if (words.isNotEmpty()) parts.add("\"" + words.joinToString(" ") + "\"")
            } else {
                WORD.findAll(m.groupValues[2]).forEach { parts.add(it.value.lowercase() + "*") }
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }
}
