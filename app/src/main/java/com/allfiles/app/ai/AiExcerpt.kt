package com.allfiles.app.ai

import com.allfiles.app.files.TextExtractor

/**
 * Large files don't fit in one request to the AI. This picks the parts that fit the user's question (the ones that
 * hold its words, plus the start of the file and an even spread of the rest) and puts a change made to those parts
 * back into the whole file. Pure Kotlin, unit-tested.
 */
class AiExcerpt private constructor(
    /** What is sent. */
    val payload: AiPayload,
    /** Which line / paragraph / row of the file each one sent is; null when the whole file is sent. */
    private val picked: IntArray?,
    /** The AI may send a change to what it got. */
    val canEdit: Boolean,
) {
    val partial: Boolean get() = picked != null || !canEdit && cut
    private var cut = false

    /** Places in [payload] before which something was left out (0-based; the end counts as the last place). */
    fun gaps(total: Int): List<Int> {
        val p = picked ?: return emptyList()
        return (0..p.size).filter { i -> (if (i == 0) -1 else p[i - 1]) + 1 != (if (i == p.size) total else p[i]) }
    }

    /** The whole new file, from [full] (what the excerpt was made from) and [edited] (the AI's version of [payload]). */
    fun whole(full: AiPayload, edited: AiPayload): AiPayload? {
        val p = picked ?: return edited
        val out = put(items(full), items(payload), items(edited), p)
        return of(full, out)
    }

    companion object {
        /** Characters of one block: the unit that is picked or left out. */
        private const val BLOCK = 1500
        const val MAX_ITEMS = 5000
        const val MAX_CELLS = 200
        const val LEFT_OUT = "[…]"

        /** The items are strings, or lists of strings for tables. */
        private fun items(p: AiPayload): List<Any> = when (p.format) {
            AiPayload.FORMAT_TEXT -> p.text.orEmpty().split('\n')
            AiPayload.FORMAT_PARAGRAPHS -> p.paragraphs.orEmpty()
            else -> p.table.orEmpty()
        }

        @Suppress("UNCHECKED_CAST")
        private fun of(like: AiPayload, items: List<Any>): AiPayload = when (like.format) {
            AiPayload.FORMAT_TEXT -> like.copy(text = (items as List<String>).joinToString("\n"))
            AiPayload.FORMAT_PARAGRAPHS -> like.copy(paragraphs = items as List<String>)
            else -> like.copy(table = items as List<List<String>>)
        }

        private fun size(item: Any): Int = if (item is String) item.length + 1 else (item as List<*>).sumOf { (it as String).length + 1 }

        /** The parts of [full] to send for [question], at most [budget] characters. */
        fun of(full: AiPayload, question: String, budget: Int, canEdit: Boolean): AiExcerpt {
            var src = full
            var edit = canEdit
            var cut = false
            if (full.table?.any { it.size > MAX_CELLS } == true) {
                src = full.copy(table = full.table.map { it.take(MAX_CELLS) }); edit = false; cut = true
            }
            var items = items(src)
            if (src.size <= budget && items.size <= MAX_ITEMS) return AiExcerpt(src, null, edit).also { it.cut = cut }
            if (items.any { size(it) > budget / 4 }) {
                // Lines too long to send whole: cut them up, which only works for reading.
                val text = items.joinToString("\n") { if (it is String) it else (it as List<*>).joinToString(" | ") }
                src = AiPayload(AiPayload.FORMAT_TEXT, text = text.split('\n').flatMap { it.chunked(BLOCK).ifEmpty { listOf("") } }.joinToString("\n"))
                items = items(src)
                edit = false
            }
            val picked = pick(items.map(::size), question, budget - 100 * LEFT_OUT.length, header = src.format == AiPayload.FORMAT_TABLE) { i ->
                items[i].let { if (it is String) it else (it as List<*>).joinToString(" ") }
            }
            if (edit) return AiExcerpt(of(src, picked.map { items[it] }), picked, true)
            // For reading, a mark shows where something was left out.
            val out = ArrayList<Any>()
            val mark: Any = if (src.format == AiPayload.FORMAT_TABLE) listOf(LEFT_OUT) else LEFT_OUT
            var last = -1
            for (i in picked) { if (i != last + 1) out.add(mark); out.add(items[i]); last = i }
            if (last != items.size - 1) out.add(mark)
            return AiExcerpt(of(src, out), picked, false)
        }

        /** The same for plain text that is only read. */
        fun text(text: String, question: String, budget: Int): String =
            of(AiPayload(AiPayload.FORMAT_TEXT, text = text), question, budget, canEdit = false).payload.text.orEmpty()

        private val WORD = Regex("[\\p{L}\\p{N}]+")

        private fun words(s: String): Set<String> {
            val n = TextExtractor.normalize(s).lowercase()
            return (WORD.findAll(n).map { it.value } + WORD.findAll(TextExtractor.hebrewVariants(n)).map { it.value }).filter { it.length > 1 }.toSet()
        }

        private fun pick(sizes: List<Int>, question: String, budget: Int, header: Boolean, text: (Int) -> String): IntArray {
            // Neighbouring items form blocks of about BLOCK characters.
            val blocks = ArrayList<IntRange>()
            var from = 0
            var n = 0
            for (i in sizes.indices) {
                n += sizes[i]
                if (n >= BLOCK || i - from >= 99 || i == sizes.size - 1) { blocks.add(from..i); from = i + 1; n = 0 }
            }
            val asked = words(question)
            val score = DoubleArray(blocks.size)
            if (asked.isNotEmpty()) {
                val found = blocks.map { b -> val w = words(b.joinToString(" ", transform = text)); asked.filter { it in w } }
                val seen = found.flatten().groupingBy { it }.eachCount()
                // A word that is almost everywhere says little about where to look.
                found.forEachIndexed { i, w -> score[i] = w.sumOf { Math.log(1.0 + blocks.size.toDouble() / seen.getValue(it)) } }
            }
            val order = LinkedHashSet<Int>()
            order.add(0)
            for (i in blocks.indices.filter { score[it] > 0 }.sortedByDescending { score[it] }) { order.add(i); if (i > 0) order.add(i - 1); if (i + 1 < blocks.size) order.add(i + 1) }
            // The rest evenly: the middle of the file first, then the quarters, the eighths...
            var step = blocks.size
            while (step > 0) { for (i in step / 2 until blocks.size step step) order.add(i); step /= 2 }

            var left = budget
            var count = 0
            val use = BooleanArray(sizes.size)
            fun take(r: IntRange) {
                val fresh = r.filter { !use[it] }
                val size = fresh.sumOf { sizes[it] }
                if (size > left || count + fresh.size > MAX_ITEMS - 200) return
                fresh.forEach { use[it] = true }
                left -= size
                count += fresh.size
            }
            if (header) take(0..0)
            for (b in order) take(blocks[b])
            return use.indices.filter { use[it] }.toIntArray()
        }

        /** Puts the changes between [sent] and [edited] into [full]; [picked] tells where each sent item is in it. */
        private fun put(full: List<Any>, sent: List<Any>, edited: List<Any>, picked: IntArray): List<Any> {
            val replaced = HashMap<Int, List<Any>>() // index in full -> what goes there instead
            var start: List<Any> = emptyList()
            fun key(x: Any) = if (x is String) x else (x as List<*>).joinToString("\u0001")
            val from = ParagraphMatch.unchanged(sent.map(::key), edited.map(::key))
            var s = 0
            var e = 0
            for (i in 0..edited.size) {
                val same = if (i < edited.size) from[i] ?: continue else sent.size
                // sent[s, same) became edited[e, i)
                val new = edited.subList(e, i)
                val old = same - s
                if (old == 0 && new.isNotEmpty()) {
                    if (s == 0) start = new
                    else picked[s - 1].let { at -> replaced[at] = (replaced[at] ?: listOf(full[at])) + new }
                }
                for (k in 0 until old) {
                    // One for one; the last one takes what is over.
                    replaced[picked[s + k]] = if (k == old - 1) new.drop(k) else listOfNotNull(new.getOrNull(k))
                }
                s = same + 1
                e = i + 1
            }
            val out = ArrayList<Any>(full.size + edited.size)
            val first = picked.firstOrNull() ?: 0
            for (i in full.indices) {
                if (i == first) out.addAll(start)
                out.addAll(replaced[i] ?: listOf(full[i]))
            }
            return out
        }
    }
}
