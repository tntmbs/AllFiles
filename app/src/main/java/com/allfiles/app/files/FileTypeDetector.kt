package com.allfiles.app.files

import java.util.Locale

/**
 * Works out a file's type from its name, its MIME type and its first bytes ("magic numbers").
 * Pure Kotlin (no Android classes) so it is unit-tested.
 *
 * Order of trust:
 *  1. Strong magic numbers that contradict the extension win (a PNG renamed to .txt is still an image).
 *  2. Otherwise the extension (needed for text formats, which have no magic number).
 *  3. Otherwise the magic number, then the MIME type.
 *  4. Otherwise, if the bytes look like text, plain text; else UNKNOWN.
 */
object FileTypeDetector {

    /** How many leading bytes callers should read and pass in [header]. */
    const val HEADER_SIZE = 4096

    fun detect(fileName: String?, mimeType: String?, header: ByteArray): FileType {
        val name = (fileName ?: "").trim()
        val lowerName = name.lowercase(Locale.ROOT)
        val ext = extensionOf(lowerName)
        val mime = mimeType?.lowercase(Locale.ROOT)?.substringBefore(';')?.trim()
        val sniffed = sniff(header)

        // Files matched by their full name.
        if (lowerName == ".env.example" || lowerName.endsWith("/.env.example")) {
            return FileType(Kind.DATA, "env", CodeLang.PROPERTIES)
        }

        // Special case: .ts is TypeScript or MPEG transport stream video.
        if (ext == "ts" || ext == "mts" || ext == "m2ts") {
            return if (mime == "video/mp2t" || looksLikeMpegTs(header) || ext != "ts") {
                FileType(Kind.VIDEO, ext)
            } else {
                FileType(Kind.CODE, ext, CodeLang.TYPESCRIPT)
            }
        }

        val byExt = ext.takeIf { it.isNotEmpty() }?.let { byExtension(it) }

        // A text extension on content that really is text stays text (e.g. a .txt that starts with "MZ" or "BM").
        if (byExt != null && (byExt.kind.group == Group.TEXT || byExt.kind.group == Group.TABLE) && looksLikeText(header)) {
            return byExt
        }

        if (sniffed != null) {
            // A ZIP or OLE container needs the extension to say what is inside.
            if (sniffed.kind == Kind.ARCHIVE && sniffed.extension == "zip") {
                if (byExt != null && byExt.kind in ZIP_BASED) return byExt
                zipKindFromMime(mime)?.let { return it }
                return sniffed
            }
            if (sniffed.extension == "ole") {
                if (byExt != null && byExt.kind in OLE_BASED) return byExt
                oleKindFromMime(mime)?.let { return it }
                return FileType(Kind.UNKNOWN, ext)
            }
            if (sniffed.kind == Kind.IMAGE && sniffed.extension == "tiff") {
                return if (ext == "dng") FileType(Kind.IMAGE, "dng") else byExt ?: FileType(Kind.UNSUPPORTED, "tiff")
            }
            // The extension agrees with the bytes (same kind): keep the extension's more precise answer.
            if (byExt != null && byExt.kind == sniffed.kind) return byExt
            // Text-based formats sniffed from their first line (vCard, iCal, RTF) only win over text extensions.
            return sniffed
        }

        if (byExt != null) return byExt

        if (mime != null) byMime(mime)?.let { return it }

        return if (looksLikeText(header)) FileType(Kind.PLAIN_TEXT, ext) else FileType(Kind.UNKNOWN, ext)
    }

    fun extensionOf(lowerName: String): String {
        val base = lowerName.substringAfterLast('/')
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return ""
        return base.substring(dot + 1)
    }

    // ---------------------------------------------------------------- by extension

