package com.allfiles.app.ai

import com.allfiles.app.files.db.AccessSource
import com.allfiles.app.files.db.DbRefusedException
import com.allfiles.app.files.misc.CardText
import com.healthmarketscience.jackcess.ColumnBuilder
import com.healthmarketscience.jackcess.DataType
import com.healthmarketscience.jackcess.Database
import com.healthmarketscience.jackcess.DatabaseBuilder
import com.healthmarketscience.jackcess.TableBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** AI changes to contacts, calendars and databases. */
class AiFormatsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val photo = "PHOTO;ENCODING=b;TYPE=JPEG:" + "QUJD".repeat(100)
    private val vcf = listOf("BEGIN:VCARD", "VERSION:3.0", "FN:דנה כהן", "NOTE:a very", "  long note", photo.take(75), " " + photo.drop(75), "END:VCARD", "").joinToString("\r\n")

    @Test fun contactsLoseNothingTheAiDidNotChange() {
        val t = CardText(vcf)
        assertFalse("QUJDQUJD" in t.text)
        assertTrue("NOTE:a very long note" in t.text)
        assertEquals(vcf, t.back(t.text))
        val new = t.back(t.text.replace("FN:דנה כהן", "FN:דנה לוי\nTEL:050"))
        assertEquals(vcf.replace("דנה כהן", "דנה לוי\r\nTEL:050"), new)
        assertTrue(CardText.wellFormed(new, false))
        assertFalse(CardText.wellFormed(new.replace("END:VCARD", ""), false))
        // The picture keeps its data when its line moves.
        val moved = t.text.split("\n").toMutableList().also { val p = it.removeAt(4); it.add(2, p) }.joinToString("\n")
        assertTrue((photo.take(75) + "\r\n " + photo.drop(75)) in t.back(moved))
    }

    private fun access(): File = tmp.newFile("a.accdb").also { f ->
        f.delete()
        System.setProperty("com.healthmarketscience.jackcess.brokenNio", "true")
        DatabaseBuilder(f).setFileFormat(Database.FileFormat.V2010).create().use { db ->
            val t = TableBuilder("People").addColumn(ColumnBuilder("Name", DataType.TEXT)).addColumn(ColumnBuilder("Age", DataType.LONG)).toTable(db)
            t.addRow("Ann", 30); t.addRow("Bob", 40); t.addRow("Cid", 50)
        }
    }

    @Test fun databaseRowsAreChangedAddedAndDeleted() {
        val f = access()
        AccessSource(f, writable = true).use { s ->
            s.applyRows("People", s.columns("People"), s.rows("People", 0, 100), listOf(listOf("Ann", "31"), listOf("Cid", ""), listOf("דן", "7")))
        }
        AccessSource(f).use { s ->
            assertEquals(setOf(listOf("Ann", "31"), listOf("Cid", ""), listOf("דן", "7")), s.rows("People", 0, 100).map { it.cells }.toSet())
        }
    }

    @Test fun aValueThatDoesNotFitIsRefused() {
        AccessSource(access(), writable = true).use { s ->
            val e = runCatching { s.applyRows("People", s.columns("People"), s.rows("People", 0, 100), listOf(listOf("Ann", "old"), listOf("Bob", "40"), listOf("Cid", "50"))) }.exceptionOrNull()
            assertTrue(e is com.allfiles.app.files.db.BadValueException || e is DbRefusedException)
        }
    }
}
