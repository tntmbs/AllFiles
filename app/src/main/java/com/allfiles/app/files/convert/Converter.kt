package com.allfiles.app.files.convert

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.Kind
import com.allfiles.app.files.TextCodec
import com.allfiles.app.files.csv.CsvCodec
import com.allfiles.app.files.csv.CsvTable
import com.allfiles.app.files.image.ImageFormat
import com.allfiles.app.files.image.ImageOps
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.LegacyDocIO
import com.allfiles.app.files.office.OdfReader
import com.allfiles.app.files.office.OfficeHtml
import com.allfiles.app.files.office.RtfParser
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SheetModel
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.SlidesIO
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a file can be turned into. */
enum class Target(val ext: String, val mime: String) {
    PDF("pdf", "application/pdf"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    CSV("csv", "text/csv"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
    TXT("txt", "text/plain"),
    MD("md", "text/markdown"),
    HTML("html", "text/html"),
    JPG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
}

/** The file has nothing that can go into the new format (for example a scanned PDF without any text). */
class NothingToConvertException : Exception()

/** A converted file: several pictures or tables come out together in one ZIP. */
class Converted(val bytes: ByteArray, val ext: String, val mime: String)

/** Turns files from one type into another, all on the phone. */
class Converter(private val app: Application) {

    companion object {
        const val MAX_BYTES = 80L * 1024 * 1024

        private val DOCUMENTS = setOf(Kind.DOCX, Kind.DOC, Kind.ODT, Kind.RTF, Kind.EPUB, Kind.HTML, Kind.MARKDOWN)
        private val TEXTS = setOf(Kind.PLAIN_TEXT, Kind.CODE, Kind.DATA)
        private val SHEETS = setOf(Kind.XLSX, Kind.XLS, Kind.ODS, Kind.CSV, Kind.TSV)
        private val SLIDES = setOf(Kind.PPTX, Kind.PPT, Kind.ODP)

        fun targets(kind: Kind, ext: String): List<Target> = when (kind) {
            in DOCUMENTS -> listOf(Target.PDF, Target.DOCX, Target.PPTX, Target.TXT, Target.MD, Target.HTML)
            in TEXTS -> listOf(Target.PDF, Target.DOCX, Target.TXT, Target.HTML)
            in SHEETS -> listOf(Target.PDF, Target.XLSX, Target.CSV, Target.DOCX, Target.HTML)
            in SLIDES -> listOf(Target.PDF, Target.PPTX, Target.DOCX, Target.TXT)
            Kind.PDF -> listOf(Target.JPG, Target.PNG, Target.DOCX, Target.TXT)
            Kind.IMAGE -> listOf(Target.PDF, Target.JPG, Target.PNG, Target.WEBP)
            else -> emptyList()
        }.filter { it.ext != ext.lowercase() && !(it == Target.JPG && ext.equals("jpeg", true)) && !(it == Target.HTML && kind == Kind.HTML) && !(it == Target.MD && kind == Kind.MARKDOWN) }
    }

    fun convert(kind: Kind, ext: String, title: String, bytes: ByteArray, target: Target): Converted = when (kind) {
        in DOCUMENTS, in TEXTS -> document(readDocument(kind, title, bytes), title, target)
        in SHEETS -> sheets(readSheets(kind, ext, title, bytes), title, target)
        in SLIDES -> slides(if (kind == Kind.ODP) OdfReader.readSlides(bytes) else SlidesIO.read(bytes, kind == Kind.PPTX), title, target)
        Kind.PDF -> pdf(bytes, title, target)
        Kind.IMAGE -> image(bytes, target)
        else -> throw NothingToConvertException()
    }

    private fun out(bytes: ByteArray, t: Target) = Converted(bytes, t.ext, t.mime)

    // ---------------------------------------------------------------- documents

    private fun readDocument(kind: Kind, title: String, bytes: ByteArray): List<DocBlock> = when (kind) {
        Kind.DOCX -> DocxIO.read(bytes)
        Kind.DOC -> LegacyDocIO.read(bytes)
        Kind.ODT -> OdfReader.readText(bytes)
        Kind.RTF -> RtfParser.parse(bytes.toString(Charsets.ISO_8859_1))
        Kind.EPUB -> EpubBook.read(bytes).let { book ->
            book.chapters.flatMap { ch ->
                val base = if ('/' in ch.path) ch.path.substringBeforeLast('/') + "/" else ""
                Blocks.fromHtml(book.files[ch.path]?.toString(Charsets.UTF_8) ?: "") { src ->
                    book.files[EpubBook.resolve(base, src)]?.let { DocBlock.Picture(it) }
                }
            }
        }
        Kind.HTML -> Blocks.fromHtml(TextCodec.decode(bytes).text)
        Kind.MARKDOWN -> Blocks.fromHtml(HtmlExport.fromMarkdown(title, TextCodec.decode(bytes).text))
        else -> Blocks.fromText(TextCodec.decode(bytes).text)
    }

    fun document(blocks: List<DocBlock>, title: String, target: Target): Converted = when (target) {
        Target.PDF -> out(PdfMaker().make(listOf(blocks)), target)
        Target.DOCX -> out(DocxIO.create(blocks), target)
        Target.PPTX -> out(SlidesIO.create(Blocks.toSlides(blocks, title)), target)
        Target.TXT -> out(Blocks.toText(blocks).toByteArray(), target)
        Target.MD -> out(Blocks.toMarkdown(blocks).toByteArray(), target)
        Target.HTML -> out(OfficeHtml.document(title, blocks).toByteArray(), target)
        else -> throw NothingToConvertException()
    }

    // ---------------------------------------------------------------- spreadsheets

    private fun readSheets(kind: Kind, ext: String, title: String, bytes: ByteArray): List<SheetModel> {
        // Whole sheets, not only the part the viewer shows: a conversion must not lose rows.
        val rows = 1_048_576
        val cols = 16_384
        return when (kind) {
            Kind.CSV, Kind.TSV -> CsvCodec.read(bytes, ext).first.let { listOf(SheetModel(title, it.rows, it.columnCount)) }
            Kind.ODS -> OdfReader.readSheets(bytes, rows, 1024)
            else -> SheetIO.open(bytes).use { wb ->
                (0 until wb.numberOfSheets).filter { !wb.isSheetHidden(it) && !wb.isSheetVeryHidden(it) }.map { SheetIO.snapshot(wb.getSheetAt(it), rows, cols) }
            }
        }
    }

    private fun sheets(all: List<SheetModel>, title: String, target: Target): Converted {
        val sheets = all.filter { s -> s.rows.any { r -> r.any { it.isNotBlank() } } }
        if (sheets.isEmpty()) throw NothingToConvertException()
        return when (target) {
            Target.XLSX -> out(SheetIO.fromModel(sheets), target)
            Target.CSV -> {
                // The byte order mark makes Excel read Hebrew correctly.
                val files = sheets.map { s -> s.name to ("﻿" + CsvCodec.write(CsvTable(Blocks.trim(s.rows), ',', true)).replace("\n", "\r\n")).toByteArray() }
                if (files.size == 1) out(files[0].second, target) else zip(files.map { it.first to it.second }, "csv")
            }
            Target.PDF -> {
                val wide = sheets.any { s -> s.columnCount > 6 }
                out(PdfMaker(landscape = wide).make(sheets.map { s -> (if (sheets.size > 1) listOf(Blocks.para(s.name, 2)) else emptyList()) + DocBlock.Table(Blocks.trim(s.rows)) }), target)
            }
            Target.DOCX -> out(DocxIO.create(Blocks.fromSheets(sheets)), target)
            Target.HTML -> out(OfficeHtml.document(title, Blocks.fromSheets(sheets)).toByteArray(), target)
            else -> throw NothingToConvertException()
        }
    }

    // ---------------------------------------------------------------- presentations

    private fun slides(slides: List<SlideModel>, title: String, target: Target): Converted = when (target) {
        Target.PDF -> out(PdfMaker(landscape = true, fontSize = 16f).make(slides.map { Blocks.fromSlides(listOf(it)) }), target)
        Target.PPTX -> out(SlidesIO.create(slides), target)
        else -> document(Blocks.fromSlides(slides), title, target)
    }

    // ---------------------------------------------------------------- PDF

    private fun pdf(bytes: ByteArray, title: String, target: Target): Converted {
        PDFBoxResourceLoader.init(app)
        if (target == Target.JPG || target == Target.PNG) return pdfPictures(bytes, title, target)
        val text = PdfTools.text(bytes)
        if (text.isBlank()) throw NothingToConvertException()
        return if (target == Target.TXT) out(text.toByteArray(), target) else document(Blocks.joinLines(text).map { Blocks.para(it) }, title, target)
    }

    private fun pdfPictures(bytes: ByteArray, title: String, target: Target): Converted {
        val temp = File(app.cacheDir, "convert-${System.nanoTime()}.pdf")
        try {
            temp.writeBytes(bytes)
            val format = if (target == Target.JPG) ImageFormat.JPG else ImageFormat.PNG
            PdfRenderer(ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                fun render(i: Int): ByteArray = r.openPage(i).use { p ->
                    // About 200 dots per inch, at most 3500 pixels a side.
                    val k = minOf(200f / 72f, 3500f / maxOf(p.width, p.height))
                    val b = Bitmap.createBitmap((p.width * k).toInt().coerceAtLeast(1), (p.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    b.eraseColor(android.graphics.Color.WHITE)
                    p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    ImageOps.encode(b, format).also { b.recycle() }
                }
                if (r.pageCount == 1) return out(render(0), target)
                val digits = r.pageCount.toString().length
                val buf = ByteArrayOutputStream()
                ZipOutputStream(buf).use { z ->
                    z.setLevel(0) // pictures are compressed already
                    for (i in 0 until r.pageCount) {
                        z.putNextEntry(ZipEntry("${safeName(title)} ${(i + 1).toString().padStart(digits, '0')}.${target.ext}"))
                        z.write(render(i))
                        z.closeEntry()
                    }
                }
                return Converted(buf.toByteArray(), "zip", "application/zip")
            }
        } catch (e: SecurityException) {
            throw com.allfiles.app.files.pdf.PdfProtectedException()
        } finally {
            temp.delete()
        }
    }

    // ---------------------------------------------------------------- pictures

    private fun image(bytes: ByteArray, target: Target): Converted {
        if (target == Target.PDF) {
            PDFBoxResourceLoader.init(app)
            return out(PdfTools.toBytes { o -> PdfTools.fromPictures(1, true, o) { pagePicture(bytes) } }, target)
        }
        val b = decodeImage(bytes, 8000)
        val format = when (target) { Target.JPG -> ImageFormat.JPG; Target.PNG -> ImageFormat.PNG; else -> ImageFormat.WEBP }
        return out(ImageOps.encode(b, format, 95).also { b.recycle() }, target)
    }

    /** A picture ready for a PDF page: upright, at most 3000 pixels a side. */
    fun pagePicture(bytes: ByteArray, maxSide: Int = 3000): PdfTools.PagePicture {
        val b = decodeImage(bytes, maxSide)
        return PdfTools.PagePicture(ImageOps.encode(b, ImageFormat.JPG, 90), b.width, b.height).also { b.recycle() }
    }

    /** ImageDecoder also turns the photo the way the camera held it. */
    private fun decodeImage(bytes: ByteArray, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = maxOf(info.size.width, info.size.height)
            val pixels = info.size.width.toLong() * info.size.height
            val k = minOf(1.0, maxSide.toDouble() / longest, kotlin.math.sqrt(30_000_000.0 / pixels))
            if (k < 1.0) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
        }

    private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().ifEmpty { "file" }

    private fun zip(files: List<Pair<String, ByteArray>>, ext: String): Converted {
        val buf = ByteArrayOutputStream()
        val used = HashSet<String>()
        ZipOutputStream(buf).use { z ->
            for ((name, data) in files) {
                val base = safeName(name)
                var n = base
                var k = 2
                while (!used.add(n.lowercase())) n = "$base ${k++}"
                z.putNextEntry(ZipEntry("$n.$ext"))
                z.write(data)
                z.closeEntry()
            }
        }
        return Converted(buf.toByteArray(), "zip", "application/zip")
    }
}
