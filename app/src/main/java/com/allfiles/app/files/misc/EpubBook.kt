package com.allfiles.app.files.misc

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** A chapter of an e-book: its path inside the book and a label for the chapter list. */
data class EpubChapter(val path: String, val label: String, /** Its place among all entries of the reading order. */ val ref: Int = -1)

/**
 * An .epub book held in memory: its files, title and reading order. The reader shows chapters in a WebView
 * that loads every file (pictures, styles) from [files], never from the internet.
 */
class EpubBook(
    val title: String?,
    val chapters: List<EpubChapter>,
    /** Every file of the book, in the order they were in the .epub. */
    val files: Map<String, ByteArray>,
    /** Path of the package file (.opf) that holds the title, author and reading order. */
    val opfPath: String = "",
) {

    companion object {
        const val MAX_TOTAL = 150L * 1024 * 1024

        fun read(bytes: ByteArray): EpubBook {
            val files = LinkedHashMap<String, ByteArray>()
            var total = 0L
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL) throw IllegalArgumentException("book too large")
                        out.write(buf, 0, n)
                    }
                    files[e.name.trimStart('/')] = out.toByteArray()
                }
            }
            return of(files)
        }

        /** The book made of [files]. */
        fun of(files: Map<String, ByteArray>): EpubBook {
            val container = files["META-INF/container.xml"]?.let(::xml) ?: throw IllegalArgumentException("not an epub")
            val opfPath = byLocalName(container, "rootfile").firstOrNull()?.getAttribute("full-path")
                ?: throw IllegalArgumentException("no rootfile")
            val opf = files[opfPath]?.let(::xml) ?: throw IllegalArgumentException("no opf")
            val base = if ('/' in opfPath) opfPath.substringBeforeLast('/') + "/" else ""

            val manifest = HashMap<String, Pair<String, String>>() // id -> (path, media type)
            for (item in byLocalName(opf, "item")) {
                manifest[item.getAttribute("id")] = resolve(base, item.getAttribute("href")) to item.getAttribute("media-type")
            }
            val title = byLocalName(opf, "title").firstOrNull()?.textContent?.trim()

            // Chapter names from the old-style NCX table of contents, if there is one.
            val labels = HashMap<String, String>()
            manifest.values.firstOrNull { it.second == "application/x-dtbncx+xml" }?.first?.let { ncxPath ->
                val ncx = files[ncxPath]?.let(::xml) ?: return@let
                val ncxBase = if ('/' in ncxPath) ncxPath.substringBeforeLast('/') + "/" else ""
                for (point in byLocalName(ncx, "navPoint")) {
                    val label = byLocalName(point, "text").firstOrNull()?.textContent?.trim() ?: continue
                    val src = byLocalName(point, "content").firstOrNull()?.getAttribute("src") ?: continue
                    labels.putIfAbsent(resolve(ncxBase, src.substringBefore('#')), label)
                }
            }

            // Newer books have a page of links instead.
            if (labels.isEmpty()) byLocalName(opf, "item").firstOrNull { "nav" in it.getAttribute("properties").split(' ') }?.let { item ->
                val path = resolve(base, item.getAttribute("href"))
                val dir = if ('/' in path) path.substringBeforeLast('/') + "/" else ""
                val link = Regex("<a\\s[^>]*?href\\s*=\\s*[\"']([^\"']*)[\"'][^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
                for (m in link.findAll(files[path]?.toString(Charsets.UTF_8) ?: "")) {
                    val label = EpubEdit.decode(m.groupValues[2].replace(Regex("<[^>]*>"), "")).trim()
                    if (label.isNotEmpty()) labels.putIfAbsent(resolve(dir, EpubEdit.decode(m.groupValues[1]).substringBefore('#')), label)
                }
            }

            val chapters = byLocalName(opf, "itemref").mapIndexedNotNull { at, ref ->
                val (path, type) = manifest[ref.getAttribute("idref")] ?: return@mapIndexedNotNull null
                if (!type.contains("html")) return@mapIndexedNotNull null
                path to at
            }.mapIndexed { i, (path, at) -> EpubChapter(path, labels[path] ?: "${i + 1}", at) }
            return EpubBook(title, chapters, files, opfPath)
        }

        /** Resolves "../Text/ch1.xhtml" against "OEBPS/" and decodes %20 etc. */
        fun resolve(base: String, href: String): String {
            val raw = runCatching { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href)
            val parts = ArrayList<String>()
            for (p in (base + raw).split('/')) {
                when (p) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(p)
                }
            }
            return parts.joinToString("/")
        }

        private fun xml(bytes: ByteArray): Element {
            val f = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            }
            return f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement
        }

        private fun byLocalName(e: Element, name: String): List<Element> {
            val list = e.getElementsByTagNameNS("*", name)
            return (0 until list.length).map { list.item(it) as Element }
        }
    }
}
