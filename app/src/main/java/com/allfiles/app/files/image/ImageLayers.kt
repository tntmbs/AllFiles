package com.allfiles.app.files.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class ShapeKind { RECTANGLE, OVAL, LINE, ARROW }

sealed interface LayerContent {
    /** [background]: a light or dark box behind the letters, so they can be read on any picture. */
    data class Text(val text: String, val color: Int, val background: Boolean) : LayerContent
    data class Shape(val kind: ShapeKind, val color: Int, val filled: Boolean) : LayerContent
    class Picture(val bitmap: Bitmap) : LayerContent
}

/**
 * Something on top of the picture that can still be moved. The middle ([x], [y]) is in fractions of the picture's width and
 * height; [w] and [h] in fractions of its shorter side, so nothing is stretched when the picture isn't square. A line or
 * arrow runs from the left to the right of its box.
 */
data class Layer(val content: LayerContent, val x: Float, val y: Float, val w: Float, val h: Float, val rotation: Float = 0f, val stroke: Float = 0.012f) {
    /** Texts and pictures keep their shape when they are resized. */
    val keepsShape: Boolean get() = content !is LayerContent.Shape

    /** ([px], [py]) in pixels, seen from the layer's middle and turned back with it; the picture is [width] x [height]. */
    fun local(px: Float, py: Float, width: Float, height: Float): Pair<Float, Float> {
        val dx = px - x * width
        val dy = py - y * height
        val a = Math.toRadians(-rotation.toDouble())
        return (dx * cos(a) - dy * sin(a)).toFloat() to (dx * sin(a) + dy * cos(a)).toFloat()
    }

    /** The other way round: a point of the layer as it is on the picture. */
    fun onPicture(lx: Float, ly: Float, width: Float, height: Float): Pair<Float, Float> {
        val a = Math.toRadians(rotation.toDouble())
        return (x * width + lx * cos(a) - ly * sin(a)).toFloat() to (y * height + lx * sin(a) + ly * cos(a)).toFloat()
    }

    /** Whether a touch at ([px], [py]) hits it; [slop] pixels next to it count too. */
    fun hit(px: Float, py: Float, width: Float, height: Float, slop: Float): Boolean {
        val side = minOf(width, height)
        val (lx, ly) = local(px, py, width, height)
        return abs(lx) <= w * side / 2 + slop && abs(ly) <= h * side / 2 + slop
    }

    /** Resized so its corner (or a line's end) is under ([px], [py]); the middle stays. */
    fun resizedTo(px: Float, py: Float, width: Float, height: Float): Layer {
        val side = minOf(width, height)
        val (lx, ly) = local(px, py, width, height)
        val nw = (abs(lx) * 2 / side).coerceIn(MIN, 6f)
        val nh = (abs(ly) * 2 / side).coerceIn(MIN, 6f)
        return when {
            keepsShape -> (hypot(lx, ly) * 2 / side / hypot(w, h)).let { k -> copy(w = (w * k).coerceIn(MIN, 6f), h = (w * k).coerceIn(MIN, 6f) * h / w) }
            content is LayerContent.Shape && (content.kind == ShapeKind.LINE || content.kind == ShapeKind.ARROW) -> copy(w = nw)
            else -> copy(w = nw, h = nh)
        }
    }

    /** Turned so its top points at ([px], [py]); close to straight becomes straight. */
    fun turnedTo(px: Float, py: Float, width: Float, height: Float): Layer {
        val a = Math.toDegrees(atan2((py - y * height).toDouble(), (px - x * width).toDouble())).toFloat() + 90f
        val r = ((a % 360) + 360) % 360
        val straight = Math.round(r / 90) * 90f
        return copy(rotation = if (abs(r - straight) < 4f) straight % 360 else r)
    }

    companion object { const val MIN = 0.03f }
}

object ImageLayers {
    private const val TEXT_PX = 100f

