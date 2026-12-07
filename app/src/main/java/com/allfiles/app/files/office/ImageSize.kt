package com.allfiles.app.files.office

/** Reads a picture's width and height in pixels from its header (PNG, JPEG, GIF, BMP), without decoding it. */
object ImageSize {
    fun isPng(b: ByteArray) = b.size > 24 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()
    fun isJpeg(b: ByteArray) = b.size > 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()
    private fun isGif(b: ByteArray) = b.size > 10 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte()
    private fun isBmp(b: ByteArray) = b.size > 26 && b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte()

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun be16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun be32(b: ByteArray, i: Int) = (be16(b, i) shl 16) or be16(b, i + 2)
    private fun le16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun le32(b: ByteArray, i: Int) = le16(b, i) or (le16(b, i + 2) shl 16)

    /** Width and height, or null when the format isn't known or the header is broken. */
    fun of(b: ByteArray): Pair<Int, Int>? = runCatching {
        val size = when {
            isPng(b) -> be32(b, 16) to be32(b, 20)
            isGif(b) -> le16(b, 6) to le16(b, 8)
            isBmp(b) -> le32(b, 18) to Math.abs(le32(b, 22))
            isJpeg(b) -> jpeg(b)
            else -> null
        }
        size?.takeIf { it.first in 1..100_000 && it.second in 1..100_000 }
    }.getOrNull()

    private fun jpeg(b: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < b.size) {
            if (u8(b, i) != 0xFF) { i++; continue }
            val marker = u8(b, i + 1)
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xFF) { i++; continue }
            val len = be16(b, i + 2)
            // SOF markers (not DHT C4, JPG C8, DAC CC) hold the size.
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                return be16(b, i + 7) to be16(b, i + 5)
            }
            if (len < 2) return null
            i += 2 + len
        }
        return null
    }
}
