package com.allfiles.app.files.scan

import kotlin.math.abs

/** Looks for a scanned page. CLEAN keeps colours but whitens the paper and removes shadows. */
enum class ScanFilter { ORIGINAL, CLEAN, GRAY, BLACK_WHITE }

/** Picture clean-up on raw pixels (0xAARRGGBB). Pure Kotlin, so it can be tested without a phone. */
object ScanPixels {

    fun luma(p: Int) = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** How bright the paper is at every point (see [paper]). */
    class Paper(private val tile: Int, private val tw: Int, private val th: Int, private val v: FloatArray) {
        fun at(x: Int, y: Int): Float {
            val fx = ((x - tile / 2f) / tile).coerceIn(0f, (tw - 1).toFloat())
            val fy = ((y - tile / 2f) / tile).coerceIn(0f, (th - 1).toFloat())
            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val x1 = minOf(x0 + 1, tw - 1)
            val y1 = minOf(y0 + 1, th - 1)
            val ax = fx - x0
            val ay = fy - y0
            val top = v[y0 * tw + x0] * (1 - ax) + v[y0 * tw + x1] * ax
            val bottom = v[y1 * tw + x0] * (1 - ax) + v[y1 * tw + x1] * ax
            return top * (1 - ay) + bottom * ay
        }
    }

