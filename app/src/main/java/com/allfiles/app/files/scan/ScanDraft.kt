package com.allfiles.app.files.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.hypot

/** Corners of the page on the photo, in 0..1: top-left, top-right, bottom-right, bottom-left. */
val FULL_PAGE = listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)

/** One scanned page: the untouched photo in [file], and the changes to show and save it with. */
data class ScanPage(
    val id: String,
    val file: File,
    val corners: List<Pair<Float, Float>> = FULL_PAGE,
    val rotation: Int = 0,
    val filter: ScanFilter = ScanFilter.CLEAN,
    val brightness: Int = 0,
    val contrast: Int = 0,
)

/**
 * The scan being worked on. It's kept on the phone (not in backups) until it is saved or thrown away, so a phone call
 * or a closed app doesn't lose pages.
 */
class ScanDraft(context: Context) {
    private val dir = File(context.noBackupFilesDir, "scan-draft")
    private val index = File(dir, "pages.json")

    fun load(): List<ScanPage> = runCatching {
        val a = JSONArray(index.readText())
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val c = o.getJSONArray("corners")
            ScanPage(
                o.getString("id"), File(dir, o.getString("id") + ".jpg"),
                List(4) { k -> c.getDouble(2 * k).toFloat() to c.getDouble(2 * k + 1).toFloat() },
                o.getInt("rotation"), ScanFilter.valueOf(o.getString("filter")), o.getInt("brightness"), o.getInt("contrast"),
            ).takeIf { it.file.length() > 0 }
        }
    }.getOrDefault(emptyList())

    fun store(pages: List<ScanPage>) {
        dir.mkdirs()
        val a = JSONArray()
        for (p in pages) a.put(
            JSONObject().put("id", p.id).put("rotation", p.rotation).put("filter", p.filter.name).put("brightness", p.brightness).put("contrast", p.contrast)
                .put("corners", JSONArray().also { c -> p.corners.forEach { (x, y) -> c.put(x.toDouble()); c.put(y.toDouble()) } }),
        )
        val tmp = File(dir, "pages.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(index)) { index.writeText(a.toString()); tmp.delete() }
        // Photos of deleted or replaced pages.
        val keep = pages.map { it.file.name }.toSet()
        dir.listFiles()?.forEach { if (it.extension == "jpg" && it.name !in keep) it.delete() }
    }

    fun newFile(): Pair<String, File> {
        dir.mkdirs()
        val id = UUID.randomUUID().toString()
        return id to File(dir, "$id.jpg")
    }

    fun clear() { dir.deleteRecursively() }
}

object ScanRender {
    /** The page ready for reading a table: black on white, straight, and without the table's lines. Also whether it had such lines. */
    fun forTable(p: ScanPage, maxSide: Int = 2800): Pair<Bitmap, Boolean> {
        val b = render(p.copy(brightness = 0, contrast = 0), maxSide, ScanFilter.BLACK_WHITE)
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val tilt = ScanPixels.tilt(px, b.width, b.height)
        val flat = if (tilt == 0f) b else {
            val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            out.eraseColor(android.graphics.Color.WHITE)
            val m = Matrix().apply { setRotate(-tilt, b.width / 2f, b.height / 2f) }
            Canvas(out).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG))
            b.recycle()
            out
        }
        if (flat !== b) flat.getPixels(px, 0, flat.width, 0, 0, flat.width, flat.height)
        val lines = ScanPixels.removeLines(px, flat.width, flat.height)
        ScanPixels.removeThinMarks(px, flat.width, flat.height)
        return Bitmap.createBitmap(px, flat.width, flat.height, Bitmap.Config.ARGB_8888).also { flat.recycle() } to lines
    }

    /** The page the way it will be saved, at most [maxSide] pixels on its longer side. */
    fun render(p: ScanPage, maxSide: Int, filter: ScanFilter = p.filter): Bitmap {
        val photo = decode(p.file, if (p.corners == FULL_PAGE) maxSide else (maxSide * 1.5f).toInt())
        val flat = straighten(photo, p.corners, p.rotation)
        if (flat !== photo) photo.recycle()
        val k = maxSide.toFloat() / maxOf(flat.width, flat.height)
        val sized = if (k < 1f) Bitmap.createScaledBitmap(flat, (flat.width * k).toInt().coerceAtLeast(1), (flat.height * k).toInt().coerceAtLeast(1), true) else flat
        if (sized !== flat) flat.recycle()
        if (filter == ScanFilter.ORIGINAL && p.brightness == 0 && p.contrast == 0) return sized
        val w = sized.width
        val h = sized.height
        val px = IntArray(w * h)
        sized.getPixels(px, 0, w, 0, 0, w, h)
        sized.recycle()
        ScanPixels.apply(px, w, h, filter, p.brightness, p.contrast)
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun decode(f: File, maxSide: Int): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        d.isMutableRequired = false
        val k = maxSide.toFloat() / maxOf(info.size.width, info.size.height)
        if (k < 1f) d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
    }

    /** Stretches the four corners into a straight page and turns it. */
    private fun straighten(b: Bitmap, q: List<Pair<Float, Float>>, rotation: Int): Bitmap {
        if (q == FULL_PAGE && rotation % 360 == 0) return b
        val pts = q.map { (x, y) -> x * b.width to y * b.height }
        fun side(i: Int, j: Int) = hypot(pts[i].first - pts[j].first, pts[i].second - pts[j].second)
        val w = maxOf(side(0, 1), side(3, 2)).coerceAtLeast(1f)
        val h = maxOf(side(0, 3), side(1, 2)).coerceAtLeast(1f)
        val m = Matrix()
        val src = FloatArray(8) { if (it % 2 == 0) pts[it / 2].first else pts[it / 2].second }
        m.setPolyToPoly(src, 0, floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, 4)
        val turn = ((rotation % 360) + 360) % 360
        val sideways = turn == 90 || turn == 270
        when (turn) {
            90 -> { m.postRotate(90f); m.postTranslate(h, 0f) }
            180 -> { m.postRotate(180f); m.postTranslate(w, h) }
            270 -> { m.postRotate(270f); m.postTranslate(0f, w) }
        }
        val out = Bitmap.createBitmap((if (sideways) h else w).toInt().coerceAtLeast(1), (if (sideways) w else h).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        out.eraseColor(android.graphics.Color.WHITE)
        Canvas(out).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }
}