    private val CODE_EXT = mapOf(
        "java" to CodeLang.JAVA, "kt" to CodeLang.KOTLIN, "kts" to CodeLang.KOTLIN, "py" to CodeLang.PYTHON,
        "js" to CodeLang.JAVASCRIPT, "jsx" to CodeLang.JAVASCRIPT, "mjs" to CodeLang.JAVASCRIPT,
        "tsx" to CodeLang.TYPESCRIPT, "css" to CodeLang.CSS, "scss" to CodeLang.CSS,
        "c" to CodeLang.C, "h" to CodeLang.C, "cpp" to CodeLang.CPP, "hpp" to CodeLang.CPP, "cc" to CodeLang.CPP,
        "cs" to CodeLang.CSHARP, "go" to CodeLang.GO, "rs" to CodeLang.RUST, "php" to CodeLang.PHP,
        "rb" to CodeLang.RUBY, "swift" to CodeLang.SWIFT, "dart" to CodeLang.DART, "lua" to CodeLang.LUA,
        "sh" to CodeLang.SHELL, "bash" to CodeLang.SHELL, "bat" to CodeLang.BATCH, "cmd" to CodeLang.BATCH,
        "ps1" to CodeLang.POWERSHELL, "sql" to CodeLang.SQL, "r" to CodeLang.R,
    )

    private val DATA_EXT = mapOf(
        "json" to CodeLang.JSON, "xml" to CodeLang.XML, "yaml" to CodeLang.YAML, "yml" to CodeLang.YAML,
        "toml" to CodeLang.TOML, "ini" to CodeLang.INI, "cfg" to CodeLang.INI, "conf" to CodeLang.INI,
        "properties" to CodeLang.PROPERTIES, "gradle" to CodeLang.GRADLE,
    )

