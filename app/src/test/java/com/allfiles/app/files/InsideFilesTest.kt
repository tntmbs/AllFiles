package com.allfiles.app.files

import com.allfiles.app.files.archive.ArchiveItem
import com.allfiles.app.files.archive.ArchivePlan
import com.allfiles.app.files.archive.ArchiveWriter
import com.allfiles.app.files.archive.PlanProblem
import com.allfiles.app.files.db.AccessSource
import com.allfiles.app.files.db.DbShape
import com.allfiles.app.files.db.NewColumn
import com.allfiles.app.files.db.NewColumnType
import com.allfiles.app.files.db.checkAccess
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.files.misc.EpubChapters
import com.allfiles.app.files.misc.EpubEdit
import com.healthmarketscience.jackcess.Database
import com.healthmarketscience.jackcess.DatabaseBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** Step 16: new tables and columns, files inside a ZIP, and a book's chapters. */
class InsideFilesTest {

    @Test fun replacesAFileInsideAZip() {
        val plan = ArchivePlan.of(listOf(ArchiveItem("d", true, 0, 0, false), ArchiveItem("d/a.txt", false, 4, 0, false), ArchiveItem("b.txt", false, 1, 0, false)))
        val new = File.createTempFile("new", ".txt").apply { writeText("changed"); deleteOnExit() }
        val p = plan.replace("d/a.txt", new, 100).plan!!
        val out = ByteArrayOutputStream()
        ArchiveWriter.writeZip(p, out) { want, sink ->
            assertEquals(setOf("b.txt"), want)
            sink("b.txt")!!.use { it.write(1) }
        }
        assertEquals(mapOf("d/a.txt" to 7L, "b.txt" to 1L), ArchiveWriter.zipFiles(out.toByteArray().inputStream()))
        assertEquals(PlanProblem.TOO_LARGE, plan.replace("d/a.txt", new, 7).problem)
        assertEquals(PlanProblem.BAD_NAME, plan.replace("d", new, 100).problem)
    }

    @Test fun addsTablesAndColumnsToAccess() {
        val f = File.createTempFile("new-db", ".accdb").apply { delete(); deleteOnExit() }
        DatabaseBuilder.create(Database.FileFormat.V2010, f).close()
        AccessSource(f, writable = true).use { s ->
            s.createTable("ציונים", listOf(NewColumn("Name", NewColumnType.TEXT), NewColumn("Notes", NewColumnType.LONG_TEXT), NewColumn("Grade", NewColumnType.NUMBER)))
            s.insert("ציונים", mapOf("Name" to "Dana", "Grade" to "95"))
            for (t in listOf(NewColumnType.DECIMAL, NewColumnType.DATE, NewColumnType.YES_NO)) s.addColumn("ציונים", NewColumn(t.name, t))
            assertEquals("", s.rows("ציונים", 0, 9).single().cells[3])
            s.update("ציונים", s.rows("ציונים", 0, 9).single().id!!, "DECIMAL", "1.5")
            s.insert("ציונים", mapOf("Name" to "Avi", "DATE" to "2025-01-02", "YES_NO" to "yes"))
        }
        AccessSource(f).use { s ->
            assertEquals(listOf("Name", "Notes", "Grade", "DECIMAL", "DATE", "YES_NO"), s.columns("ציונים"))
            val rows = s.rows("ציונים", 0, 9).map { it.cells }
            assertEquals(listOf("Dana", "", "95", "1.5"), rows[0].take(4))
            assertEquals("true", rows[1][5])
        }
        assertTrue(checkAccess(f, listOf("ציונים"), mapOf("ציונים" to 2L)))
    }

    @Test fun namesAndSql() {
        assertTrue(DbShape.goodName(" Grades ", listOf("People")))
        for (bad in listOf("", "  ", "people", "a.b", "sqlite_x", "a\"b", "x".repeat(65))) assertFalse(bad, DbShape.goodName(bad, listOf("People")))
        assertEquals("CREATE TABLE \"T 1\" (\"a\" TEXT, \"b\" REAL)", DbShape.createSql("T 1", listOf(NewColumn("a", NewColumnType.TEXT), NewColumn("b", NewColumnType.DECIMAL))))
        assertEquals("ALTER TABLE \"T 1\" ADD COLUMN \"c\" BOOLEAN", DbShape.addSql("T 1", NewColumn("c", NewColumnType.YES_NO)))
    }

    private fun page(n: String) = "<?xml version=\"1.0\"?>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"he\" dir=\"rtl\"><head><title>$n</title><link rel=\"stylesheet\" href=\"../s.css\"/></head><body id=\"b\"><h1>$n</h1></body></html>"

