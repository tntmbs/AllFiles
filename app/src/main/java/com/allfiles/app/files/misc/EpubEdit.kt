package com.allfiles.app.files.misc

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Title, author and language of a book, as stored in its .opf file. */
data class EpubMeta(val title: String, val author: String, val language: String)

/**
 * A paragraph or heading of a chapter whose content is plain text (no links, bold or pictures inside), so it can
 * be edited as text without touching the rest of the chapter. [start] / [end] are the content's offsets.
 */
data class TextBlock(val tag: String, val start: Int, val end: Int, val text: String)

/**
 * Small, careful changes to an .epub: the text inside the book's files is changed in place (with string
 * replacements, not by re-writing the XML), so everything else in each file stays exactly as it was.
 */
object EpubEdit {

    // ------------------------------------------------------------ metadata

    private fun metaRegex(name: String) =
        Regex("<((?:[A-Za-z][\\w.-]*:)?$name)(\\s[^>]*)?>(.*?)</\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    private fun metaEmpty(name: String) = Regex("<((?:[A-Za-z][\\w.-]*:)?$name)(\\s[^>]*)?/>", RegexOption.IGNORE_CASE)

    fun metadata(opf: String): EpubMeta = EpubMeta(
        title = metaRegex("title").find(opf)?.groupValues?.get(3)?.let(::decode)?.trim() ?: "",
        author = metaRegex("creator").find(opf)?.groupValues?.get(3)?.let(::decode)?.trim() ?: "",
        language = metaRegex("language").find(opf)?.groupValues?.get(3)?.let(::decode)?.trim() ?: "",
    )

    /** Puts the new values into the .opf; a value that isn't there yet is added to <metadata>. */
    fun setMetadata(opf: String, old: EpubMeta, new: EpubMeta): String {
        var s = opf
        fun set(name: String, before: String, value: String) {
            if (value == before) return
            val m = metaRegex(name).find(s)
            s = when {
                m != null -> s.replaceRange(m.groups[3]!!.range, encode(value))
                value.isBlank() -> s
                else -> {
                    val empty = metaEmpty(name).find(s)
                    if (empty != null) {
                        val tag = empty.groupValues[1]
                        s.replaceRange(empty.range, "<$tag${empty.groupValues[2]}>${encode(value)}</$tag>")
                    } else {
                        val close = Regex("</((?:[A-Za-z][\\w.-]*:)?metadata)\\s*>", RegexOption.IGNORE_CASE).find(s) ?: return
                        s.replaceRange(close.range.first, close.range.first, "<dc:$name>${encode(value)}</dc:$name>\n")
                    }
                }
            }
        }
        set("title", old.title, new.title)
        set("creator", old.author, new.author)
        set("language", old.language, new.language)
        return s
    }

    // ------------------------------------------------------------ chapter text

    private val BLOCK = Regex(
        "<(p|h[1-6]|li|blockquote|figcaption|td|th|dt|dd|div)(\\s[^>]*)?>([^<]*)</\\1\\s*>",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The chapter's paragraphs and headings that hold only text, in order. Blank ones are skipped unless
     * [includeBlank] (the editor keeps them so a paragraph the user empties keeps its place).
     */
    fun textBlocks(xhtml: String, includeBlank: Boolean = false): List<TextBlock> {
        val body = xhtml.indexOf("<body", ignoreCase = true).coerceAtLeast(0)
        return BLOCK.findAll(xhtml, body).mapNotNull { m ->
            val g = m.groups[3]!!
            val text = decode(g.value)
            if (text.isBlank() && !includeBlank) null else TextBlock(m.groupValues[1].lowercase(), g.range.first, g.range.last + 1, text)
        }.toList()
    }

    /** Replaces the text of the given blocks (index into [textBlocks] with includeBlank -> new text). */
    fun replaceBlocks(xhtml: String, changes: Map<Int, String>): String {
        if (changes.isEmpty()) return xhtml
        val blocks = textBlocks(xhtml, includeBlank = true)
        val sb = StringBuilder(xhtml)
        for ((i, text) in changes.entries.sortedByDescending { it.key }) {
            val b = blocks.getOrNull(i) ?: continue
            // Keep the spaces / line breaks the original had around the text.
            val raw = xhtml.substring(b.start, b.end)
            val lead = raw.takeWhile { it.isWhitespace() }
            val trail = raw.takeLastWhile { it.isWhitespace() }
            sb.replace(b.start, b.end, if (raw.isBlank()) encode(text.trim()) else lead + encode(text.trim()) + trail)
        }
        return sb.toString()
    }

    /** True when [s] is well-formed XML (books' chapters must be, or reading apps refuse them). */
    fun wellFormed(s: String): Boolean = runCatching {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val b = f.newDocumentBuilder()
        b.setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
        b.setErrorHandler(null)
        b.parse(ByteArrayInputStream(s.toByteArray(Charsets.UTF_8)))
        true
    }.getOrDefault(false)

    // ------------------------------------------------------------ saving

    /**
     * Builds the .epub: "mimetype" first and uncompressed (reading apps check this), then every other file in
     * its original order.
     */
    fun write(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val mime = files["mimetype"] ?: "application/epub+zip".toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mime.size.toLong()
                compressedSize = mime.size.toLong()
                crc = CRC32().also { it.update(mime) }.value
            })
            zip.write(mime)
            zip.closeEntry()
            for ((path, data) in files) {
                if (path == "mimetype") continue
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------ text <-> XML

    private val ENTITY = Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[A-Za-z]+);")
    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

    fun decode(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
            else -> NAMED[e] ?: m.value
        }
    }

    fun encode(s: String): String = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            ' ' -> append("&#160;")
            else -> append(c)
        }
    }
}
