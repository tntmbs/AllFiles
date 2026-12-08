package com.allfiles.app.files.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** Formats the image editor can save. */
enum class ImageFormat(val extension: String, val mime: String) {
    JPG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
    BMP("bmp", "image/bmp");

    companion object {
        /** The format matching a file extension, or null if we can't write that format (HEIC, GIF...). */
        fun forExtension(ext: String): ImageFormat? = when (ext.lowercase()) {
            "jpg", "jpeg" -> JPG
            "png" -> PNG
            "webp" -> WEBP
            "bmp" -> BMP
            else -> null
        }
    }
}

/** A crop rectangle in fractions (0..1) of the image's width and height. */
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isFull get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f

    companion object {
        val FULL = CropRect(0f, 0f, 1f, 1f)
    }
}

/** One edit step. Steps are applied in order to the original picture. */
sealed interface ImageOp {
    data class Rotate(val degrees: Int) : ImageOp
    data object FlipHorizontal : ImageOp
    data object FlipVertical : ImageOp
    data class Crop(val rect: CropRect) : ImageOp
    /** New size as a percentage of the current one (10..400). */
    data class Resize(val percent: Int) : ImageOp
    /** Each -100..100; 0 leaves the picture as it is. */
    data class Adjust(val brightness: Int, val contrast: Int, val saturation: Int) : ImageOp
    data class Filter(val kind: FilterKind) : ImageOp
    /** Pen strokes. Points are fractions (0..1) of the picture's width and height; [width] is a fraction of its shorter side. */
    data class Draw(val strokes: List<PenStroke>) : ImageOp
    /** Text centred on ([x], [y]) (fractions); [size] is a fraction of the picture's shorter side. */
    data class Text(val text: String, val x: Float, val y: Float, val size: Float, val color: Int, val background: Boolean) : ImageOp
}

enum class FilterKind { GRAYSCALE, SEPIA, INVERT, WARM, COOL }

data class PenStroke(val points: List<Pair<Float, Float>>, val color: Int, val width: Float, val highlighter: Boolean = false)

object ImageOps {
    fun apply(source: Bitmap, ops: List<ImageOp>): Bitmap {
        var bmp = source
        for (op in ops) {
            val next = when (op) {
                is ImageOp.Rotate -> transform(bmp, Matrix().apply { postRotate(op.degrees.toFloat()) })
                ImageOp.FlipHorizontal -> transform(bmp, Matrix().apply { postScale(-1f, 1f) })
                ImageOp.FlipVertical -> transform(bmp, Matrix().apply { postScale(1f, -1f) })
                is ImageOp.Crop -> crop(bmp, op.rect)
                is ImageOp.Resize -> resize(bmp, op.percent)
                is ImageOp.Adjust -> filtered(bmp, adjustMatrix(op))
                is ImageOp.Filter -> filtered(bmp, filterMatrix(op.kind))
                is ImageOp.Draw -> draw(bmp, op.strokes)
                is ImageOp.Text -> text(bmp, op)
            }
            if (bmp !== source && bmp !== next) bmp.recycle()
            bmp = next
        }
        return bmp
    }

    /** The biggest picture [resize] makes (in pixels), so phones don't run out of memory. */
    const val MAX_PIXELS = 40_000_000L

    private fun resize(b: Bitmap, percent: Int): Bitmap {
        val p = percent.coerceIn(1, 400) / 100.0
        var w = (b.width * p).toInt().coerceAtLeast(1)
        var h = (b.height * p).toInt().coerceAtLeast(1)
        if (w.toLong() * h > MAX_PIXELS) {
            val s = kotlin.math.sqrt(MAX_PIXELS.toDouble() / (w.toLong() * h))
            w = (w * s).toInt().coerceAtLeast(1)
            h = (h * s).toInt().coerceAtLeast(1)
        }
        if (w == b.width && h == b.height) return b
        return Bitmap.createScaledBitmap(b, w, h, true)
    }

