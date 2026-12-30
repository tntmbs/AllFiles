package com.allfiles.app.files

import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.files.office.TextBoxModel
import org.apache.poi.sl.usermodel.Placeholder
import org.apache.poi.xslf.usermodel.SlideLayout
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64

class SlidesEditTest {
    companion object {
        @BeforeClass @JvmStatic
        fun stax() {
            System.setProperty("org.apache.poi.javax.xml.stream.XMLInputFactory", "com.fasterxml.aalto.stax.InputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLOutputFactory", "com.fasterxml.aalto.stax.OutputFactoryImpl")
            System.setProperty("org.apache.poi.javax.xml.stream.XMLEventFactory", "com.fasterxml.aalto.stax.EventFactoryImpl")
        }

        // A 1x1 PNG.
        val PNG: ByteArray = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==")
    }

    /** Two slides: "First" (title + body, a 2x2 table, notes) and "Second" (title, a picture). */
    internal fun deck(): ByteArray = XMLSlideShow().use { show ->
        val layout = show.slideMasters[0].getLayout(SlideLayout.TITLE_AND_CONTENT)
        val s1 = show.createSlide(layout)
        s1.placeholders.first { it.textType == Placeholder.TITLE }.text = "First"
        s1.placeholders.first { it.textType != Placeholder.TITLE }.text = "Body one"
        val t = s1.createTable(2, 2)
        t.getCell(0, 0).text = "a"; t.getCell(0, 1).text = "b"; t.getCell(1, 0).text = "c"; t.getCell(1, 1).text = "d"
        val s2 = show.createSlide(layout)
        s2.placeholders.first { it.textType == Placeholder.TITLE }.text = "Second"
        // An empty body box, as PowerPoint saves it ("Click to add text").
        s2.placeholders.first { it.textType != Placeholder.TITLE }.let { it.clearText(); it.addNewTextParagraph() }
        // POI's createPicture needs java.awt image classes the Android build of POI doesn't have; add the picture as XML.
        val rel = s2.addRelation(null, org.apache.poi.xslf.usermodel.XSLFRelation.IMAGES, show.addPicture(PNG, org.apache.poi.sl.usermodel.PictureData.PictureType.PNG)).relationship.id
        val pic = org.openxmlformats.schemas.presentationml.x2006.main.CTPicture.Factory.parse(
            "<p:pic xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
                "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><p:nvPicPr><p:cNvPr id=\"50\" name=\"Pic\"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>" +
                "<p:blipFill><a:blip r:embed=\"$rel\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr/></p:pic>",
            org.apache.xmlbeans.XmlOptions().setLoadReplaceDocumentElement(null),
        )
        s2.xmlObject.cSld.spTree.addNewPic().set(pic)
        withNotes(ByteArrayOutputStream().also { show.write(it) }.toByteArray(), "Say hello")
    }.also { runCatching { java.io.File("build/p5-sample.pptx").writeBytes(it) } }

    /**
     * Adds a notes page to slide 1. POI's getNotesSlide copies shapes with code that needs java.awt (it fails
     * even here), so the part is added by hand.
     */
    private fun withNotes(bytes: ByteArray, text: String): ByteArray {
        val pkg = org.apache.poi.openxml4j.opc.OPCPackage.open(java.io.ByteArrayInputStream(bytes))
        val slide = pkg.getPart(org.apache.poi.openxml4j.opc.PackagingURIHelper.createPartName("/ppt/slides/slide1.xml"))
        val name = org.apache.poi.openxml4j.opc.PackagingURIHelper.createPartName("/ppt/notesSlides/notesSlide1.xml")
        val part = pkg.createPart(name, "application/vnd.openxmlformats-officedocument.presentationml.notesSlide+xml")
        part.outputStream.use {
            it.write(
                ("<p:notes xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\">" +
                    "<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>" +
                    "<p:sp><p:nvSpPr><p:cNvPr id=\"3\" name=\"Notes\"/><p:cNvSpPr/><p:nvPr><p:ph type=\"body\" idx=\"1\"/></p:nvPr></p:nvSpPr><p:spPr/>" +
                    "<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:notes>").toByteArray(),
            )
        }
        slide.addRelationship(name, org.apache.poi.openxml4j.opc.TargetMode.INTERNAL, org.apache.poi.xslf.usermodel.XSLFRelation.NOTES.relation)
        part.addRelationship(slide.partName, org.apache.poi.openxml4j.opc.TargetMode.INTERNAL, org.apache.poi.xslf.usermodel.XSLFRelation.SLIDE.relation)
        return ByteArrayOutputStream().also { pkg.save(it) }.toByteArray()
    }

    private fun titles(bytes: ByteArray) = SlidesIO.read(bytes, pptx = true).map { it.title }

