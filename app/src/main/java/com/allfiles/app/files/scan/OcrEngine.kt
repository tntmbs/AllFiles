package com.allfiles.app.files.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.allfiles.app.files.convert.Blocks
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

enum class OcrLanguage { BOTH, HEBREW, ENGLISH }

/** Recognised text with how sure the engine is (0..100). */
data class OcrText(val text: String, val confidence: Int)

/**
 * Reads text from pictures with Tesseract, on the phone and without internet, with the Hebrew and English models in
 * assets/tessdata (Hebrew is the exact "best" model: it makes fewer mistakes and isn't slower).
 */
class OcrEngine(private val context: Context) {
    private val mutex = Mutex()
    private val engines = HashMap<String, TessBaseAPI>()

    /** Tesseract reads its models from a normal folder, so they are copied out of the app once. */
    private fun dataFolder(): File {
        val root = File(context.noBackupFilesDir, "ocr")
        val dir = File(root, "tessdata").apply { mkdirs() }
        for (name in listOf("heb", "eng")) {
            val f = File(dir, "$name.traineddata")
            val size = context.assets.open("tessdata/$name.traineddata").use { it.available().toLong() }
            if (f.length() == size) continue
            val tmp = File(dir, "$name.tmp")
            context.assets.open("tessdata/$name.traineddata").use { i -> tmp.outputStream().use { i.copyTo(it) } }
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("can't store $name")
        }
        return root
    }

    private fun engine(language: OcrLanguage): TessBaseAPI {
        val wanted = when (language) {
            OcrLanguage.BOTH -> "heb+eng"
            OcrLanguage.HEBREW -> "heb"
            OcrLanguage.ENGLISH -> "eng"
        }
        return engines.getOrPut(wanted) {
            val t = TessBaseAPI()
            if (!t.init(dataFolder().absolutePath + "/", wanted, TessBaseAPI.OEM_LSTM_ONLY)) {
                t.recycle()
                throw IOException("OCR engine didn't start")
            }
            t
        }
    }

    /** Frees the memory of the models (tens of megabytes) when scanning is over. */
    suspend fun release() = mutex.withLock {
        engines.values.forEach { runCatching { it.recycle() } }
        engines.clear()
    }

    private suspend fun <T> run(bitmap: Bitmap, language: OcrLanguage, mode: Int, block: (TessBaseAPI, Bitmap) -> T): T =
        withContext(Dispatchers.Default) {
            mutex.withLock {
                val t = engine(language)
                t.pageSegMode = mode
                val argb = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
                try {
                    t.setImage(argb)
                    t.setVariable("user_defined_dpi", "300")
                    block(t, argb)
                } finally {
                    t.clear()
                    if (argb !== bitmap) argb.recycle()
                }
            }
        }

    /** [live]: a part of one page, where looking for columns and headings isn't worth the time. */
    suspend fun text(bitmap: Bitmap, language: OcrLanguage = OcrLanguage.BOTH, live: Boolean = false): OcrText =
        run(bitmap, language, if (live) TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK else TessBaseAPI.PageSegMode.PSM_AUTO) { t, b ->
            val text = clean(t.utF8Text ?: "")
            val sure = t.meanConfidence()
            OcrText(if (language == OcrLanguage.BOTH) fixHebrew(text, wordsOf(t), b) else text, sure)
        }

    /** Reads single words again with one language, when reading two languages at once probably went wrong. */
    private inner class SecondLook(private val picture: Bitmap) {
        private val ready = HashMap<OcrLanguage, TessBaseAPI>()

        private fun read(w: OcrWord, language: OcrLanguage): Pair<String, Int> {
            val t = ready.getOrPut(language) {
                engine(language).also {
                    it.pageSegMode = TessBaseAPI.PageSegMode.PSM_SINGLE_WORD
                    it.setImage(picture)
                    it.setVariable("user_defined_dpi", "300")
                }
            }
            val pad = w.height / 4
            t.setRectangle(Rect(maxOf(0, w.left - pad), maxOf(0, w.top - pad), minOf(picture.width, w.right + pad), minOf(picture.height, w.bottom + pad)))
            return clean(t.utF8Text ?: "").trim() to t.meanConfidence()
        }

        /**
         * Two known mistakes: digits go missing from numbers next to Hebrew (the English model reads numbers well), and
         * short Hebrew words come out as Latin letters ("והוא" as "NIM"). Real English words give nonsense in Hebrew,
         * so they stay.
         */
        fun better(w: OcrWord): String? = when {
            isNumber(w.text) -> read(w, OcrLanguage.ENGLISH).let { (again, sure) -> again.takeIf { betterNumber(w, it, sure) } }
            w.text.any { it in 'A'..'Z' || it in 'a'..'z' } -> read(w, OcrLanguage.HEBREW).let { (again, sure) -> again.takeIf { betterInHebrew(w, it, sure) } }
            else -> null
        }

        fun close() = ready.values.forEach { it.clear() }
    }

