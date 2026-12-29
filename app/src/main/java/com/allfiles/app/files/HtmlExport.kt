package com.allfiles.app.files

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * Turns file content into simple HTML, used for printing (through a WebView) and for the Markdown preview.
 * Every block gets dir="auto" so Hebrew paragraphs are right-to-left and English ones left-to-right.
 */
object HtmlExport {

    /** Without <?xml ... encoding="..."?>: the text is passed on as UTF-8, whatever the file's own encoding is. */
    fun withoutDeclaration(xml: String): String = xml.trimStart('\uFEFF', ' ', '\n', '\r', '\t').replaceFirst(Regex("^<\\?xml[^>]*\\?>"), "")

    /** A page that shows an SVG picture. As a picture its scripts never run and it can't load anything. */
    fun fromSvg(svg: String): String {
        val data = java.util.Base64.getEncoder().encodeToString(withoutDeclaration(svg).toByteArray(Charsets.UTF_8))
        return "<!DOCTYPE html><html><head><meta name=\"viewport\" content=\"width=device-width\"><style>html,body{margin:0;height:100%;background:#fff}" +
            "img{width:100%;height:100%;object-fit:contain}</style></head><body><img alt=\"\" src=\"data:image/svg+xml;base64,$data\"></body></html>"
    }


    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun page(title: String, body: String, extraCss: String = ""): String = """
        <!DOCTYPE html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>${escape(title)}</title>
        <style>
          body { font-family: sans-serif; font-size: 12pt; margin: 16px; color: #000; background: #fff; }
          pre, .code { font-family: monospace; font-size: 10pt; white-space: pre-wrap; word-wrap: break-word; }
          .line { white-space: pre-wrap; word-wrap: break-word; min-height: 1em; }
          table { border-collapse: collapse; }
          th, td { border: 1px solid #888; padding: 4px 6px; font-size: 10pt; vertical-align: top; }
          th { background: #eee; }
          img { max-width: 100%; }
          $extraCss
        </style></head><body>$body</body></html>
    """.trimIndent()

    /** Plain text or code: one block per line so each line gets its own direction. */
    fun fromText(title: String, text: String, monospace: Boolean): String {
        val cls = if (monospace) "line code" else "line"
        val body = buildString {
            for (line in text.split('\n')) {
                append("<div dir=\"auto\" class=\"").append(cls).append("\">")
                append(if (line.isEmpty()) "&nbsp;" else escape(line))
                append("</div>\n")
            }
        }
        return page(title, body)
    }

    fun fromTable(title: String, rows: List<List<String>>, firstRowIsHeader: Boolean = true): String {
        val body = buildString {
            append("<table>")
            rows.forEachIndexed { index, row ->
                append("<tr>")
                val tag = if (index == 0 && firstRowIsHeader) "th" else "td"
                for (cell in row) append('<').append(tag).append(" dir=\"auto\">").append(escape(cell)).append("</").append(tag).append('>')
                append("</tr>\n")
            }
            append("</table>")
        }
        return page(title, body)
    }

    private val markdownParser: Parser by lazy {
        Parser.builder().extensions(listOf(TablesExtension.create())).build()
    }
    private val markdownRenderer: HtmlRenderer by lazy {
        // escapeHtml: raw HTML inside Markdown is shown as text, never run.
        HtmlRenderer.builder().extensions(listOf(TablesExtension.create())).escapeHtml(true).build()
    }

    fun fromMarkdown(title: String, markdown: String, dark: Boolean = false): String {
        val html = markdownRenderer.render(markdownParser.parse(markdown))
        // Give every block element automatic direction.
        val withDir = html.replace(Regex("<(p|h[1-6]|li|blockquote|td|th)>"), "<$1 dir=\"auto\">")
        val darkCss = if (dark) "body { background: #121212; color: #e6e6e6; } th { background: #333; } a { color: #8ab4f8; } code, pre { background: #222; }" else
            "code, pre { background: #f3f3f3; }"
        return page(title, withDir, darkCss)
    }
}