    private val book = EpubBook.of(linkedMapOf(
        "META-INF/container.xml" to "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"O/c.opf\"/></rootfiles></container>",
        "O/c.opf" to """<package xmlns="http://www.idpf.org/2007/opf"><metadata/>
  <manifest>
    <!-- <item id="old" href="old.xhtml"/> -->
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
    <item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/>
    <item id="a" href="T%20x/a.xhtml" media-type="application/xhtml+xml"/>
    <item id="b" href='T%20x/b.xhtml' media-type="application/xhtml+xml"></item>
    <item id="c" href="T%20x/c.xhtml" media-type="application/xhtml+xml"/>
  </manifest>
  <spine toc="ncx">
    <itemref idref="ncx"/>
    <itemref idref="a"/>
    <!-- <itemref idref="old"/> -->
    <itemref idref="b" linear="yes"/>
    <itemref idref="c"/>
  </spine>
  <guide><reference type="text" title="x" href="T%20x/a.xhtml"/></guide>
</package>""",
        "O/toc.ncx" to """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap>
  <navPoint id="1" playOrder="1"><navLabel><text>One</text></navLabel><content src="T%20x/a.xhtml"/>
    <navPoint id="1a" playOrder="2"><navLabel><text>Sub</text></navLabel><content src="T%20x/a.xhtml#s"/></navPoint>
  </navPoint>
  <navPoint id="2" playOrder="3"><navLabel><text>Two</text></navLabel><content src="T%20x/b.xhtml"/></navPoint>
  <navPoint id="3" playOrder="4"><navLabel><text>Three</text></navLabel><content src="T%20x/c.xhtml"/></navPoint>
</navMap></ncx>""",
        "O/nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
<nav epub:type="toc"><ol><li><a href="T%20x/a.xhtml">One</a></li><li><a href="T%20x/b.xhtml">Two</a></li><li><a href="T%20x/c.xhtml">Three</a></li></ol></nav>
<nav epub:type="landmarks"><ol><li><a href="nav.xhtml">Contents</a></li><li><a href="T%20x/a.xhtml">Start</a></li></ol></nav></body></html>""",
        "O/T x/a.xhtml" to page("One"), "O/T x/b.xhtml" to page("Two"), "O/T x/c.xhtml" to page("Three"),
    ).mapValues { it.value.toByteArray() })

    private fun EpubBook.text(path: String) = files[path]!!.toString(Charsets.UTF_8)
    private fun EpubBook.labels() = chapters.map { it.label }
    private fun EpubBook.order() = Regex("playOrder=\"(\\d+)\"").findAll(text("O/toc.ncx")).map { it.groupValues[1].toInt() }.toList()
    private fun EpubBook.navOrder() = Regex(">(\\w+)</a>").findAll(text("O/nav.xhtml").substringBefore("landmarks")).map { it.groupValues[1] }.toList()
    /** Every file is still correct XML, and it survives being written and read. */
    private fun EpubBook.fine(): EpubBook {
        files.forEach { (p, d) -> assertTrue(p, EpubEdit.wellFormed(d.toString(Charsets.UTF_8))) }
        assertEquals(chapters, EpubBook.read(EpubEdit.write(files)).chapters)
        return this
    }

    @Test fun movesChapters() {
        assertEquals(listOf("One", "Two", "Three"), book.labels())
        val m = EpubChapters.move(book, 0, 2)!!.fine()
        assertEquals(listOf("Two", "Three", "One"), m.labels())
        assertEquals(listOf("Two", "Three", "One"), m.navOrder())
        assertEquals(listOf(1, 2, 3, 4), m.order())
        assertTrue(m.text("O/toc.ncx").indexOf("Three") < m.text("O/toc.ncx").indexOf("One"))
        // Back again is the same file, comments and all.
        val back = EpubChapters.move(m, 2, 0)!!
        assertEquals(book.text("O/c.opf"), back.text("O/c.opf"))
        assertEquals(book.text("O/toc.ncx"), back.text("O/toc.ncx"))
        assertNull(EpubChapters.move(book, 0, 3))
    }

    @Test fun addsChapters() {
        val a = EpubChapters.add(book, 0, "חדש & more", listOf("a < b", "שורה"))!!.fine()
        assertEquals(listOf("One", "חדש & more", "Two", "Three"), a.labels())
        assertEquals("O/T x/chapter-4.xhtml", a.chapters[1].path)
        val html = a.text(a.chapters[1].path)
        assertTrue(html.contains("dir=\"rtl\"") && html.contains("../s.css") && html.contains("<p>a &lt; b</p>") && !html.contains("id=\"b\""))
        assertEquals(listOf(1, 2, 3, 4, 5), a.order())
        assertEquals(4, Regex("<li>").findAll(a.text("O/nav.xhtml").substringBefore("landmarks")).count())
        val two = EpubChapters.add(a, 3, "End", emptyList())!!.fine()
        assertEquals(listOf("One", "חדש & more", "Two", "Three", "End"), two.labels())
        assertEquals("<p>x</p>\n<p>&amp;</p>\n</body>", EpubChapters.addParagraphs(page("One"), listOf("x", "&"))!!.substringAfter("</h1>").substringBefore("</html>"))
    }

    @Test fun removesChapters() {
        val r = EpubChapters.remove(book, 0)!!.fine()
        assertEquals(listOf("Two", "Three"), r.labels())
        for (p in listOf("O/c.opf", "O/toc.ncx", "O/nav.xhtml")) assertFalse(p, r.text(p).contains("a.xhtml"))
        assertFalse(r.text("O/c.opf").contains("guide"))
        assertEquals(listOf(1, 2), r.order())
        assertNull(EpubChapters.remove(EpubChapters.remove(r, 0)!!, 0))
    }
}
