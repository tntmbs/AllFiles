package com.allfiles.app.files

import com.allfiles.app.data.VaultCrypto
import com.allfiles.app.ui.home.BulkRename
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

class OrganizeTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------ search helpers

    @Test fun matchQueryWordsAndPhrases() {
        assertEquals("photo* cell*", TextExtractor.matchQuery("Photo  cell"))
        assertEquals("\"red blood\" cell*", TextExtractor.matchQuery("\"red blood\" cell"))
        assertNull(TextExtractor.matchQuery("   "))
        assertNull(TextExtractor.matchQuery("*** --"))
        // Symbols that mean something to FTS are dropped, and words are lower-cased so OR/NOT aren't operators.
        assertEquals("a* or* b*", TextExtractor.matchQuery("a OR-b"))
    }

    @Test fun matchQueryStripsNiqqud() {
        assertEquals("שלום*", TextExtractor.matchQuery("שָׁלוֹם"))
    }

    @Test fun hebrewPrefixVariants() {
        val v = TextExtractor.hebrewVariants("ובבית הספר").split(' ').toSet()
        assertTrue("בבית" in v)
        assertTrue("בית" in v)
        assertTrue("ספר" in v)
        // Short words are left alone ("של" is not "ל").
        assertFalse("ל" in TextExtractor.hebrewVariants("של"))
    }

    @Test fun extractsDocxText() {
        val docx = zip(
            "word/document.xml" to """<w:document xmlns:w="w"><w:body><w:p><w:r><w:t>Mitochondria</w:t></w:r></w:p><w:p><w:r><w:t>שלום עולם</w:t></w:r></w:p></w:body></w:document>""",
        )
        val text = TextExtractor.extract(Kind.DOCX, docx) ?: ""
        assertTrue(text, text.contains("Mitochondria"))
        assertTrue(text, text.contains("שלום עולם"))
    }

    // ------------------------------------------------------------ categories

    @Test fun categoriesShowOnlyTheirOwnTypes() {
        assertTrue(FileCategory.PDF.matches(Kind.PDF))
        assertFalse(FileCategory.PDF.matches(Kind.DOCX))
        assertTrue(FileCategory.DOCUMENTS.matches(Kind.DOCX))
        assertFalse(FileCategory.DOCUMENTS.matches(Kind.PDF))
        assertFalse(FileCategory.DOCUMENTS.matches(Kind.XLSX))
        assertTrue(FileCategory.SPREADSHEETS.matches(Kind.CSV))
        assertFalse(FileCategory.SLIDES.matches(Kind.DOCX))
        assertTrue(FileCategory.MEDIA.matches(Kind.VIDEO))
        assertFalse(FileCategory.IMAGES.matches(Kind.VIDEO))
        // No kind is in two categories.
        Kind.entries.forEach { k -> assertTrue("$k", FileCategory.entries.count { it.matches(k) } <= 1) }
    }

    // ------------------------------------------------------------ bulk rename

    @Test fun bulkRenameNumbersAndKeepsExtensions() {
        assertEquals(listOf("Bio_1.pdf", "Bio_2.docx"), BulkRename.names("Bio_#", 1, listOf("a.pdf", "b.docx")))
        assertEquals(listOf("Trip08.jpg", "Trip09.jpg", "Trip10.jpg"), BulkRename.names("Trip", 8, listOf("x.jpg", "y.jpg", "z.jpg")))
        assertEquals(listOf("notes 1"), BulkRename.names("notes #", 1, listOf("README")))
    }

    // ------------------------------------------------------------ secret folder encryption

    @Test fun vaultRoundTripAllSizes() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        for (size in listOf(0, 1, VaultCrypto.CHUNK - 1, VaultCrypto.CHUNK, VaultCrypto.CHUNK * 2 + 17)) {
            val plain = ByteArray(size) { (it * 31 + 7).toByte() }
            val sealed = ByteArrayOutputStream()
            assertEquals(size.toLong(), VaultCrypto.encrypt(key, ByteArrayInputStream(plain), sealed))
            val back = ByteArrayOutputStream()
            VaultCrypto.decrypt(key, ByteArrayInputStream(sealed.toByteArray()), back)
            assertArrayEquals("size $size", plain, back.toByteArray())
        }
    }

    @Test fun vaultDetectsTamperingAndCutting() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val plain = ByteArray(VaultCrypto.CHUNK + 500) { it.toByte() }
        val sealed = ByteArrayOutputStream().also { VaultCrypto.encrypt(key, ByteArrayInputStream(plain), it) }.toByteArray()

        val flipped = sealed.copyOf().also { it[it.size - 40] = (it[it.size - 40].toInt() xor 1).toByte() }
        assertFails { VaultCrypto.decrypt(key, ByteArrayInputStream(flipped), ByteArrayOutputStream()) }

        // Cutting off the last piece must not look like a complete (shorter) file.
        val cut = sealed.copyOf(4 + 1 + 12 + 4 + VaultCrypto.CHUNK + 16)
        assertFails { VaultCrypto.decrypt(key, ByteArrayInputStream(cut), ByteArrayOutputStream()) }

        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertFails { VaultCrypto.decrypt(otherKey, ByteArrayInputStream(sealed), ByteArrayOutputStream()) }
    }

    // ------------------------------------------------------------ passwords on PDF / ZIP

    @Test fun pdfPasswordAddAndRemove() {
        val pdf = ByteArrayOutputStream().also { out -> PDDocument().use { it.addPage(PDPage()); it.save(out) } }.toByteArray()
        assertFalse(Protect.pdfIsProtected(pdf))
        val locked = Protect.protectPdf(pdf, "s3cret")
        assertTrue(Protect.pdfIsProtected(locked))
        assertFails(WrongPasswordException::class.java) { Protect.unprotectPdf(locked, "nope") }
        val open = Protect.unprotectPdf(locked, "s3cret")
        assertFalse(Protect.pdfIsProtected(open))
        PDDocument.load(open).use { assertEquals(1, it.numberOfPages) }
    }

    @Test fun zipPasswordAddAndRemove() {
        val src = tmp.newFile("in.zip").apply { writeBytes(zip("a.txt" to "hello", "dir/b.txt" to "שלום")) }
        assertFalse(Protect.zipIsProtected(src))
        val locked = tmp.root.resolve("locked.zip")
        Protect.protectZip(src, locked, "s3cret")
        assertTrue(Protect.zipIsProtected(locked))
        assertFails(WrongPasswordException::class.java) { Protect.unprotectZip(locked, tmp.root.resolve("bad.zip"), "nope") }
        val open = tmp.root.resolve("open.zip")
        Protect.unprotectZip(locked, open, "s3cret")
        assertFalse(Protect.zipIsProtected(open))
        java.util.zip.ZipFile(open).use { z ->
            assertEquals("hello", z.getInputStream(z.getEntry("a.txt")).readBytes().decodeToString())
            assertEquals("שלום", z.getInputStream(z.getEntry("dir/b.txt")).readBytes().decodeToString())
        }
    }

    // ------------------------------------------------------------ helpers

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { bos ->
        ZipOutputStream(bos).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun assertFails(block: () -> Unit) = assertFails(Exception::class.java, block)

    private fun <T : Throwable> assertFails(type: Class<T>, block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (!type.isInstance(e)) fail("expected ${type.simpleName}, got $e")
            return
        }
        fail("expected ${type.simpleName}")
    }
}