    @Test fun readsTablesNotesAndEmptyPlaceholders() {
        val slides = SlidesIO.read(deck(), pptx = true)
        assertEquals(2, slides.size)
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), slides[0].tables[0])
        assertEquals(listOf(true), slides[0].tableEditable)
        assertEquals("Say hello", slides[0].notes)
        assertNull(slides[1].notes)
        // Slide 2's empty body placeholder is listed so it can be filled in.
        assertTrue(slides[1].boxes.any { b -> b.editable && b.paragraphs.all { it.isBlank() } })
        assertEquals(1, slides[1].pictures.size)
    }

    @Test fun editsTextCellsAndNotes() {
        val original = deck()
        val m = SlidesIO.read(original, pptx = true)
        val emptyBox = m[1].boxes.indexOfFirst { b -> b.paragraphs.all { it.isBlank() } }
        val out = SlidesIO.write(
            original,
            listOf(
                SlidesIO.BoxEdit(0, 0, listOf("כותרת")),
                SlidesIO.BoxEdit(1, SlidesIO.editableIndex(m[1], emptyBox), listOf("line 1", "line 2")),
            ),
            cells = listOf(SlidesIO.CellEdit(0, 0, 1, 1, "שלום")),
            notes = listOf(SlidesIO.NotesEdit(0, "New notes\nsecond")),
        )
        val back = SlidesIO.read(out, pptx = true)
        assertEquals("כותרת", back[0].title)
        assertEquals("שלום", back[0].tables[0][1][1])
        assertEquals("a", back[0].tables[0][0][0])
        assertEquals("New notes\nsecond", back[0].notes)
        assertTrue(back[1].boxes.any { it.paragraphs == listOf("line 1", "line 2") })
    }

    @Test fun slidesMoveDuplicateDeleteAndAdd() {
        val original = deck()
        val moved = SlidesIO.slideOp(original, 1, SlidesIO.SlideOp.MOVE_UP)!!
        assertEquals(listOf("Second", "First"), titles(moved))
        assertNull(SlidesIO.slideOp(original, 0, SlidesIO.SlideOp.MOVE_UP))
        assertNull(SlidesIO.slideOp(original, 1, SlidesIO.SlideOp.MOVE_DOWN))

        // Pending text changes are kept by a slide change.
        val dup = SlidesIO.slideOp(original, 1, SlidesIO.SlideOp.DUPLICATE, edits = listOf(SlidesIO.BoxEdit(1, 0, listOf("Changed"))))!!
        val d = SlidesIO.read(dup, pptx = true)
        assertEquals(listOf("First", "Changed", "Changed"), d.map { it.title })
        assertEquals(1, d[2].pictures.size)
        assertTrue(d[2].pictures[0].bytes.contentEquals(PNG))

        val tableDup = SlidesIO.read(SlidesIO.slideOp(original, 0, SlidesIO.SlideOp.DUPLICATE)!!, pptx = true)
        assertEquals(tableDup[0].tables, tableDup[1].tables)

        val deleted = SlidesIO.slideOp(original, 0, SlidesIO.SlideOp.DELETE)!!
        assertEquals(listOf("Second"), titles(deleted))
        assertNull(SlidesIO.slideOp(deleted, 0, SlidesIO.SlideOp.DELETE))

        val added = SlidesIO.read(SlidesIO.slideOp(original, 0, SlidesIO.SlideOp.ADD_AFTER)!!, pptx = true)
        assertEquals(3, added.size)
        assertEquals("Second", added[2].title)
        // The new slide has empty title / body boxes to type in.
        assertTrue(added[1].boxes.isNotEmpty() && added[1].boxes.all { it.editable })
    }

    @Test fun powerPointCopyKeepsTextTablesAndPictures() {
        val models = listOf(
            SlideModel(1, "שקף ראשון", listOf(TextBoxModel(listOf("שקף ראשון"), isTitle = true), TextBoxModel(listOf("נקודה 1", "Point <2> & more"))), emptyList(),
                tables = listOf(listOf(listOf("x", "y"), listOf("1"))), notes = "notes"),
            SlideModel(2, null, emptyList(), listOf(DocBlock.Picture(PNG, "image/png"))),
        )
        val bytes = SlidesIO.create(models)
        val back = SlidesIO.read(bytes, pptx = true)
        assertEquals(2, back.size)
        assertEquals("שקף ראשון", back[0].title)
        assertTrue(back[0].boxes.any { it.paragraphs == listOf("נקודה 1", "Point <2> & more") })
        assertEquals(listOf(listOf("x", "y"), listOf("1", "")), back[0].tables[0])
        assertEquals(listOf(true), back[0].tableEditable)
        assertEquals(1, back[1].pictures.size)
        // The copy can be edited like any .pptx.
        val edited = SlidesIO.write(bytes, emptyList(), cells = listOf(SlidesIO.CellEdit(0, 0, 1, 1, "z")))
        assertEquals("z", SlidesIO.read(edited, pptx = true)[0].tables[0][1][1])
        assertNotNull(SlidesIO.slideOp(bytes, 0, SlidesIO.SlideOp.DUPLICATE))
    }
}
