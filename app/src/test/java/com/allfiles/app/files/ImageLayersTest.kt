package com.allfiles.app.files

import com.allfiles.app.files.image.Layer
import com.allfiles.app.files.image.LayerContent
import com.allfiles.app.files.image.ShapeKind
import com.allfiles.app.files.image.insideTurned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class ImageLayersTest {
    private val box = Layer(LayerContent.Shape(ShapeKind.RECTANGLE, 0, false), 0.5f, 0.5f, 0.4f, 0.2f)

    @Test fun hitsWhereItIsDrawn() {
        // A 200 x 100 picture: the box is 40 x 20 pixels in its middle.
        assertTrue(box.hit(118f, 58f, 200f, 100f, 0f))
        assertFalse(box.hit(118f, 62f, 200f, 100f, 0f))
        assertTrue(box.hit(118f, 62f, 200f, 100f, 5f))
        val turned = box.copy(rotation = 90f)
        assertTrue(turned.hit(108f, 68f, 200f, 100f, 0f))
        assertFalse(turned.hit(118f, 50f, 200f, 100f, 0f))
        val (x, y) = turned.copy(rotation = 30f).let { it.local(it.onPicture(7f, 9f, 200f, 100f).first, it.onPicture(7f, 9f, 200f, 100f).second, 200f, 100f) }
        assertEquals(7f, x, 0.01f); assertEquals(9f, y, 0.01f)
    }

    @Test fun resizesAndTurns() {
        val r = box.resizedTo(130f, 70f, 200f, 100f)
        assertEquals(0.6f, r.w, 0.001f); assertEquals(0.4f, r.h, 0.001f)
        val text = box.copy(content = LayerContent.Text("a", 0, false)).resizedTo(140f, 70f, 200f, 100f)
        assertEquals(2f, text.w / text.h, 0.001f)
        assertEquals(0.8f, text.w, 0.001f)
        val arrow = box.copy(content = LayerContent.Shape(ShapeKind.ARROW, 0, false)).resizedTo(130f, 90f, 200f, 100f)
        assertEquals(box.h, arrow.h, 0f)
        assertEquals(90f, box.turnedTo(180f, 51f, 200f, 100f).rotation, 0f) // nearly straight becomes straight
        assertEquals(0f, box.turnedTo(99f, 0f, 200f, 100f).rotation, 0f)
        assertEquals(45f, box.turnedTo(130f, 20f, 200f, 100f).rotation, 0.01f)
    }

    @Test fun straightenedPicturesHaveNoEmptyCorners() {
        assertEquals(300.0 to 200.0, insideTurned(300.0, 200.0, 0.0))
        for ((w, h) in listOf(300.0 to 200.0, 200.0 to 300.0, 1000.0 to 100.0, 100.0 to 100.0)) for (d in listOf(-45.0, -20.0, -3.0, 1.0, 10.0, 44.5, 45.0)) {
            val (iw, ih) = insideTurned(w, h, d)
            assertTrue(iw > 0 && ih > 0)
            // Every corner, turned back, is still on the picture.
            val a = Math.toRadians(d)
            for ((x, y) in listOf(iw / 2 to ih / 2, iw / 2 to -ih / 2)) {
                assertTrue("$w x $h at $d", abs(x * cos(a) + y * sin(a)) <= w / 2 + 1e-6 && abs(-x * sin(a) + y * cos(a)) <= h / 2 + 1e-6)
            }
        }
    }
}
