package com.allfiles.app.files.office

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Reads OpenDocument files (.odt text, .ods spreadsheets, .odp presentations) from their content.xml.
 * View only. Uses the standard DOM parser, so it works the same on Android and in unit tests.
 */
object OdfReader {
    private const val TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    private const val TABLE = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
    private const val DRAW = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    private const val STYLE = "urn:oasis:names:tc:opendocument:xmlns:style:1.0"
    private const val FO = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"
    private const val PRES = "urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
    private const val XLINK = "http://www.w3.org/1999/xlink"

    private const val MAX_ENTRY = 50L * 1024 * 1024

    /** The zip entries we need: content.xml and pictures. */
    private class Package(val entries: Map<String, ByteArray>) {
        val content: Element
            get() {
                val xml = entries["content.xml"] ?: throw IllegalArgumentException("no content.xml")
                val f = DocumentBuilderFactory.newInstance().apply {
                    isNamespaceAware = true
                    runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                    isExpandEntityReferences = false
                }
                return f.newDocumentBuilder().parse(ByteArrayInputStream(xml)).documentElement
            }
    }

    private fun unzip(bytes: ByteArray): Package {
        val map = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                if (e.name == "content.xml" || e.name.startsWith("Pictures/")) {
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY) throw IllegalArgumentException("entry too large")
                        out.write(buf, 0, n)
                    }
                    map[e.name] = out.toByteArray()
                }
            }
        }
        return Package(map)
    }

    // ------------------------------------------------------------------------------------- styles

    private data class Fmt(val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false)

    private fun automaticStyles(root: Element): Map<String, Fmt> {
        val map = HashMap<String, Fmt>()
        for (st in elements(root, STYLE, "style")) {
            val name = st.getAttributeNS(STYLE, "name")
            val tp = children(st).firstOrNull { it.localName == "text-properties" } ?: continue
            val weight = tp.getAttributeNS(FO, "font-weight")
            val style = tp.getAttributeNS(FO, "font-style")
            val ul = tp.getAttributeNS(STYLE, "text-underline-style")
            map[name] = Fmt(bold = weight == "bold" || weight.toIntOrNull()?.let { it >= 600 } == true,
                italic = style == "italic" || style == "oblique",
                underline = ul.isNotEmpty() && ul != "none")
        }
        return map
    }

    // ------------------------------------------------------------------------------------- text

    fun readText(bytes: ByteArray): List<DocBlock> {
        val pkg = unzip(bytes)
        val root = pkg.content
        val styles = automaticStyles(root)
        val body = elements(root, "urn:oasis:names:tc:opendocument:xmlns:office:1.0", "text").firstOrNull() ?: return emptyList()
        val out = ArrayList<DocBlock>()
        blocks(body, pkg, styles, out, listLevel = -1)
        return out
    }

    private fun blocks(parent: Element, pkg: Package, styles: Map<String, Fmt>, out: MutableList<DocBlock>, listLevel: Int) {
        for (el in children(parent)) {
            when {
                el.namespaceURI == TEXT && el.localName == "h" -> {
                    val level = el.getAttributeNS(TEXT, "outline-level").toIntOrNull()?.coerceIn(1, 6) ?: 1
                    out.add(DocBlock.Para(RtfParser.mergeRuns(runs(el, styles, Fmt())), heading = level))
                    pictures(el, pkg, out)
                }
                el.namespaceURI == TEXT && el.localName == "p" -> {
                    out.add(DocBlock.Para(RtfParser.mergeRuns(runs(el, styles, styles[el.getAttributeNS(TEXT, "style-name")] ?: Fmt())),
                        listPrefix = if (listLevel >= 0) "•" else null, listLevel = listLevel.coerceAtLeast(0)))
                    pictures(el, pkg, out)
                }
                el.namespaceURI == TEXT && el.localName == "list" -> {
                    for (item in children(el)) blocks(item, pkg, styles, out, listLevel + 1)
                }
                el.namespaceURI == TEXT && el.localName == "section" -> blocks(el, pkg, styles, out, listLevel)
                el.namespaceURI == TABLE && el.localName == "table" -> out.add(DocBlock.Table(tableRows(el, 1000, 100)))
                else -> {}
            }
        }
    }

    private fun runs(el: Element, styles: Map<String, Fmt>, fmt: Fmt): List<DocRun> {
        val out = ArrayList<DocRun>()
        var node = el.firstChild
        while (node != null) {
            when (node.nodeType) {
                Node.TEXT_NODE -> out.add(DocRun(node.nodeValue, fmt.bold, fmt.italic, fmt.underline))
                Node.ELEMENT_NODE -> {
                    val child = node as Element
                    if (child.namespaceURI == TEXT) when (child.localName) {
                        "span", "a" -> out.addAll(runs(child, styles, styles[child.getAttributeNS(TEXT, "style-name")]?.let {
                            Fmt(it.bold || fmt.bold, it.italic || fmt.italic, it.underline || fmt.underline)
                        } ?: fmt))
                        "s" -> out.add(DocRun(" ".repeat(child.getAttributeNS(TEXT, "c").toIntOrNull()?.coerceIn(1, 100) ?: 1)))
                        "tab" -> out.add(DocRun("\t"))
                        "line-break" -> out.add(DocRun("\n"))
                        "note", "bookmark", "bookmark-start", "bookmark-end", "soft-page-break" -> {}
                        else -> out.add(DocRun(child.textContent ?: ""))
                    } else if (child.namespaceURI == DRAW) {
                        // Text inside drawn frames (text boxes): show it inline.
                        for (p in elements(child, TEXT, "p")) out.addAll(runs(p, styles, fmt))
                    }
                }
            }
            node = node.nextSibling
        }
        return out
    }

    private fun pictures(el: Element, pkg: Package, out: MutableList<DocBlock>) {
        for (img in elements(el, DRAW, "image")) {
            val href = img.getAttributeNS(XLINK, "href")
            pkg.entries[href]?.let { out.add(DocBlock.Picture(it, mimeFor(href))) }
        }
    }

    private fun mimeFor(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        else -> "image/png"
    }

    // ------------------------------------------------------------------------------------- spreadsheets

    fun readSheets(bytes: ByteArray, maxRows: Int = SheetIO.MAX_ROWS, maxColumns: Int = SheetIO.MAX_COLUMNS): List<SheetModel> {
        val root = unzip(bytes).content
        return elements(root, TABLE, "table").map { t ->
            val rows = tableRows(t, maxRows, maxColumns)
            // Trim trailing empty rows and columns (ODS files often repeat empty rows to the sheet's end).
            val trimmed = rows.map { r -> r.dropLastWhile { it.isEmpty() } }.dropLastWhile { it.isEmpty() }
            SheetModel(t.getAttributeNS(TABLE, "name"), trimmed, trimmed.maxOfOrNull { it.size } ?: 0)
        }
    }

    private fun tableRows(table: Element, maxRows: Int, maxCols: Int): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val rowElements = ArrayList<Element>()
        fun collect(e: Element) {
            for (c in children(e)) {
                if (c.namespaceURI != TABLE) continue
                when (c.localName) {
                    "table-row" -> rowElements.add(c)
                    "table-header-rows", "table-rows", "table-row-group" -> collect(c)
                }
            }
        }
        collect(table)
        for (row in rowElements) {
            if (rows.size >= maxRows) break
            val cells = ArrayList<String>()
            for (cell in children(row)) {
                if (cell.namespaceURI != TABLE || (cell.localName != "table-cell" && cell.localName != "covered-table-cell")) continue
                val repeat = cell.getAttributeNS(TABLE, "number-columns-repeated").toIntOrNull() ?: 1
                val text = elements(cell, TEXT, "p").joinToString("\n") { it.textContent ?: "" }
                repeat(minOf(repeat, maxCols - cells.size).coerceAtLeast(0)) { cells.add(text) }
                if (cells.size >= maxCols) break
            }
            val rowRepeat = row.getAttributeNS(TABLE, "number-rows-repeated").toIntOrNull() ?: 1
            val trimmedCells = cells.dropLastWhile { it.isEmpty() }
            // Huge repeated empty rows are padding: keep at most one.
            val times = if (trimmedCells.isEmpty()) minOf(rowRepeat, 1) else minOf(rowRepeat, maxRows - rows.size)
            repeat(times) { rows.add(cells) }
        }
        return rows
    }

    // ------------------------------------------------------------------------------------- presentations

    fun readSlides(bytes: ByteArray): List<SlideModel> {
        val pkg = unzip(bytes)
        val root = pkg.content
        return elements(root, DRAW, "page").mapIndexed { i, page ->
            val boxes = ArrayList<TextBoxModel>()
            val pictures = ArrayList<DocBlock.Picture>()
            val tables = ArrayList<List<List<String>>>()
            var title: String? = null
            for (frame in elements(page, DRAW, "frame")) {
                val cls = frame.getAttributeNS(PRES, "class")
                for (box in children(frame)) {
                    when {
                        box.namespaceURI == DRAW && box.localName == "text-box" -> {
                            val paragraphs = elements(box, TEXT, "p").map { it.textContent ?: "" }
                            if (paragraphs.all { it.isBlank() }) continue
                            val isTitle = cls == "title"
                            if (isTitle && title == null) title = paragraphs.joinToString(" ").trim()
                            boxes.add(TextBoxModel(paragraphs, isTitle = isTitle))
                        }
                        box.namespaceURI == DRAW && box.localName == "image" -> {
                            val href = box.getAttributeNS(XLINK, "href")
                            pkg.entries[href]?.let { pictures.add(DocBlock.Picture(it, mimeFor(href))) }
                        }
                        box.namespaceURI == TABLE && box.localName == "table" -> tables.add(tableRows(box, 200, 50))
                    }
                }
            }
            // Text in custom shapes (not in frames).
            for (shape in elements(page, DRAW, "custom-shape")) {
                val paragraphs = children(shape).filter { it.namespaceURI == TEXT && it.localName == "p" }.map { it.textContent ?: "" }
                if (paragraphs.any { it.isNotBlank() }) boxes.add(TextBoxModel(paragraphs))
            }
            SlideModel(i + 1, title, boxes, pictures, tables)
        }
    }

    // ------------------------------------------------------------------------------------- DOM helpers

    private fun children(e: Element): List<Element> {
        val out = ArrayList<Element>()
        var n = e.firstChild
        while (n != null) {
            if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element)
            n = n.nextSibling
        }
        return out
    }

    private fun elements(e: Element, ns: String, local: String): List<Element> {
        val list = e.getElementsByTagNameNS(ns, local)
        return (0 until list.length).map { list.item(it) as Element }
    }
}
