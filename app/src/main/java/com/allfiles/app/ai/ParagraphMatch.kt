package com.allfiles.app.ai

/**
 * Works out which old paragraph each paragraph of an AI answer comes from, so an added or removed paragraph
 * doesn't move headings and formatting onto its neighbours. Order is always kept. Pure Kotlin, unit-tested.
 *
 * Unchanged paragraphs are matched first, then similar ones between them; what is left between two matches is
 * paired in order (a paragraph that was rewritten or translated).
 */
object ParagraphMatch {
    /** For every paragraph of [new]: its index in [old], or null when it is an added paragraph. */
    fun align(old: List<String>, new: List<String>): List<Int?> = match(old, new) { out, o1, o2, n1, n2 ->
        val a = (o1 until o2).map { pairs(old[it]) }
        val b = (n1 until n2).map { pairs(new[it]) }
        between(o1, o2, n1, n2, MAX_SIMILAR, out, { i, j -> similarity(a[i - o1], b[j - n1]).let { if (it >= SIMILAR) it else 0f } }) { p1, p2, q1, q2 ->
            for (k in 0 until minOf(p2 - p1, q2 - q1)) out[q1 + k] = p1 + k
        }
    }

    /** Like [align], but only paragraphs that are exactly the same are matched. */
    fun unchanged(old: List<String>, new: List<String>): List<Int?> = match(old, new) { _, _, _, _, _ -> }

    private fun match(old: List<String>, new: List<String>, gap: (Array<Int?>, Int, Int, Int, Int) -> Unit): List<Int?> {
        val out = arrayOfNulls<Int>(new.size)
        var start = 0
        while (start < old.size && start < new.size && old[start] == new[start]) { out[start] = start; start++ }
        var endOld = old.size
        var endNew = new.size
        while (endOld > start && endNew > start && old[endOld - 1] == new[endNew - 1]) { endOld--; endNew--; out[endNew] = endOld }

        fun exact(o1: Int, o2: Int, n1: Int, n2: Int) =
            between(o1, o2, n1, n2, MAX_EXACT, out, { i, j -> if (old[i] == new[j]) 1f else 0f }) { a, b, c, d -> gap(out, a, b, c, d) }
        if ((endOld - start).toLong() * (endNew - start) <= MAX_EXACT) {
            exact(start, endOld, start, endNew)
        } else {
            // Too much to compare everything with everything: hold on to the lines that are there only once.
            var o = start
            var n = start
            for ((i, j) in anchors(old, new, start, endOld, endNew)) {
                exact(o, i, n, j)
                out[j] = i
                o = i + 1; n = j + 1
            }
            exact(o, endOld, n, endNew)
        }
        return out.toList()
    }

    /** Lines that are once in both texts, as many as stay in order: (place in old, place in new). */
    private fun anchors(old: List<String>, new: List<String>, start: Int, endOld: Int, endNew: Int): List<Pair<Int, Int>> {
        fun once(l: List<String>, end: Int): Map<String, Int> {
            val at = HashMap<String, Int>()
            for (i in start until end) at[l[i]] = if (l[i] in at) -1 else i
            return at.filterValues { it >= 0 }
        }
        val inNew = once(new, endNew)
        val pairs = once(old, endOld).mapNotNull { (s, i) -> inNew[s]?.let { i to it } }.sortedBy { it.first }
        // Longest increasing run of places in the new text.
        val ends = ArrayList<Int>()
        val before = IntArray(pairs.size) { -1 }
        for (k in pairs.indices) {
            var lo = 0
            var hi = ends.size
            while (lo < hi) { val mid = (lo + hi) / 2; if (pairs[ends[mid]].second < pairs[k].second) lo = mid + 1 else hi = mid }
            if (lo > 0) before[k] = ends[lo - 1]
            if (lo == ends.size) ends.add(k) else ends[lo] = k
        }
        val out = ArrayList<Pair<Int, Int>>()
        var k = ends.lastOrNull() ?: -1
        while (k >= 0) { out.add(pairs[k]); k = before[k] }
        return out.reversed()
    }

    private const val MAX_EXACT = 4_000_000L
    private const val MAX_SIMILAR = 40_000L
    private const val SIMILAR = 0.5f

    /** Finds the best in-order matches by [score] (0 = no match) and calls [gap] for each stretch between them. */
    private fun between(
        o1: Int, o2: Int, n1: Int, n2: Int, limit: Long, out: Array<Int?>,
        score: (Int, Int) -> Float, gap: (Int, Int, Int, Int) -> Unit,
    ) {
        val n = o2 - o1
        val m = n2 - n1
        if (n == 0 || m == 0) return
        if (n.toLong() * m > limit) { gap(o1, o2, n1, n2); return }
        val best = Array(n + 1) { FloatArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            val s = score(o1 + i, n1 + j)
            best[i][j] = maxOf(best[i + 1][j], best[i][j + 1], if (s > 0f) best[i + 1][j + 1] + s else 0f)
        }
        var i = 0
        var j = 0
        var gapOld = o1
        var gapNew = n1
        while (i < n && j < m) {
            val s = score(o1 + i, n1 + j)
            when {
                s > 0f && best[i][j] == best[i + 1][j + 1] + s -> {
                    gap(gapOld, o1 + i, gapNew, n1 + j)
                    out[n1 + j] = o1 + i
                    i++; j++
                    gapOld = o1 + i
                    gapNew = n1 + j
                }
                best[i + 1][j] >= best[i][j + 1] -> i++
                else -> j++
            }
        }
        gap(gapOld, o2, gapNew, n2)
    }

    /** The letter pairs of a text with their counts. */
    private fun pairs(s: String): Map<String, Int> = s.trim().lowercase().windowed(2).groupingBy { it }.eachCount()

    /** 0 (nothing in common) to 1 (same letter pairs). */
    private fun similarity(a: Map<String, Int>, b: Map<String, Int>): Float {
        val total = a.values.sum() + b.values.sum()
        if (total == 0) return 0f
        return 2f * a.entries.sumOf { (k, n) -> minOf(n, b[k] ?: 0) } / total
    }
}