    private val SIMPLE_EXT: Map<String, Kind> = buildMap {
        listOf("txt", "log", "text").forEach { put(it, Kind.PLAIN_TEXT) }
        listOf("md", "markdown").forEach { put(it, Kind.MARKDOWN) }
        listOf("html", "htm").forEach { put(it, Kind.HTML) }
        put("csv", Kind.CSV); put("tsv", Kind.TSV)
        put("docx", Kind.DOCX); put("xlsx", Kind.XLSX); put("pptx", Kind.PPTX)
        put("xls", Kind.XLS); put("doc", Kind.DOC); put("ppt", Kind.PPT)
        put("odt", Kind.ODT); put("ods", Kind.ODS); put("odp", Kind.ODP); put("rtf", Kind.RTF)
        put("pdf", Kind.PDF)
        listOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "ico", "heic", "heif", "svg", "dng")
            .forEach { put(it, Kind.IMAGE) }
        listOf("mp4", "m4v", "mkv", "webm", "3gp", "mov", "flv").forEach { put(it, Kind.VIDEO) }
        listOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "amr").forEach { put(it, Kind.AUDIO) }
        listOf("mid", "midi").forEach { put(it, Kind.MIDI) }
        listOf("zip", "jar", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz").forEach { put(it, Kind.ARCHIVE) }
        listOf("mdb", "accdb").forEach { put(it, Kind.ACCESS_DB) }
        listOf("db", "sqlite", "sqlite3").forEach { put(it, Kind.SQLITE_DB) }
        put("epub", Kind.EPUB); put("vcf", Kind.VCARD); put("ics", Kind.ICALENDAR)
        listOf("ttf", "otf").forEach { put(it, Kind.FONT) }
        listOf("gdoc", "gsheet", "gslides", "gdraw", "gform").forEach { put(it, Kind.GOOGLE_SHORTCUT) }
        listOf(
            "pages", "numbers", "key", "psd", "ai", "dwg", "dxf", "pub", "vsd", "vsdx",
            "exe", "msi", "dmg", "apk", "xapk", "aab", "tif", "tiff",
        ).forEach { put(it, Kind.UNSUPPORTED) }
    }

    fun byExtension(ext: String): FileType? {
        CODE_EXT[ext]?.let { return FileType(Kind.CODE, ext, it) }
        DATA_EXT[ext]?.let { return FileType(Kind.DATA, ext, it) }
        val kind = SIMPLE_EXT[ext] ?: return null
        val lang = when (kind) {
            Kind.HTML -> CodeLang.HTML
            Kind.MARKDOWN -> CodeLang.MARKDOWN
            else -> CodeLang.NONE
        }
        return FileType(kind, ext, lang)
    }

    // ---------------------------------------------------------------- by MIME type

    private val ZIP_BASED = setOf(Kind.DOCX, Kind.XLSX, Kind.PPTX, Kind.ODT, Kind.ODS, Kind.ODP, Kind.EPUB, Kind.ARCHIVE)
    private val OLE_BASED = setOf(Kind.DOC, Kind.XLS, Kind.PPT, Kind.UNSUPPORTED)

    private fun zipKindFromMime(mime: String?): FileType? = when (mime) {
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> FileType(Kind.DOCX, "docx")
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> FileType(Kind.XLSX, "xlsx")
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> FileType(Kind.PPTX, "pptx")
        "application/vnd.oasis.opendocument.text" -> FileType(Kind.ODT, "odt")
        "application/vnd.oasis.opendocument.spreadsheet" -> FileType(Kind.ODS, "ods")
        "application/vnd.oasis.opendocument.presentation" -> FileType(Kind.ODP, "odp")
        "application/epub+zip" -> FileType(Kind.EPUB, "epub")
        "application/java-archive" -> FileType(Kind.ARCHIVE, "jar")
        else -> null
    }

    private fun oleKindFromMime(mime: String?): FileType? = when (mime) {
        "application/msword" -> FileType(Kind.DOC, "doc")
        "application/vnd.ms-excel" -> FileType(Kind.XLS, "xls")
        "application/vnd.ms-powerpoint" -> FileType(Kind.PPT, "ppt")
        else -> null
    }

    fun byMime(mime: String): FileType? {
        zipKindFromMime(mime)?.let { return it }
        oleKindFromMime(mime)?.let { return it }
        return when {
            mime == "text/markdown" || mime == "text/x-markdown" -> FileType(Kind.MARKDOWN, "md", CodeLang.MARKDOWN)
            mime == "text/html" -> FileType(Kind.HTML, "html", CodeLang.HTML)
            mime == "text/csv" || mime == "text/comma-separated-values" -> FileType(Kind.CSV, "csv")
            mime == "text/tab-separated-values" -> FileType(Kind.TSV, "tsv")
            mime == "text/x-vcard" || mime == "text/vcard" -> FileType(Kind.VCARD, "vcf")
            mime == "text/calendar" -> FileType(Kind.ICALENDAR, "ics")
            mime == "text/rtf" || mime == "application/rtf" -> FileType(Kind.RTF, "rtf")
            mime == "application/json" -> FileType(Kind.DATA, "json", CodeLang.JSON)
            mime == "application/xml" || mime == "text/xml" -> FileType(Kind.DATA, "xml", CodeLang.XML)
            mime == "application/pdf" -> FileType(Kind.PDF, "pdf")
            mime == "image/svg+xml" -> FileType(Kind.IMAGE, "svg")
            mime == "video/mp2t" -> FileType(Kind.VIDEO, "ts")
            mime == "audio/midi" || mime == "audio/x-midi" -> FileType(Kind.MIDI, "mid")
            mime == "application/zip" -> FileType(Kind.ARCHIVE, "zip")
            mime == "application/x-7z-compressed" -> FileType(Kind.ARCHIVE, "7z")
            mime == "application/vnd.rar" || mime == "application/x-rar-compressed" -> FileType(Kind.ARCHIVE, "rar")
            mime == "application/gzip" || mime == "application/x-gzip" -> FileType(Kind.ARCHIVE, "gz")
            mime == "application/x-tar" -> FileType(Kind.ARCHIVE, "tar")
            mime == "application/x-sqlite3" || mime == "application/vnd.sqlite3" -> FileType(Kind.SQLITE_DB, "db")
            mime == "application/x-msaccess" || mime == "application/vnd.ms-access" -> FileType(Kind.ACCESS_DB, "mdb")
            mime == "font/ttf" || mime == "font/otf" || mime == "application/x-font-ttf" -> FileType(Kind.FONT, "ttf")
            mime == "application/vnd.android.package-archive" -> FileType(Kind.UNSUPPORTED, "apk")
            mime.startsWith("image/") -> FileType(Kind.IMAGE, mime.substringAfter('/'))
            mime.startsWith("video/") -> FileType(Kind.VIDEO, "")
            mime.startsWith("audio/") -> FileType(Kind.AUDIO, "")
            mime.startsWith("text/") -> FileType(Kind.PLAIN_TEXT, "txt")
            else -> null
        }
    }

    // ---------------------------------------------------------------- magic numbers

    private fun ByteArray.startsWith(vararg bytes: Int, at: Int = 0): Boolean {
        if (size < at + bytes.size) return false
        for (i in bytes.indices) if ((this[at + i].toInt() and 0xFF) != bytes[i]) return false
        return true
    }

    private fun ByteArray.startsWithAscii(text: String, at: Int = 0): Boolean =
        startsWith(*text.map { it.code }.toIntArray(), at = at)

    private fun ByteArray.asciiAt(at: Int, len: Int): String =
        if (size < at + len) "" else String(this, at, len, Charsets.ISO_8859_1)

    /** Returns the type the bytes prove, or null when the bytes say nothing certain. */
    fun sniff(h: ByteArray): FileType? {
        if (h.isEmpty()) return null
        return when {
            h.startsWithAscii("%PDF") -> FileType(Kind.PDF, "pdf")
            h.startsWith(0x50, 0x4B, 0x03, 0x04) || h.startsWith(0x50, 0x4B, 0x05, 0x06) -> FileType(Kind.ARCHIVE, "zip")
            h.startsWith(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> FileType(Kind.UNKNOWN, "ole")
            h.startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> FileType(Kind.ARCHIVE, "7z")
            h.startsWithAscii("Rar!\u001A\u0007") -> FileType(Kind.ARCHIVE, "rar")
            h.startsWith(0x1F, 0x8B) -> FileType(Kind.ARCHIVE, "gz")
            h.startsWithAscii("BZh") && h.size > 3 && h[3] in '1'.code.toByte()..'9'.code.toByte() -> FileType(Kind.ARCHIVE, "bz2")
            h.startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> FileType(Kind.ARCHIVE, "xz")
            h.startsWithAscii("ustar", at = 257) -> FileType(Kind.ARCHIVE, "tar")
            h.startsWithAscii("SQLite format 3\u0000") -> FileType(Kind.SQLITE_DB, "sqlite")
            h.startsWithAscii("Standard Jet DB", at = 4) -> FileType(Kind.ACCESS_DB, "mdb")
            h.startsWithAscii("Standard ACE DB", at = 4) -> FileType(Kind.ACCESS_DB, "accdb")
            h.startsWith(0xFF, 0xD8, 0xFF) -> FileType(Kind.IMAGE, "jpg")
            h.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> FileType(Kind.IMAGE, "png")
            h.startsWithAscii("GIF87a") || h.startsWithAscii("GIF89a") -> FileType(Kind.IMAGE, "gif")
            h.startsWithAscii("RIFF") && h.startsWithAscii("WEBP", at = 8) -> FileType(Kind.IMAGE, "webp")
            h.startsWithAscii("RIFF") && h.startsWithAscii("WAVE", at = 8) -> FileType(Kind.AUDIO, "wav")
            h.startsWithAscii("BM") && h.size >= 14 && bmpHeaderValid(h) -> FileType(Kind.IMAGE, "bmp")
            h.startsWith(0x00, 0x00, 0x01, 0x00) && h.size >= 6 && h[4].toInt() != 0 -> FileType(Kind.IMAGE, "ico")
            h.startsWith(0x49, 0x49, 0x2A, 0x00) || h.startsWith(0x4D, 0x4D, 0x00, 0x2A) -> FileType(Kind.IMAGE, "tiff")
            h.startsWithAscii("ftyp", at = 4) -> isoMediaType(h.asciiAt(8, 4))
            h.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> FileType(Kind.VIDEO, "mkv")
            h.startsWithAscii("FLV\u0001") -> FileType(Kind.VIDEO, "flv")
            h.startsWithAscii("OggS") -> FileType(Kind.AUDIO, "ogg")
            h.startsWithAscii("fLaC") -> FileType(Kind.AUDIO, "flac")
            h.startsWithAscii("#!AMR") -> FileType(Kind.AUDIO, "amr")
            h.startsWithAscii("ID3") -> FileType(Kind.AUDIO, "mp3")
            h.startsWithAscii("MThd") -> FileType(Kind.MIDI, "mid")
            h.startsWithAscii("{\\rtf") -> FileType(Kind.RTF, "rtf")
            h.startsWithAscii("OTTO") -> FileType(Kind.FONT, "otf")
            h.startsWith(0x00, 0x01, 0x00, 0x00, 0x00) && h.size > 12 -> FileType(Kind.FONT, "ttf")
            h.startsWithAscii("8BPS") -> FileType(Kind.UNSUPPORTED, "psd")
            h.startsWithAscii("MZ") && h.size >= 64 -> FileType(Kind.UNSUPPORTED, "exe")
            looksLikeMpegTs(h) -> FileType(Kind.VIDEO, "ts")
            startsWithTextLine(h, "BEGIN:VCARD") -> FileType(Kind.VCARD, "vcf")
            startsWithTextLine(h, "BEGIN:VCALENDAR") -> FileType(Kind.ICALENDAR, "ics")
            else -> null
        }
    }

    private fun bmpHeaderValid(h: ByteArray): Boolean {
        // Bytes 6..9 are reserved and must be zero in a real BMP.
        return h[6].toInt() == 0 && h[7].toInt() == 0 && h[8].toInt() == 0 && h[9].toInt() == 0
    }

    private fun isoMediaType(brand: String): FileType = when (brand.trim().lowercase(Locale.ROOT)) {
        "heic", "heix", "hevc", "hevx", "heim", "heis" -> FileType(Kind.IMAGE, "heic")
        "mif1", "msf1", "avif" -> FileType(Kind.IMAGE, "heif")
        "m4a", "m4b", "m4p", "f4a" -> FileType(Kind.AUDIO, "m4a")
        "qt" -> FileType(Kind.VIDEO, "mov")
        "3gp4", "3gp5", "3gp6", "3gp7", "3gs7", "3ge6", "3ge7", "3gg6", "3g2a" -> FileType(Kind.VIDEO, "3gp")
        else -> FileType(Kind.VIDEO, "mp4")
    }

    private fun startsWithTextLine(h: ByteArray, prefix: String): Boolean {
        var start = 0
        // Skip a UTF-8 byte order mark and leading blank lines.
        if (h.startsWith(0xEF, 0xBB, 0xBF)) start = 3
        while (start < h.size && (h[start] == '\r'.code.toByte() || h[start] == '\n'.code.toByte() || h[start] == ' '.code.toByte())) start++
        val text = h.asciiAt(start, minOf(prefix.length, h.size - start))
        return text.equals(prefix, ignoreCase = true)
    }

    /** MPEG-TS: sync byte 0x47 repeating every 188 bytes. */
    fun looksLikeMpegTs(h: ByteArray): Boolean {
        if (h.size < 188 * 2 + 1) return false
        var packets = 0
        var pos = 0
        while (pos < h.size) {
            if (h[pos].toInt() and 0xFF != 0x47) return false
            packets++
            pos += 188
        }
        return packets >= 3 || (packets >= 2 && h.size < 188 * 3)
    }

    /**
     * True when the bytes look like text: no NUL bytes (unless UTF-16 with a BOM) and few control characters.
     */
    fun looksLikeText(h: ByteArray): Boolean {
        if (h.isEmpty()) return true
        if (h.startsWith(0xFF, 0xFE) || h.startsWith(0xFE, 0xFF)) return true
        var control = 0
        for (b in h) {
            val v = b.toInt() and 0xFF
            if (v == 0) return false
            if (v < 0x09 || (v in 0x0E..0x1F && v != 0x1B)) control++
        }
        return control * 100 / h.size < 5
    }
}
