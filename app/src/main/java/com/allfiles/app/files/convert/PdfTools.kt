package com.allfiles.app.files.convert

import com.allfiles.app.files.pdf.PdfProtectedException
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/** Merging, splitting and building PDF files. Works with files on disk, so big PDFs don't fill the memory. */
object PdfTools {

    private fun load(f: File): PDDocument = try {
        PDDocument.load(f, MemoryUsageSetting.setupTempFileOnly())
    } catch (e: InvalidPasswordException) {
        throw PdfProtectedException()
    }

    /** Number of pages. Throws [PdfProtectedException] when the file can't be changed. */
    fun pages(f: File): Int = load(f).use { if (it.isEncrypted) throw PdfProtectedException() else it.numberOfPages }

    /** Joins [files] in order. */
    fun merge(files: List<File>, out: OutputStream) {
        val open = ArrayList<PDDocument>()
        try {
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
                val util = PDFMergerUtility()
                for (f in files) {
                    val d = load(f).also { open.add(it) }
                    if (d.isEncrypted) throw PdfProtectedException()
                    util.appendDocument(target, d)
                }
                target.save(out)
            }
        } finally {
            // The pages are shared, so the sources may only be closed after saving.
            open.forEach { runCatching { it.close() } }
        }
    }

    /** A new PDF with only the pages in [ranges] (counted from 0), in that order. */
    fun extract(file: File, ranges: List<IntRange>, out: OutputStream) {
        load(file).use { src ->
            if (src.isEncrypted) throw PdfProtectedException()
            extract(src, ranges, out)
        }
    }

    fun extract(src: PDDocument, ranges: List<IntRange>, out: OutputStream) {
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { target ->
            for (r in ranges) for (i in r) {
                val from = src.getPage(i)
                val page = target.importPage(from)
                page.resources = from.resources
                page.cropBox = from.cropBox
                page.mediaBox = from.mediaBox
                page.rotation = from.rotation
            }
            target.save(out)
        }
    }

    /** One picture as a page. [jpeg] goes in as it is, without losing quality again. */
    class PagePicture(val jpeg: ByteArray, val width: Int, val height: Int)

    /**
     * Many pictures as one PDF, a page each. [fit]: the page gets the picture's shape (a scan); otherwise A4 with a
     * small margin, turned sideways for wide pictures. [next] is asked for one picture at a time, to save memory.
     */
    fun fromPictures(count: Int, fit: Boolean, out: OutputStream, next: (Int) -> PagePicture) {
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (i in 0 until count) {
                val p = next(i)
                val a4 = PDRectangle.A4
                val wide = p.width > p.height
                val box = when {
                    fit -> {
                        // As big as fits on A4, so it prints at a sensible size.
                        val k = minOf((if (wide) a4.height else a4.width) / p.width, (if (wide) a4.width else a4.height) / p.height)
                        PDRectangle(p.width * k, p.height * k)
                    }
                    wide -> PDRectangle(a4.height, a4.width)
                    else -> a4
                }
                val page = PDPage(box)
                doc.addPage(page)
                val image = com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory.createFromByteArray(doc, p.jpeg)
                draw(doc, page, image, if (fit) 0f else 24f)
            }
            doc.save(out)
        }
    }

    private fun draw(doc: PDDocument, page: PDPage, image: PDImageXObject, margin: Float) {
        val box = page.mediaBox
        val k = minOf((box.width - 2 * margin) / image.width, (box.height - 2 * margin) / image.height)
        val w = image.width * k
        val h = image.height * k
        PDPageContentStream(doc, page).use { it.drawImage(image, (box.width - w) / 2, (box.height - h) / 2, w, h) }
    }

    fun text(bytes: ByteArray): String = try {
        PDDocument.load(bytes).use { doc ->
            if (doc.isEncrypted) throw PdfProtectedException()
            com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
        }
    } catch (e: InvalidPasswordException) {
        throw PdfProtectedException()
    }

    fun toBytes(block: (OutputStream) -> Unit): ByteArray = ByteArrayOutputStream().also(block).toByteArray()
}
