package com.allfiles.app.files.misc

/**
 * Adds, moves and removes chapters of a book: the reading order in the .opf file and the tables of contents (the old .ncx
 * and the newer nav page) change together. As in [EpubEdit], only the needed bits of text are touched.
 */
object EpubChapters {

    // ------------------------------------------------------------ small text tools

    /** An element's place in the text: [start] .. [end], and its opening tag. */
    private class Node(val start: Int, val tag: String, val depth: Int) { var end = -1; var parent: Node? = null }

    /** The same text with its comments blanked out, so nothing is found inside them. */
    private fun mask(s: String): String = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL).replace(s) { " ".repeat(it.value.length) }

    /** All elements called [name], with or without a prefix, in order. */
    private fun elements(s: String, name: String): List<Node> {
        val out = ArrayList<Node>()
        val open = ArrayDeque<Node>()
        for (m in Regex("<(/?)(?:[\\w.-]+:)?$name(?=[\\s/>])[^>]*?(/?)>").findAll(mask(s))) {
            if (m.groupValues[1].isNotEmpty()) {
                open.removeLastOrNull()?.end = m.range.last + 1
                continue
            }
            val n = Node(m.range.first, s.substring(m.range), open.size).also { it.parent = open.lastOrNull() }
            out.add(n)
            if (m.groupValues[2].isNotEmpty()) n.end = m.range.last + 1 else open.addLast(n)
        }
        return out.filter { it.end > 0 }
    }

    private fun attrRegex(name: String) = Regex("(?<![\\w:.-])(?:[\\w.-]+:)?$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
    private fun attr(tag: String, name: String): String? = attrRegex(name).find(tag)?.let { EpubEdit.decode(it.groupValues[1].ifEmpty { it.groupValues[2] }) }

    private fun dir(path: String) = if ('/' in path) path.substringBeforeLast('/') + "/" else ""

    /** The link from the file [from] to the file [to]. */
    fun link(from: String, to: String): String {
        val a = dir(from).split('/').filter { it.isNotEmpty() }
        val b = to.split('/')
        var same = 0
        while (same < a.size && same < b.size - 1 && a[same] == b[same]) same++
        return (List(a.size - same) { ".." } + b.drop(same).map { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }).joinToString("/")
    }

    private fun target(file: String, href: String) = EpubBook.resolve(dir(file), href.substringBefore('#'))

    /** Puts the pieces at [nodes] into another order; the text between them stays where it is. */
    private fun permute(s: String, nodes: List<Node>, order: List<Int>): String {
        val sb = StringBuilder()
        var at = 0
        nodes.forEachIndexed { i, slot ->
            sb.append(s, at, slot.start)
            val n = nodes[order[i]]
            sb.append(s, n.start, n.end)
            at = slot.end
        }
        return sb.append(s, at, s.length).toString()
    }

    /** Takes a piece out, with the empty space before it. */
    private fun cut(s: String, n: Node): String {
        var from = n.start
        while (from > 0 && s[from - 1].isWhitespace()) from--
        return s.removeRange(from, n.end)
    }

    private fun insertAfter(s: String, n: Node, text: String): String {
        val line = s.lastIndexOf('\n', n.start - 1)
        val indent = if (line >= 0 && s.substring(line + 1, n.start).isBlank()) s.substring(line, n.start) else ""
        return s.replaceRange(n.end, n.end, indent + text)
    }

    // ------------------------------------------------------------ tables of contents

    private class Toc(val path: String, val text: String, val ncx: Boolean) {
        private val whole = !ncx
        val name = if (ncx) "navPoint" else "li"
        private val linkTag = if (ncx) "content" else "a"
        private val linkAttr = if (ncx) "src" else "href"

        /** The entries of the contents itself (a nav page may also hold other lists). */
        fun entries(): List<Node> {
            val all = elements(text, name)
            if (!whole) return all
            val nav = elements(text, "nav").let { l -> l.firstOrNull { attr(it.tag, "type")?.contains("toc") == true } ?: l.firstOrNull() } ?: return emptyList()
            return all.filter { it.start > nav.start && it.end <= nav.end }
        }

        fun everywhere() = elements(text, name)

        /** Where the entry's link is in the text. */
        fun link(n: Node): MatchResult? {
            val m = Regex("<(?:[\\w.-]+:)?$linkTag\\s[^>]*>").find(text, n.start)?.takeIf { it.range.last < n.end } ?: return null
            return attrRegex(linkAttr).find(text, m.range.first)?.takeIf { it.range.last <= m.range.last }
        }

        fun target(n: Node): String? = link(n)?.let { target(path, EpubEdit.decode(it.groupValues[1].ifEmpty { it.groupValues[2] })) }
        fun with(new: String) = Toc(path, new, ncx)
    }

    private fun tocs(files: Map<String, ByteArray>, opfPath: String): List<Toc> {
        val opf = files[opfPath]!!.toString(Charsets.UTF_8)
        return elements(opf, "item").mapNotNull { n ->
            val ncx = attr(n.tag, "media-type") == "application/x-dtbncx+xml"
            if (!ncx && attr(n.tag, "properties")?.split(' ')?.contains("nav") != true) return@mapNotNull null
            val path = target(opfPath, attr(n.tag, "href") ?: return@mapNotNull null)
            files[path]?.let { Toc(path, it.toString(Charsets.UTF_8), ncx) }
        }
    }

    /** An .ncx numbers its entries: counts them again, giving entries for the same place the same number. */
    private fun renumber(t: Toc): String {
        if (!t.ncx || elements(t.text, "pageTarget").isNotEmpty()) return t.text
        val numbers = HashMap<String, Int>()
        val sb = StringBuilder(t.text)
        val order = attrRegex("playOrder")
        for ((n, value) in t.entries().map { n -> n to numbers.getOrPut(t.link(n)?.value ?: "${n.start}") { numbers.size + 1 } }.reversed()) {
            val m = order.find(n.tag) ?: continue
            val g = m.groups[1] ?: m.groups[2] ?: continue
            sb.replace(n.start + g.range.first, n.start + g.range.last + 1, value.toString())
        }
        return sb.toString()
    }

    // ------------------------------------------------------------ the changes

    /** The spine's entries, or null when the text can't be matched with what the reader found. */
    private fun spine(opf: String, chapters: List<EpubChapter>): List<Node>? {
        val refs = elements(opf, "itemref")
        val items = elements(opf, "item").associate { attr(it.tag, "id") to attr(it.tag, "href") }
        return refs.takeIf { chapters.all { c -> c.ref in refs.indices && items[attr(refs[c.ref].tag, "idref")] != null } }
    }

    private fun MutableMap<String, ByteArray>.put(path: String, text: String) = put(path, text.toByteArray(Charsets.UTF_8))

    /** Chapter [from] gets the place [to]. Null when this book can't be changed safely. */
    fun move(book: EpubBook, from: Int, to: Int): EpubBook? {
        val ch = book.chapters
        if (from !in ch.indices || to !in ch.indices || from == to) return null
        val files = LinkedHashMap(book.files)
        val opf = files[book.opfPath]!!.toString(Charsets.UTF_8)
        val refs = spine(opf, ch) ?: return null
        val order = ch.indices.toMutableList().apply { add(to, removeAt(from)) }
        files.put(book.opfPath, permute(opf, ch.map { refs[it.ref] }, order))
        val paths = ch.map { it.path }
        val newPaths = order.map { paths[it] }
        for (t in tocs(files, book.opfPath)) {
            val entries = t.entries()
            val top = entries.filter { e -> e.depth == entries.minOf { it.depth } }
            val now = top.map { paths.indexOf(t.target(it)) }
            // Only a contents list that follows the reading order is moved along with it.
            if (now.any { it < 0 } || now != now.sorted()) continue
            val new = top.indices.sortedBy { newPaths.indexOf(paths[now[it]]) }
            if (new != top.indices.toList()) files.put(t.path, renumber(t.with(permute(t.text, top, new))))
        }
        return check(files, book, ch.size)
    }

    /** Adds a chapter with [title] and [paragraphs] after chapter [after]; it looks like the chapter before it. */
    fun add(book: EpubBook, after: Int, title: String, paragraphs: List<String>): EpubBook? {
        val before = book.chapters.getOrNull(after) ?: return null
        val files = LinkedHashMap(book.files)
        val opf = files[book.opfPath]!!.toString(Charsets.UTF_8)
        val refs = spine(opf, book.chapters) ?: return null
        var n = book.chapters.size + 1
        while (files.containsKey(dir(before.path) + "chapter-$n.xhtml") || opf.contains("\"added-chapter-$n\"")) n++
        val path = dir(before.path) + "chapter-$n.xhtml"
        val id = "added-chapter-$n"

        val ref = refs[before.ref]
        val prefix = Regex("^<((?:[\\w.-]+:)?)").find(ref.tag)!!.groupValues[1]
        var newOpf = insertAfter(opf, ref, "<${prefix}itemref idref=\"$id\"/>")
        val item = elements(newOpf, "item").firstOrNull { attr(it.tag, "id") == attr(ref.tag, "idref") } ?: return null
        newOpf = insertAfter(newOpf, item, "<${prefix}item id=\"$id\" href=\"${EpubEdit.encode(link(book.opfPath, path))}\" media-type=\"application/xhtml+xml\"/>")
        files.put(book.opfPath, newOpf)
        files.put(path, page(files[before.path]?.toString(Charsets.UTF_8) ?: "", title, paragraphs))

        for (t in tocs(files, book.opfPath)) {
            val entries = t.entries()
            // After the chapter before it, or the nearest earlier one the contents list has.
            val at = (after downTo 0).firstNotNullOfOrNull { i -> entries.firstOrNull { t.target(it) == book.chapters[i].path } } ?: continue
            val p = Regex("^<((?:[\\w.-]+:)?)").find(at.tag)!!.groupValues[1]
            val href = EpubEdit.encode(link(t.path, path))
            val order = if (attr(at.tag, "playOrder") != null) " playOrder=\"0\"" else ""
            val text = if (t.ncx) "<${p}navPoint id=\"$id\"$order><${p}navLabel><${p}text>${EpubEdit.encode(title)}</${p}text></${p}navLabel><${p}content src=\"$href\"/></${p}navPoint>"
            else "<${p}li><${p}a href=\"$href\">${EpubEdit.encode(title)}</${p}a></${p}li>"
            files.put(t.path, renumber(t.with(insertAfter(t.text, at, text))))
        }
        return check(files, book, book.chapters.size + 1)?.takeIf { it.chapters[after + 1].path == path }
    }

    /** Takes a chapter out of the book, with its file. The last one that is left can't be removed. */
    fun remove(book: EpubBook, index: Int): EpubBook? {
        val c = book.chapters.getOrNull(index) ?: return null
        if (book.chapters.size < 2) return null
        val files = LinkedHashMap(book.files)
        var opf = files[book.opfPath]!!.toString(Charsets.UTF_8)
        val ref = spine(opf, book.chapters)?.get(c.ref) ?: return null
        val contents = tocs(files, book.opfPath)
        opf = cut(opf, ref)
        // The page can be in the reading order twice; then only this place goes.
        if (book.chapters.none { it !== c && it.path == c.path }) {
            if (contents.any { it.path == c.path }) { files.put(book.opfPath, opf); return check(files, book, book.chapters.size - 1) } // the contents page stays in the book
            elements(opf, "reference").firstOrNull { attr(it.tag, "href")?.let { h -> target(book.opfPath, h) } == c.path }?.let { opf = cut(opf, it) }
            opf = opf.replace(Regex("\\s*<((?:[\\w.-]+:)?)guide\\s*>\\s*</\\1guide\\s*>"), "")
            val item = elements(opf, "item").firstOrNull { attr(it.tag, "href")?.let { h -> target(book.opfPath, h) } == c.path } ?: return null
            opf = cut(opf, item)
            files.remove(c.path)
            for (start in contents) {
                var t = start
                while (true) {
                    val nodes = t.everywhere()
                    val n = nodes.lastOrNull { t.target(it) == c.path } ?: break
                    val child = nodes.firstOrNull { it.parent === n && t.target(it).let { p -> p != null && p != c.path } }
                    t = if (child != null) {
                        // It has entries under it: it now leads to the first of them.
                        val old = t.link(n)!!
                        t.with(t.text.replaceRange(old.range, t.link(child)!!.value))
                    } else t.with(cut(t.text, n).replace(Regex("\\s*<((?:[\\w.-]+:)?)ol(\\s[^>]*)?>\\s*</\\1ol\\s*>"), ""))
                }
                if (t !== start) files.put(t.path, renumber(t))
            }
        }
        files.put(book.opfPath, opf)
        return check(files, book, book.chapters.size - 1)
    }

    /** Adds paragraphs at the end of a chapter. */
    fun addParagraphs(xhtml: String, paragraphs: List<String>): String? {
        val end = xhtml.lastIndexOf("</body", ignoreCase = true)
        if (end < 0) return null
        return xhtml.replaceRange(end, end, paragraphs.joinToString("") { "<p>${EpubEdit.encode(it)}</p>\n" })
    }

    private fun page(like: String, title: String, paragraphs: List<String>): String {
        val body = "\n<h1>${EpubEdit.encode(title)}</h1>\n" + paragraphs.joinToString("") { "<p>${EpubEdit.encode(it)}</p>\n" } + "</body>\n</html>\n"
        val open = Regex("<body[^>]*>", RegexOption.IGNORE_CASE).find(mask(like))
        if (open != null && !open.value.endsWith("/>")) {
            // The other chapter's beginning brings its styles, language and direction.
            val start = like.substring(0, open.range.first)
            val head = Regex("(?<=<title>).*?(?=</title>)", RegexOption.DOT_MATCHES_ALL).find(start)?.let { start.replaceRange(it.range, EpubEdit.encode(title)) } ?: start
            val page = head + open.value.replace(Regex("\\s(?:id|epub:type)\\s*=\\s*(\"[^\"]*\"|'[^']*')"), "") + body
            if (EpubEdit.wellFormed(page)) return page
        }
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\">\n<head><title>${EpubEdit.encode(title)}</title></head>\n<body>" + body
    }

    /** The changed book, read again; null when anything about it isn't as it should be. */
    private fun check(files: Map<String, ByteArray>, before: EpubBook, chapters: Int): EpubBook? {
        val new = runCatching { EpubBook.of(files) }.getOrNull() ?: return null
        val broken = files.any { (path, data) -> before.files[path].let { it != null && !it.contentEquals(data) && EpubEdit.wellFormed(it.toString(Charsets.UTF_8)) } && !EpubEdit.wellFormed(data.toString(Charsets.UTF_8)) }
        return new.takeIf { it.chapters.size == chapters && !broken }
    }
}
