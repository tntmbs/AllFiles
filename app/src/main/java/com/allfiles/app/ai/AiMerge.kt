package com.allfiles.app.ai

/**
 * Puts an AI change into a file the user kept working on. Compares both the AI's version and the file as it is now
 * with the content the AI saw, and keeps both sides' changes. Pure Kotlin, unit-tested.
 */
object AiMerge {
    /** [edited] is the AI's version of [base]. Null when both sides changed the same place (or the shapes differ). */
    fun merge(base: AiPayload, edited: AiPayload, current: AiPayload): AiPayload? {
        if (base.format != edited.format || base.format != current.format) return null
        return when (base.format) {
            AiPayload.FORMAT_TEXT -> lists(lines(base), lines(edited), lines(current), { it }, ::one)?.let { current.copy(text = it.joinToString("\n")) }
            AiPayload.FORMAT_PARAGRAPHS -> {
                val (o, a, b) = listOf(base, edited, current).map { it.paragraphs.orEmpty() }
                // Text boxes on slides have fixed places: compare each with itself.
                (if (current.keepCount) inPlace(o, a, b, ::one) else lists(o, a, b, { it }, ::one))?.let { current.copy(paragraphs = it) }
            }
            else -> lists(base.table.orEmpty(), edited.table.orEmpty(), current.table.orEmpty(), { it.joinToString("\u0001") }, ::row)?.let { current.copy(table = it) }
        }
    }

    private fun lines(p: AiPayload) = p.text.orEmpty().split('\n')

    private fun one(o: String, a: String, b: String): String? = when { a == o -> b; b == o -> a; a == b -> a; else -> null }

    private fun row(o: List<String>, a: List<String>, b: List<String>): List<String>? = when {
        a == o -> b
        b == o -> a
        else -> List(maxOf(a.size, b.size)) { i -> one(o.getOrElse(i) { "" }, a.getOrElse(i) { "" }, b.getOrElse(i) { "" }) ?: return null }
    }

    private fun <T> inPlace(o: List<T>, a: List<T>, b: List<T>, merge: (T, T, T) -> T?): List<T>? =
        if (o.size != a.size || o.size != b.size) null else o.indices.map { merge(o[it], a[it], b[it]) ?: return null }

    private fun <T> lists(o: List<T>, a: List<T>, b: List<T>, key: (T) -> String, merge: (T, T, T) -> T?): List<T>? {
        if (a == o) return b
        if (b == o) return a
        val inA = places(o.map(key), a.map(key))
        val inB = places(o.map(key), b.map(key))
        val out = ArrayList<T>()
        var i = 0
        var pa = 0
        var pb = 0
        while (true) {
            // Up to the next item that both sides left as it was.
            var k = i
            while (k < o.size && (inA[k] == null || inB[k] == null)) k++
            val ea = if (k < o.size) inA[k]!! else a.size
            val eb = if (k < o.size) inB[k]!! else b.size
            val co = o.subList(i, k)
            val ca = a.subList(pa, ea)
            val cb = b.subList(pb, eb)
            out.addAll(
                when {
                    ca == co -> cb
                    cb == co -> ca
                    ca == cb -> ca
                    else -> inPlace(co, ca, cb, merge) ?: return null
                },
            )
            if (k == o.size) return out
            out.add(o[k])
            i = k + 1; pa = ea + 1; pb = eb + 1
        }
    }

    /** Where each item of [old] is in [new], or null when it was changed or removed. */
    private fun places(old: List<String>, new: List<String>): Array<Int?> {
        val out = arrayOfNulls<Int>(old.size)
        ParagraphMatch.unchanged(old, new).forEachIndexed { n, o -> if (o != null) out[o] = n }
        return out
    }
}
