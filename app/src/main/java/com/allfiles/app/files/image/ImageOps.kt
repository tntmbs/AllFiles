package com.allfiles.app.files.image

import android.graphics.Bitmap
import android.graphics.Matrix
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
}

object ImageOps {
    fun apply(source: Bitmap, ops: List<ImageOp>): Bitmap {
        var bmp = source
        for (op in ops) {
            val next = when (op) {
                is ImageOp.Rotate -> transform(bmp, Matrix().apply { postRotate(op.degrees.toFloat()) })
                ImageOp.FlipHorizontal -> transform(bmp, Matrix().apply { postScale(-1f, 1f) })
                ImageOp.FlipVertical -> transform(bmp, Matrix().apply { postScale(1f, -1f) })
                is ImageOp.Crop -> crop(bmp, op.rect)
            }
            if (bmp !== source && bmp !== next) bmp.recycle()
            bmp = next
        }
        return bmp
    }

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
