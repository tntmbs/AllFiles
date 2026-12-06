package com.allfiles.app.files.office

import org.apache.poi.hwpf.HWPFDocument
import java.io.ByteArrayInputStream

/** Reads old Word .doc files (view only). */
object LegacyDocIO {

    fun read(bytes: ByteArray): List<DocBlock> = HWPFDocument(ByteArrayInputStream(bytes)).use { doc ->
        val out = ArrayList<DocBlock>()
        val range = doc.range
        val styles = doc.styleSheet
        var i = 0
        val count = range.numParagraphs()
        while (i < count) {
            val p = range.getParagraph(i)
            if (p.isInTable) {
                val table = runCatching { range.getTable(p) }.getOrNull()
                if (table != null) {
                    val rows = (0 until table.numRows()).map { r ->
                        val row = table.getRow(r)
                        (0 until row.numCells()).map { c -> clean(row.getCell(c).text()) }
                    }
                    out.add(DocBlock.Table(rows))
                    i += table.numParagraphs().coerceAtLeast(1)
                    continue
                }
            }
            val runs = (0 until p.numCharacterRuns()).map { j ->
                val r = p.getCharacterRun(j)
                DocRun(clean(r.text()), bold = r.isBold, italic = r.isItalic, underline = r.underlineCode != 0)
            }
            val styleName = runCatching { styles.getStyleDescription(p.styleIndex.toInt())?.name }.getOrNull() ?: ""
            val heading = Regex("(?i)heading\\s*(\\d)").find(styleName)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 6)
                ?: if (styleName.equals("Title", true)) 1 else 0
            out.add(DocBlock.Para(RtfParser.mergeRuns(runs), heading = heading, listPrefix = if (p.isInList) "•" else null))
            i++
        }
        runCatching {
            for (pic in doc.picturesTable.allPictures) out.add(DocBlock.Picture(pic.content, pic.mimeType))
        }
        // Drop trailing empty paragraphs.
        while ((out.lastOrNull() as? DocBlock.Para)?.text?.isBlank() == true) out.removeAt(out.size - 1)
        out
    }

    /** Removes Word's control characters (paragraph / cell marks, field codes, page breaks). */
    private fun clean(s: String): String {
        val sb = StringBuilder(s.length)
        var inFieldCode = 0
        for (ch in s) {
            when (ch) {
                '\u0013' -> inFieldCode++ // field begin: skip the field code...
                '\u0014' -> if (inFieldCode > 0) inFieldCode-- // ...until the separator, then show the result
                '\u0015' -> {}
                '\r', '\u0007', '\u000C' -> {}
                '\u000B' -> if (inFieldCode == 0) sb.append('\n')
                '\u0001', '\u0008' -> {}
                else -> if (inFieldCode == 0) sb.append(ch)
            }
        }
        return sb.toString()
    }
}
