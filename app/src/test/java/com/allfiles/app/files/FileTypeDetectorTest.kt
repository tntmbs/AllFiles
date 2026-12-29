package com.allfiles.app.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileTypeDetectorTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)
    private val textHeader = "hello world\nline two\n".toByteArray()

    private fun detect(name: String?, mime: String? = null, header: ByteArray = ByteArray(0)) =
        FileTypeDetector.detect(name, mime, header)

    @Test fun textAndCodeByExtension() {
        assertEquals(Kind.PLAIN_TEXT, detect("notes.txt", header = textHeader).kind)
        assertEquals(Kind.MARKDOWN, detect("README.md", header = textHeader).kind)
        assertEquals(CodeLang.KOTLIN, detect("Main.kt", header = textHeader).lang)
        assertEquals(CodeLang.PYTHON, detect("script.PY", header = textHeader).lang)
        assertEquals(Kind.DATA, detect("config.yaml", header = textHeader).kind)
        assertEquals(Kind.HTML, detect("index.htm", header = textHeader).kind)
        assertEquals(Kind.CSV, detect("data.csv", header = textHeader).kind)
        assertEquals(Kind.TSV, detect("data.tsv", header = textHeader).kind)
    }

    @Test fun envExampleMatchedByFullName() {
        val t = detect(".env.example", header = textHeader)
        assertEquals(Kind.DATA, t.kind)
        assertTrue(t.canEdit)
    }

    @Test fun typeScriptVersusMpegTs() {
        assertEquals(Kind.CODE, detect("app.ts", header = "const x = 1;\n".toByteArray()).kind)
        assertEquals(Kind.VIDEO, detect("app.ts", mime = "video/mp2t").kind)
        val ts = ByteArray(188 * 4).also { for (i in 0 until 4) it[i * 188] = 0x47 }
        assertEquals(Kind.VIDEO, detect("clip.ts", header = ts).kind)
        assertEquals(Kind.VIDEO, detect("noext", header = ts).kind)
    }

    @Test fun magicBeatsWrongExtension() {
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D)
        assertEquals(Kind.IMAGE, detect("photo.txt", header = png).kind)
        assertEquals(Kind.PDF, detect("file.bin", header = ascii("%PDF-1.7\n")).kind)
    }

    @Test fun textExtensionWithTextContentStaysText() {
        // A text file that happens to start with "MZ" or "BM" is still text.
        assertEquals(Kind.PLAIN_TEXT, detect("names.txt", header = ascii("MZ is my initials\n" + "x".repeat(80))).kind)
    }

    @Test fun zipContainersUseExtensionOrMime() {
        val zip = bytes(0x50, 0x4B, 0x03, 0x04, 0x14, 0)
        assertEquals(Kind.DOCX, detect("report.docx", header = zip).kind)
        assertEquals(Kind.XLSX, detect("sheet.xlsx", header = zip).kind)
        assertEquals(Kind.EPUB, detect("book.epub", header = zip).kind)
        assertEquals(Kind.ARCHIVE, detect("stuff.zip", header = zip).kind)
        assertEquals(Kind.ARCHIVE, detect("noext", header = zip).kind)
        assertEquals(
            Kind.PPTX,
            detect("noext", "application/vnd.openxmlformats-officedocument.presentationml.presentation", zip).kind,
        )
    }

    @Test fun oleContainers() {
        val ole = bytes(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)
        assertEquals(Kind.DOC, detect("old.doc", header = ole).kind)
        assertEquals(Kind.XLS, detect("old.xls", header = ole).kind)
        assertEquals(Kind.XLS, detect("noext", "application/vnd.ms-excel", ole).kind)
    }

    @Test fun archivesAndMedia() {
        assertEquals(Kind.ARCHIVE, detect("a.7z", header = bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)).kind)
        assertEquals(Kind.ARCHIVE, detect("a.rar", header = ascii("Rar!\u001A\u0007\u0001\u0000")).kind)
        assertEquals(Kind.ARCHIVE, detect("a.gz", header = bytes(0x1F, 0x8B, 8)).kind)
        assertEquals(Kind.SQLITE_DB, detect("x", header = ascii("SQLite format 3\u0000")).kind)
        assertEquals(Kind.AUDIO, detect("song", header = ascii("ID3\u0004\u0000")).kind)
        val mp4 = bytes(0, 0, 0, 0x20) + ascii("ftypisom")
        assertEquals(Kind.VIDEO, detect("movie", header = mp4).kind)
        val heic = bytes(0, 0, 0, 0x18) + ascii("ftypheic")
        assertEquals("heic", detect("IMG", header = heic).extension)
    }

    @Test fun imageEditOnlyForSomeFormats() {
        assertTrue(detect("a.jpg").canEdit)
        assertTrue(detect("a.png").canEdit)
        // GIF, ICO and DNG are edited as a JPG/PNG/WebP copy (animated pictures become still).
        assertTrue(detect("a.gif").canEdit)
        // SVG is edited as text.
        assertTrue(detect("a.svg").canEdit && detect("a.svg").canAiEdit && detect("a.svg").isSvg)
        assertFalse(detect("a.png").isSvg || detect("a.png").canAiEdit)
        assertTrue(detect("a.png").canPrint)
    }

    @Test fun svgPreviewIsAlwaysUtf8() {
        assertEquals("<svg>א</svg>", com.allfiles.app.files.HtmlExport.withoutDeclaration("\uFEFF<?xml version=\"1.0\" encoding=\"UTF-16\"?><svg>א</svg>"))
        assertEquals("<svg/>", com.allfiles.app.files.HtmlExport.withoutDeclaration("<svg/>"))
    }

    @Test fun capabilitiesFollowSpec() {
        assertTrue(detect("a.docx").canAiEdit)
        // .doc, ODT and RTF are edited as a new Word copy.
        assertTrue(detect("a.doc").canEdit)
        assertTrue(detect("a.rtf").canEdit)
        // .ppt and ODP are edited as a new PowerPoint copy.
        assertTrue(detect("a.ppt").canEdit)
        assertTrue(detect("a.odp").canEdit)
        assertFalse(detect("a.pdf").canAiEdit)
        assertTrue(detect("a.pdf").canEdit)
        assertFalse(detect("a.mp3").canPrint)
        assertTrue(detect("a.mp3").canEdit)
        assertFalse(detect("a.ogg").canEdit)
        assertFalse(detect("a.zip").canPrint)
    }

    @Test fun unsupportedAndUnknown() {
        assertEquals(Kind.GOOGLE_SHORTCUT, detect("doc.gdoc", header = ascii("{\"url\":1}")).kind)
        assertEquals(Kind.UNSUPPORTED, detect("setup.exe").kind)
        assertEquals(Kind.UNKNOWN, detect("blob.xyz", header = bytes(0, 1, 2, 3, 0, 0, 9, 200)).kind)
        assertEquals(Kind.PLAIN_TEXT, detect("noextension", header = textHeader).kind)
    }

    @Test fun hebrewFileNamesAndNoExtension() {
        assertEquals(Kind.CSV, detect("דוח שנתי.csv", header = "שם,גיל\n".toByteArray()).kind)
        assertEquals("", FileTypeDetector.extensionOf("קובץ"))
        assertEquals("", FileTypeDetector.extensionOf(".hidden"))
    }

    @Test fun emptyFile() {
        assertEquals(Kind.PLAIN_TEXT, detect("empty.txt").kind)
        assertEquals(Kind.PLAIN_TEXT, detect("empty").kind)
    }
}
