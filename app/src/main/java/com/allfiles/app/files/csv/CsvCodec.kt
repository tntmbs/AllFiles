package com.allfiles.app.files.csv

import com.allfiles.app.files.DecodedText
import com.allfiles.app.files.TextCodec

/** A parsed CSV/TSV table. [rows] includes the header row (row 0) when the file has one. */
data class CsvTable(
    val rows: List<List<String>>,
    val delimiter: Char,
    /** True when the original text ended with a line break (kept when saving). */
    val trailingNewline: Boolean,
) {
    val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0
}

/**
 * RFC 4180 CSV reader/writer (also TSV). Handles quoted fields, "" escapes, line breaks inside quotes,
 * and keeps the delimiter, encoding, BOM and line endings of the original when writing back.
 */
object CsvCodec {

    fun parse(text: String, delimiter: Char): CsvTable {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        field.append('"'); i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> if (field.isEmpty() && !fieldStarted) { inQuotes = true; fieldStarted = true } else field.append(c)
                    delimiter -> { row.add(field.toString()); field.setLength(0); fieldStarted = false }
                    '\n' -> {
                        row.add(field.toString()); field.setLength(0); fieldStarted = false
                        rows.add(row); row = ArrayList()
                    }
                    '\r' -> { /* line breaks are normalised to \n before parsing; ignore stray CR */ }
                    else -> { field.append(c); fieldStarted = true }
                }
            }
            i++
        }
        val trailingNewline = text.endsWith("\n")
        if (field.isNotEmpty() || row.isNotEmpty() || (fieldStarted)) {
            row.add(field.toString())
            rows.add(row)
        }
        return CsvTable(rows, delimiter, trailingNewline)
    }

    fun write(table: CsvTable): String {
        val sb = StringBuilder()
        table.rows.forEachIndexed { index, row ->
            row.forEachIndexed { col, value ->
                if (col > 0) sb.append(table.delimiter)
                sb.append(quoteIfNeeded(value, table.delimiter))
            }
            if (index < table.rows.size - 1 || table.trailingNewline) sb.append('\n')
        }
        return sb.toString()
    }

    private fun quoteIfNeeded(value: String, delimiter: Char): String {
        val needs = value.any { it == delimiter || it == '"' || it == '\n' || it == '\r' } ||
            value.startsWith(' ') || value.endsWith(' ')
        return if (needs) "\"" + value.replace("\"", "\"\"") + "\"" else value
    }

    /** Guesses the delimiter of a .csv file: comma, semicolon (European Excel) or tab. */
    fun guessDelimiter(text: String, extension: String): Char {
        if (extension == "tsv") return '\t'
        val firstLines = text.lineSequence().take(5).joinToString("\n")
        val candidates = listOf(',', ';', '\t')
        return candidates.maxByOrNull { d -> countOutsideQuotes(firstLines, d) }
            ?.takeIf { countOutsideQuotes(firstLines, it) > 0 } ?: ','
    }

    private fun countOutsideQuotes(text: String, d: Char): Int {
        var inQuotes = false
        var count = 0
        for (c in text) {
            if (c == '"') inQuotes = !inQuotes else if (c == d && !inQuotes) count++
        }
        return count
    }

    /** Reads bytes of a CSV/TSV file. */
    fun read(bytes: ByteArray, extension: String): Pair<CsvTable, DecodedText> {
        val decoded = TextCodec.decode(bytes)
        val delimiter = guessDelimiter(decoded.text, extension)
        return parse(decoded.text, delimiter) to decoded.copy(text = "")
    }

    /** Writes a table back to bytes using the original file's encoding, BOM and line endings. */
    fun toBytes(table: CsvTable, like: DecodedText): ByteArray = TextCodec.encode(write(table), like)
}
