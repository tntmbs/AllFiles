package com.allfiles.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class SameBytesTest {
    private fun s(bytes: ByteArray): InputStream = ByteArrayInputStream(bytes)

    /** Hands out at most 7 bytes per read, like some content providers do. */
    private fun trickle(bytes: ByteArray): InputStream = object : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 7))
    }

    private val big = ByteArray(200_000) { (it * 31 % 251).toByte() }

    @Test fun equalFiles() = assertTrue(sameBytes(s(big), s(big.copyOf())))
    @Test fun emptyFiles() = assertTrue(sameBytes(s(ByteArray(0)), s(ByteArray(0))))
    @Test fun equalWithShortReads() = assertTrue(sameBytes(trickle(big), s(big.copyOf())))

    @Test fun differentLength() = assertFalse(sameBytes(s(big), s(big.copyOf(big.size - 1))))

    @Test fun sameLengthOneByteChangedNearEnd() {
        val other = big.copyOf().also { it[it.size - 3] = (it[it.size - 3] + 1).toByte() }
        assertFalse(sameBytes(s(big), s(other)))
    }
}