    private fun fixHebrew(text: String, words: List<OcrWord>, picture: Bitmap): String {
        val out = StringBuilder(text)
        var from = 0
        val second = SecondLook(picture)
        try {
            for (w in words) {
                val at = out.indexOf(w.text, from)
                if (at < 0) continue
                from = at + w.text.length
                val line = out.substring(out.lastIndexOf("\n", at) + 1, out.indexOf("\n", at).let { if (it < 0) out.length else it })
                if (!Blocks.isRtl(line)) continue
                val again = second.better(w) ?: continue
                out.replace(at, from, again)
                from = at + again.length
            }
        } finally {
            second.close()
        }
        return out.toString()
    }

    /** Every word with its place, for tables. */
    suspend fun words(bitmap: Bitmap, language: OcrLanguage = OcrLanguage.BOTH): List<OcrWord> {
        val found = find(bitmap, language)
        if (language == OcrLanguage.ENGLISH || !Blocks.isRtl(found.joinToString(" ") { it.text })) return found
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                val second = SecondLook(bitmap)
                try {
                    found.map { w -> w.copy(text = second.better(w) ?: NUMBER_AFTER_WORD.replace(w.text, "$1 $2")) }
                } finally {
                    second.close()
                }
            }
        }
    }

    private suspend fun find(bitmap: Bitmap, language: OcrLanguage): List<OcrWord> {
        val block = read(bitmap, language, TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
        if (block.size >= 4 && block.map { it.confidence }.average() >= 60) return block
        // A loose table, or one with a lot around it: look for words anywhere.
        val sparse = read(bitmap, language, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
        return if (sparse.sumOf { it.confidence.toDouble() } > block.sumOf { it.confidence.toDouble() }) sparse else block
    }

    private suspend fun read(bitmap: Bitmap, language: OcrLanguage, mode: Int): List<OcrWord> = run(bitmap, language, mode) { t, _ ->
        if (t.utF8Text == null) emptyList() else wordsOf(t).filter { it.confidence >= 25f }
    }

    /** The words of the page that was just read, in reading order. */
    private fun wordsOf(t: TessBaseAPI): List<OcrWord> {
        val out = ArrayList<OcrWord>()
        val level = TessBaseAPI.PageIteratorLevel.RIL_WORD
        val i = t.resultIterator ?: return out
        i.begin()
        do {
            val word = i.getUTF8Text(level)?.let(::clean)?.trim() ?: continue
            val box = i.getBoundingRect(level) ?: continue
            if (word.isNotEmpty()) out.add(OcrWord(word, box.left, box.top, box.right, box.bottom, i.confidence(level)))
        } while (i.next(level))
        i.delete()
        return out
    }

    companion object {
        /** "מבחן1" is "מבחן 1". */
        private val NUMBER_AFTER_WORD = Regex("([\u05D0-\u05EA]{2,})(\\d+)$")

        fun isNumber(s: String) = s.any { it.isDigit() } && s.all { it.isDigit() || it in ".,:/%+-₪$€()" }

        fun betterNumber(old: OcrWord, again: String, sure: Int): Boolean =
            again != old.text && isNumber(again) && sure >= 60 && again.count { it.isDigit() } >= old.text.count { it.isDigit() }

        fun betterInHebrew(latin: OcrWord, hebrew: String, sure: Int): Boolean {
            val letters = hebrew.filter { it.isLetterOrDigit() }
            return letters.isNotEmpty() && letters.all { it in '\u05D0'..'\u05EA' } && (sure >= 80 || sure >= latin.confidence)
        }

        /** Drops the invisible direction marks Tesseract puts around Hebrew, which get in the way when editing. */
        fun clean(text: String): String = text.filterNot { it in '‎'..'‏' || it in '‪'..'‮' || it in '⁦'..'⁩' }.trimEnd()
    }
}
