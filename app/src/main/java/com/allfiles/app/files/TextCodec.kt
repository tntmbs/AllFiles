package com.allfiles.app.files

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A decoded text file plus everything needed to write it back byte-for-byte the same way. */
data class DecodedText(
    /** Text with line breaks normalised to "\n". */
    val text: String,
    val charset: Charset,
    val hasBom: Boolean,
    /** The line separator the file used ("\n", "\r\n" or "\r"). */
    val lineSeparator: String,
)

/**
 * Detects a text file's encoding (UTF-8, UTF-16 LE/BE, Windows-1255 for old Hebrew files, Windows-1252
 * otherwise) and converts text back to bytes in the same encoding. Pure Kotlin, unit-tested.
 */
object TextCodec {
    val WINDOWS_1255: Charset = Charset.forName("windows-1255")
    val WINDOWS_1252: Charset = Charset.forName("windows-1252")

    fun decode(bytes: ByteArray): DecodedText {
        val (charset, bomLength) = detect(bytes)
        val raw = String(bytes, bomLength, bytes.size - bomLength, charset)
        val separator = detectLineSeparator(raw)
        val normalized = if (separator == "\n") raw else raw.replace("\r\n", "\n").replace('\r', '\n')
        return DecodedText(normalized, charset, bomLength > 0, separator)
    }

    fun encode(text: String, like: DecodedText): ByteArray {
        val withSeparators = if (like.lineSeparator == "\n") text else text.replace("\n", like.lineSeparator)
        val body = withSeparators.toByteArray(like.charset)
        if (!like.hasBom) return body
        val bom = bomFor(like.charset)
        return bom + body
    }

    /** True when every character of [text] can be written in [charset] without being replaced. */
    fun canEncode(text: String, charset: Charset): Boolean {
        if (charset == Charsets.UTF_8 || charset == Charsets.UTF_16LE || charset == Charsets.UTF_16BE || charset == Charsets.UTF_16) {
            return true
        }
        return charset.newEncoder().canEncode(text)
    }

    private fun bomFor(charset: Charset): ByteArray = when (charset) {
        Charsets.UTF_8 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        Charsets.UTF_16LE -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        Charsets.UTF_16BE -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        else -> ByteArray(0)
    }

    /** Returns the charset and the length of the byte-order mark to skip. */
    fun detect(bytes: ByteArray): Pair<Charset, Int> {
        fun b(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        if (b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF) return Charsets.UTF_8 to 3
        if (b(0) == 0xFF && b(1) == 0xFE) return Charsets.UTF_16LE to 2
        if (b(0) == 0xFE && b(1) == 0xFF) return Charsets.UTF_16BE to 2

        // UTF-16 without BOM: many zero bytes in odd (LE) or even (BE) positions.
        val sample = minOf(bytes.size, 4096)
        if (sample >= 4) {
            var zeroEven = 0
            var zeroOdd = 0
            for (i in 0 until sample) if (bytes[i].toInt() == 0) { if (i % 2 == 0) zeroEven++ else zeroOdd++ }
            val half = sample / 2
            if (zeroOdd > half * 0.4 && zeroEven < half * 0.05) return Charsets.UTF_16LE to 0
            if (zeroEven > half * 0.4 && zeroOdd < half * 0.05) return Charsets.UTF_16BE to 0
        }

        if (isValidUtf8(bytes)) return Charsets.UTF_8 to 0

        // Not UTF-8: old Hebrew files are Windows-1255. Hebrew letters are 0xE0..0xFA there.
        var high = 0
        var hebrew = 0
        for (byte in bytes) {
            val v = byte.toInt() and 0xFF
            if (v >= 0x80) {
                high++
                if (v in 0xE0..0xFA) hebrew++
            }
        }
        return if (high > 0 && hebrew * 2 >= high) WINDOWS_1255 to 0 else WINDOWS_1252 to 0
    }

    fun isValidUtf8(bytes: ByteArray): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: CharacterCodingException) {
            // The file may have been cut in the middle of a multi-byte character (we only read a part).
            trimmedValid(bytes)
        }
    }

    private fun trimmedValid(bytes: ByteArray): Boolean {
        for (cut in 1..3) {
            if (bytes.size <= cut) return false
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            try {
                decoder.decode(ByteBuffer.wrap(bytes, 0, bytes.size - cut))
                return true
            } catch (_: CharacterCodingException) {
                // try a shorter cut
            }
        }
        return false
    }

    fun detectLineSeparator(text: String): String {
        val crlf = text.indexOf("\r\n")
        val lf = text.indexOf('\n')
        val cr = text.indexOf('\r')
        return when {
            crlf >= 0 && crlf <= lf -> "\r\n"
            lf >= 0 -> "\n"
            cr >= 0 -> "\r"
            else -> "\n"
        }
    }
}
