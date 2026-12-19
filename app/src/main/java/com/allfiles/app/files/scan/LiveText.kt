package com.allfiles.app.files.scan

/**
 * Keeps live recognition steady: the camera shakes, so every frame reads a little differently. While the frames show
 * the same page the best reading stays on screen; a different page replaces it after two frames in a row.
 */
class LiveText {
    var text = ""
        private set
    private var score = 0.0
    private var pending = ""

    private fun words(s: String) = s.split(Regex("\\s+")).filter { w -> w.count { it.isLetterOrDigit() } >= 2 }.toSet()

    /** Returns true when the shown text changed. */
    fun offer(newText: String, confidence: Int): Boolean {
        val clean = newText.lines().filter { l -> l.count { it.isLetterOrDigit() } >= 2 }.joinToString("\n").trim()
        val words = words(clean)
        // Noise from pointing at nothing.
        if (confidence < 60 || words.none { w -> w.count { it.isLetterOrDigit() } >= 3 }) return false
        val newScore = words.sumOf { it.length } * (confidence / 100.0) * (confidence / 100.0)
        val old = words(text)
        val same = old.isNotEmpty() && similarity(old, words) >= 0.4
        val take = when {
            old.isEmpty() -> true
            same -> newScore > score
            else -> similarity(words(pending), words) >= 0.4
        }
        pending = if (same) "" else clean
        if (!take) return false
        text = clean
        score = newScore
        return true
    }

    /** The part of the smaller reading that also appears in the other one. */
    private fun similarity(a: Set<String>, b: Set<String>): Double {
        val small = minOf(a.size, b.size)
        return if (small == 0) 0.0 else a.count { it in b }.toDouble() / small
    }

    fun reset() {
        text = ""
        score = 0.0
        pending = ""
    }
}