    /**
     * The picture is cut into tiles; the bright end of each tile is taken as "paper", and the values are blended
     * between tiles. Shadows and uneven light show up here, so dividing by it removes them.
     */
    fun paper(px: IntArray, w: Int, h: Int): Paper {
        val tile = (maxOf(w, h) / 40).coerceAtLeast(8)
        val tw = (w + tile - 1) / tile
        val th = (h + tile - 1) / tile
        var v = FloatArray(tw * th)
        val hist = IntArray(256)
        val step = if (tile > 24) 2 else 1
        for (ty in 0 until th) for (tx in 0 until tw) {
            hist.fill(0)
            var n = 0
            for (y in ty * tile until minOf(h, (ty + 1) * tile) step step) {
                for (x in tx * tile until minOf(w, (tx + 1) * tile) step step) { hist[luma(px[y * w + x])]++; n++ }
            }
            var left = n / 10
            var b = 255
            while (b > 0 && left >= hist[b]) { left -= hist[b]; b-- }
            v[ty * tw + tx] = b.toFloat()
        }
        // A tile full of ink (a photo, a thick heading) isn't a shadow: lift it towards its neighbours.
        repeat(2) {
            val next = FloatArray(v.size)
            for (ty in 0 until th) for (tx in 0 until tw) {
                var best = v[ty * tw + tx]
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = tx + dx
                    val ny = ty + dy
                    if (nx in 0 until tw && ny in 0 until th) best = maxOf(best, v[ny * tw + nx] * 0.92f)
                }
                next[ty * tw + tx] = best
            }
            v = next
        }
        for (i in v.indices) v[i] = v[i].coerceAtLeast(40f)
        return Paper(tile, tw, th, v)
    }

    /** Applies [filter], then brightness and contrast (-100..100). Changes [px] in place. */
    fun apply(px: IntArray, w: Int, h: Int, filter: ScanFilter, brightness: Int = 0, contrast: Int = 0) {
        val c = if (contrast >= 0) 1f + contrast / 50f else 1f + contrast / 125f
        val lut = IntArray(256) { ((it - 128) * c + 128 + brightness * 1.2f).toInt().coerceIn(0, 255) }
        when (filter) {
            ScanFilter.ORIGINAL -> {
                if (brightness == 0 && contrast == 0) return
                for (i in px.indices) { val p = px[i]; px[i] = rgb(lut[(p shr 16) and 255], lut[(p shr 8) and 255], lut[p and 255]) }
            }
            ScanFilter.GRAY -> for (i in px.indices) { val v = lut[luma(px[i])]; px[i] = rgb(v, v, v) }
            ScanFilter.CLEAN -> {
                val paper = paper(px, w, h)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = y * w + x
                    val p = px[i]
                    val k = 255f / paper.at(x, y)
                    px[i] = rgb(lut[stretch((p shr 16) and 255, k)], lut[stretch((p shr 8) and 255, k)], lut[stretch(p and 255, k)])
                }
            }
            ScanFilter.BLACK_WHITE -> {
                val paper = paper(px, w, h)
                // Brightness moves the limit between ink and paper; a soft edge keeps letters smooth.
                val limit = 168f - brightness * 0.8f
                val soft = (28f - contrast * 0.24f).coerceAtLeast(3f)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = y * w + x
                    val v = luma(px[i]) * 255f / paper.at(x, y)
                    val out = (((v - limit) / soft + 0.5f) * 255f).toInt().coerceIn(0, 255)
                    px[i] = rgb(out, out, out)
                }
            }
        }
    }

    /** Paper to white, dark ink to black. */
    private fun stretch(v: Int, k: Float): Int = ((v * k - 40f) * 255f / 200f).toInt().coerceIn(0, 255)

    /**
     * Paints over long straight lines (table borders) so they aren't read as letters. Letters are much shorter than
     * [minRun] pixels, so they stay. Works best on a black-and-white page.
     */
    /** Returns true when there were enough lines both ways to make a table. */
    fun removeLines(px: IntArray, w: Int, h: Int, minRun: Int = maxOf(w, h) / 14): Boolean {
        val dark = BooleanArray(px.size) { luma(px[it]) < 128 }
        val erase = BooleanArray(px.size)
        fun scan(lines: Int, length: Int, at: (Int, Int) -> Int): Int {
            var found = 0
            var last = -100
            for (line in 0 until lines) {
                var start = -1
                var end = -1
                for (i in 0..length) {
                    if (i < length && dark[at(line, i)]) {
                        if (start < 0) start = i
                        end = i
                    } else if (start >= 0 && (i == length || i - end > 2)) { // small breaks don't end a line
                        if (end - start >= minRun) {
                            for (k in start..end) erase[at(line, k)] = true
                            // Rows of pixels next to each other are one thick line.
                            if (line - last > minRun / 8) found++
                            last = line
                        }
                        start = -1
                    }
                }
            }
            return found
        }
        val across = scan(h, w) { y, x -> y * w + x }
        val down = scan(w, h) { x, y -> y * w + x }
        for (y in 0 until h) for (x in 0 until w) if (erase[y * w + x]) {
            for (ny in maxOf(0, y - 1)..minOf(h - 1, y + 1)) for (nx in maxOf(0, x - 1)..minOf(w - 1, x + 1)) px[ny * w + nx] = -1
        }
        return across >= 3 && down >= 3
    }

    /**
     * Removes what is left of table lines: marks that are long and very thin. Letters, even "1" and "ן", are thicker
     * for their length.
     */
    fun removeThinMarks(px: IntArray, w: Int, h: Int, minLength: Int = maxOf(w, h) / 70) {
        val seen = BooleanArray(px.size) { luma(px[it]) >= 160 }
        var stack = IntArray(1024)
        for (start in px.indices) {
            if (seen[start]) continue
            var n = 0
            var left = w; var right = 0; var top = h; var bottom = 0
            val mark = ArrayList<Int>()
            seen[start] = true
            stack[n++] = start
            while (n > 0) {
                val i = stack[--n]
                mark.add(i)
                val x = i % w
                val y = i / w
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
                for (ny in maxOf(0, y - 1)..minOf(h - 1, y + 1)) for (nx in maxOf(0, x - 1)..minOf(w - 1, x + 1)) {
                    val k = ny * w + nx
                    if (seen[k]) continue
                    seen[k] = true
                    if (n == stack.size) stack = stack.copyOf(n * 2)
                    stack[n++] = k
                }
            }
            val long = maxOf(right - left, bottom - top) + 1
            // Average thickness, so a slightly tilted line still counts as thin.
            if (long >= minLength && mark.size.toFloat() / long < long * 0.09f && mark.size.toFloat() / long <= maxOf(4f, maxOf(w, h) / 400f)) {
                for (i in mark) px[i] = -1
            }
        }
    }

    /**
     * How many degrees the lines of text (or of a table) are turned, up to 7 each way. At the right angle the ink falls
     * into clear rows with empty space between them.
     */
    fun tilt(px: IntArray, w: Int, h: Int): Float {
        val step = (maxOf(w, h) / 700).coerceAtLeast(1)
        val xs = ArrayList<Int>()
        val ys = ArrayList<Int>()
        for (y in 0 until h step step) for (x in 0 until w step step) if (luma(px[y * w + x]) < 128) { xs.add(x / step); ys.add(y / step) }
        if (xs.size < 50) return 0f
        val span = (w + h) / step + 4
        fun score(deg: Float): Double {
            val sin = kotlin.math.sin(Math.toRadians(deg.toDouble()))
            val cos = kotlin.math.cos(Math.toRadians(deg.toDouble()))
            val rows = IntArray(span * 2)
            for (i in xs.indices) rows[(ys[i] * cos - xs[i] * sin).toInt() + span]++
            var sum = 0.0
            for (r in 1 until rows.size) { val d = (rows[r] - rows[r - 1]).toDouble(); sum += d * d }
            return sum
        }
        var best = 0f
        var top = score(0f) * 1.02 // only turn when it clearly helps
        for (k in -14..14) { val a = k * 0.5f; val s = score(a); if (s > top) { top = s; best = a } }
        val around = best
        for (k in -4..4) { val a = around + k * 0.1f; val s = score(a); if (s > top) { top = s; best = a } }
        return best
    }

    /** Whether four corners (top-left, top-right, bottom-right, bottom-left, in 0..1) make a page that can be straightened. */
    fun validQuad(q: List<Pair<Float, Float>>): Boolean {
        if (q.size != 4) return false
        for (i in 0..3) {
            val (ax, ay) = q[i]
            val (bx, by) = q[(i + 1) % 4]
            val (cx, cy) = q[(i + 2) % 4]
            val cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
            if (abs(cross) < 0.002f || cross < 0) return false
        }
        return true
    }
}