    private fun layout(t: LayerContent.Text): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = t.color; textSize = TEXT_PX }
        val width = t.text.lines().maxOf { paint.measureText(it) }.toInt() + 2
        return StaticLayout.Builder.obtain(t.text, 0, t.text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .build()
    }

    /** A text in the middle of a picture of [width] x [height]; [size] is its letters' height as a part of the shorter side. */
    fun text(content: LayerContent.Text, size: Float, width: Int, height: Int): Layer {
        val l = layout(content)
        val pad = TEXT_PX * 0.5f
        val w = (l.width + pad) / TEXT_PX * size
        val fit = minOf(1f, 0.95f * width / minOf(width, height) / w)
        return Layer(content, 0.5f, 0.5f, w * fit, (l.height + pad) / TEXT_PX * size * fit)
    }

    /** Draws [layer] on a picture that is [width] x [height] pixels on [canvas]. The same code draws the screen and the saved file. */
    fun draw(canvas: Canvas, layer: Layer, width: Float, height: Float) {
        val side = minOf(width, height)
        val w = layer.w * side
        val h = layer.h * side
        canvas.save()
        canvas.translate(layer.x * width, layer.y * height)
        canvas.rotate(layer.rotation)
        val box = RectF(-w / 2, -h / 2, w / 2, h / 2)
        when (val c = layer.content) {
            is LayerContent.Text -> {
                val l = layout(c)
                val pad = TEXT_PX * 0.5f
                val k = w / (l.width + pad)
                if (c.background) canvas.drawRect(box, Paint().apply { color = if (ImageOps.isDark(c.color)) android.graphics.Color.WHITE else android.graphics.Color.BLACK; alpha = 190 })
                canvas.scale(k, k)
                canvas.translate(-l.width / 2f, -l.height / 2f)
                l.draw(canvas)
            }
            is LayerContent.Picture -> canvas.drawBitmap(c.bitmap, null, box, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            is LayerContent.Shape -> {
                val line = (layer.stroke * side).coerceAtLeast(1f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = c.color
                    strokeWidth = line
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    style = if (c.filled) Paint.Style.FILL else Paint.Style.STROKE
                }
                when (c.kind) {
                    ShapeKind.RECTANGLE -> canvas.drawRect(box, paint)
                    ShapeKind.OVAL -> canvas.drawOval(box, paint)
                    ShapeKind.LINE -> { paint.style = Paint.Style.STROKE; canvas.drawLine(-w / 2, 0f, w / 2, 0f, paint) }
                    ShapeKind.ARROW -> {
                        paint.style = Paint.Style.STROKE
                        val head = (line * 4).coerceAtMost(w / 2)
                        canvas.drawPath(Path().apply {
                            moveTo(-w / 2, 0f); lineTo(w / 2, 0f)
                            moveTo(w / 2 - head, -head * 0.7f); lineTo(w / 2, 0f); lineTo(w / 2 - head, head * 0.7f)
                        }, paint)
                    }
                }
            }
        }
        canvas.restore()
    }
}

/**
 * The largest straight rectangle inside a [w] x [h] picture turned by [degrees], as width and height: what is left of a
 * straightened photo without empty corners.
 */
fun insideTurned(w: Double, h: Double, degrees: Double): Pair<Double, Double> {
    val a = Math.toRadians(degrees)
    val sinA = abs(sin(a))
    val cosA = abs(cos(a))
    val long = maxOf(w, h)
    val short = minOf(w, h)
    return if (short <= 2 * sinA * cosA * long || abs(sinA - cosA) < 1e-10) {
        // Two corners touch the longer sides.
        val x = 0.5 * short
        if (w >= h) x / sinA to x / cosA else x / cosA to x / sinA
    } else {
        val cos2 = cosA * cosA - sinA * sinA
        (w * cosA - h * sinA) / cos2 to (h * cosA - w * sinA) / cos2
    }
}
