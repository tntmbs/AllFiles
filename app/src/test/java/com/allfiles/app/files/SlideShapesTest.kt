package com.allfiles.app.files

import com.allfiles.app.files.office.CellAlign
import com.allfiles.app.files.office.SlideRect
import com.allfiles.app.files.office.SlideShapeModel.Kind
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.files.office.SlidesIO.ShapeOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideShapesTest {
    init { SlidesEditTest.stax() }
    private val deck = SlidesEditTest().deck()
    private fun read(b: ByteArray) = SlidesIO.read(b, pptx = true)

    @Test fun readsWhereThingsAre() {
        val s = read(deck)[0]
        assertEquals(listOf(Kind.TEXT, Kind.TEXT, Kind.TABLE), s.shapes.map { it.kind })
        // Placeholders take their place from the layout or the master.
        val title = s.shapes[0].rect!!
        assertTrue(title.w > 100 && title.x >= 0 && title.x + title.w <= s.width)
        assertTrue(s.shapes[1].rect!!.y > title.y)
        assertEquals(Kind.PICTURE, read(deck)[1].shapes.last().kind)
        assertNotNull(read(deck)[1].shapes.last().picture)
    }

    @Test fun movesAndResizes() {
        val r = SlideRect(10f, 20.5f, 300f, 40f)
        var b = deck
        for (i in 0..2) b = SlidesIO.shapeOp(b, 0, ShapeOp.Place(i, r))!!
        assertEquals(listOf(r, r, r), read(b)[0].shapes.map { it.rect })
        b = SlidesIO.shapeOp(b, 1, ShapeOp.Place(2, r))!!
        assertEquals(r, read(b)[1].shapes[2].rect)
        assertEquals(read(deck).map { it.boxes }, read(b).map { it.boxes })
        assertNull(SlidesIO.shapeOp(b, 0, ShapeOp.Place(9, r)))
    }

    @Test fun formatsText() {
        val b = SlidesIO.shapeOp(deck, 0, ShapeOp.Format(1) { it.copy(bold = true, italic = true, underline = true, size = 31.5f, color = "00B050", align = CellAlign.CENTER) })!!
        val look = read(b)[0].shapes[1].look!!
        assertTrue(look.bold && look.italic && look.underline)
        assertEquals(31.5f, look.size); assertEquals("00B050", look.color); assertEquals(CellAlign.CENTER, look.align)
        assertEquals("Body one", read(b)[0].boxes[1].paragraphs.single())
        val c = SlidesIO.shapeOp(b, 0, ShapeOp.Format(1) { it.copy(size = null, color = null, align = null) })!!
        val back = read(c)[0].shapes[1].look!!
        assertTrue(back.bold); assertNull(back.color); assertNull(back.align); assertEquals(read(deck)[0].shapes[1].look!!.size, back.size)
    }

    @Test fun aCopyKeepsAllPictures() {
        val pic = com.allfiles.app.files.office.DocBlock.Picture(SlidesEditTest.PNG, "image/png")
        val b = SlidesIO.create(List(2) { com.allfiles.app.files.office.SlideModel(it + 1, "T", emptyList(), listOf(pic, pic)) })
        assertEquals(listOf(2, 2), read(b).map { it.pictures.size })
        val c = SlidesIO.shapeOp(b, 0, ShapeOp.AddPicture(SlidesEditTest.PNG, "image/png", SlideRect(0f, 0f, 10f, 10f)))!!
        assertEquals(listOf(3, 2), read(c).map { it.pictures.size })
    }

    @Test fun addsAndRemoves() {
        val r = SlideRect(50f, 60f, 200f, 100f)
        var b = SlidesIO.shapeOp(deck, 0, ShapeOp.AddText("שלום & hi\nline 2", r), edits = listOf(SlidesIO.BoxEdit(0, 0, listOf("New title"))))!!
        var s = read(b)[0]
        assertEquals("New title", s.boxes[0].paragraphs.single())
        assertEquals(listOf("שלום & hi", "line 2"), s.boxes.last().paragraphs)
        assertTrue(s.boxes.last().editable)
        assertEquals(r, s.shapes.last().rect)
        b = SlidesIO.shapeOp(b, 0, ShapeOp.AddPicture(SlidesEditTest.PNG, "image/png", r))!!
        s = read(b)[0]
        assertEquals(Kind.PICTURE, s.shapes.last().kind); assertEquals(1, s.pictures.size)
        // A slide with added things can still be copied.
        assertEquals(1, read(SlidesIO.slideOp(b, 0, SlidesIO.SlideOp.DUPLICATE)!!)[1].pictures.size)
        for (i in s.shapes.indices.reversed()) b = SlidesIO.shapeOp(b, 0, ShapeOp.Delete(i))!!
        assertTrue(read(b)[0].shapes.isEmpty() && read(b)[0].tables.isEmpty())
        assertEquals("Second", read(b)[1].title)
    }
}