    /** A copy of [b] drawn through a colour matrix. */
    private fun filtered(b: Bitmap, m: ColorMatrix?): Bitmap {
        if (m == null) return b
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(m) })
        return out
    }

    fun adjustMatrix(a: ImageOp.Adjust): ColorMatrix? {
        if (a.brightness == 0 && a.contrast == 0 && a.saturation == 0) return null
        val m = ColorMatrix()
        m.setSaturation(1f + a.saturation.coerceIn(-100, 100) / 100f)
        val c = 1f + a.contrast.coerceIn(-100, 100) / 100f
        val shift = 128f * (1 - c) + a.brightness.coerceIn(-100, 100) * 1.28f
        m.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, shift, 0f, c, 0f, 0f, shift, 0f, 0f, c, 0f, shift, 0f, 0f, 0f, 1f, 0f)))
        return m
    }

    fun filterMatrix(kind: FilterKind): ColorMatrix = when (kind) {
        FilterKind.GRAYSCALE -> ColorMatrix().apply { setSaturation(0f) }
        FilterKind.SEPIA -> ColorMatrix().apply {
            setSaturation(0f)
            postConcat(ColorMatrix().apply { setScale(1f, 0.89f, 0.71f, 1f) })
        }
        FilterKind.INVERT -> ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        FilterKind.WARM -> ColorMatrix().apply { setScale(1.08f, 1f, 0.88f, 1f) }
        FilterKind.COOL -> ColorMatrix().apply { setScale(0.9f, 1f, 1.1f, 1f) }
    }

    private fun mutableCopy(b: Bitmap): Bitmap = b.copy(Bitmap.Config.ARGB_8888, true)

    private fun draw(b: Bitmap, strokes: List<PenStroke>): Bitmap {
        if (strokes.isEmpty()) return b
        val out = mutableCopy(b)
        val canvas = Canvas(out)
        val side = minOf(out.width, out.height).toFloat()
        for (s in strokes) {
            if (s.points.isEmpty()) continue
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = s.color
                if (s.highlighter) alpha = 100
                style = Paint.Style.STROKE
                strokeWidth = (s.width * side).coerceAtLeast(1f)
                strokeCap = if (s.highlighter) Paint.Cap.SQUARE else Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val path = Path()
            val (x0, y0) = s.points.first()
            path.moveTo(x0 * out.width, y0 * out.height)
            if (s.points.size == 1) path.lineTo(x0 * out.width + 0.1f, y0 * out.height)
            for ((x, y) in s.points.drop(1)) path.lineTo(x * out.width, y * out.height)
            canvas.drawPath(path, paint)
        }
        return out
    }

    private fun text(b: Bitmap, t: ImageOp.Text): Bitmap {
        if (t.text.isBlank()) return b
        val out = mutableCopy(b)
        val canvas = Canvas(out)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = t.color
            textSize = (t.size * minOf(out.width, out.height)).coerceAtLeast(4f)
        }
        val maxW = (out.width * 0.95f).toInt().coerceAtLeast(1)
        val natural = t.text.lines().maxOf { paint.measureText(it) }.toInt() + 2
        val width = natural.coerceIn(1, maxW)
        val layout = StaticLayout.Builder.obtain(t.text, 0, t.text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .build()
        val left = (t.x * out.width - width / 2f).coerceIn(0f, (out.width - width).toFloat().coerceAtLeast(0f))
        val top = (t.y * out.height - layout.height / 2f).coerceIn(0f, (out.height - layout.height).toFloat().coerceAtLeast(0f))
        if (t.background) {
            val pad = paint.textSize * 0.25f
            val bg = Paint().apply { color = if (isDark(t.color)) android.graphics.Color.WHITE else android.graphics.Color.BLACK; alpha = 190 }
            canvas.drawRect(left - pad, top - pad, left + width + pad, top + layout.height + pad, bg)
        }
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
        return out
    }

    private fun isDark(c: Int): Boolean =
        (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000 < 128

    private fun transform(b: Bitmap, m: Matrix): Bitmap = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)

    private fun crop(b: Bitmap, r: CropRect): Bitmap {
        if (r.isFull) return b
        val x = (r.left * b.width).toInt().coerceIn(0, b.width - 1)
        val y = (r.top * b.height).toInt().coerceIn(0, b.height - 1)
        val w = ((r.right - r.left) * b.width).toInt().coerceIn(1, b.width - x)
        val h = ((r.bottom - r.top) * b.height).toInt().coerceIn(1, b.height - y)
        return Bitmap.createBitmap(b, x, y, w, h)
    }

    fun encode(b: Bitmap, format: ImageFormat, quality: Int = 92): ByteArray {
        val out = ByteArrayOutputStream()
        when (format) {
            ImageFormat.JPG -> {
                // JPEG has no transparency: put the picture on white first.
                val flat = if (b.hasAlpha()) Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also {
                    val c = android.graphics.Canvas(it)
                    c.drawColor(android.graphics.Color.WHITE)
                    c.drawBitmap(b, 0f, 0f, null)
                } else b
                flat.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (flat !== b) flat.recycle()
            }
            ImageFormat.PNG -> b.compress(Bitmap.CompressFormat.PNG, 100, out)
            ImageFormat.WEBP -> b.compress(
                if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP,
                quality, out,
            )
            ImageFormat.BMP -> {
                val pixels = IntArray(b.width * b.height)
                b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
                Bmp.write(out, b.width, b.height, pixels)
            }
        }
        return out.toByteArray()
    }
}

/** A tiny 24-bit BMP writer (Android can read BMP but has no BMP encoder). Pure Kotlin. */
object Bmp {
    fun write(out: OutputStream, width: Int, height: Int, argb: IntArray) {
        val rowSize = (width * 3 + 3) / 4 * 4
        val imageSize = rowSize * height
        val header = java.nio.ByteBuffer.allocate(54).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put('B'.code.toByte()).put('M'.code.toByte())
        header.putInt(54 + imageSize).putInt(0).putInt(54)
        header.putInt(40).putInt(width).putInt(height).putShort(1).putShort(24)
        header.putInt(0).putInt(imageSize).putInt(2835).putInt(2835).putInt(0).putInt(0)
        out.write(header.array())
        val row = ByteArray(rowSize)
        for (y in height - 1 downTo 0) { // BMP rows go bottom-up
            for (x in 0 until width) {
                val p = argb[y * width + x]
                row[x * 3] = (p and 0xFF).toByte()
                row[x * 3 + 1] = (p shr 8 and 0xFF).toByte()
                row[x * 3 + 2] = (p shr 16 and 0xFF).toByte()
            }
            out.write(row)
        }
    }
}
