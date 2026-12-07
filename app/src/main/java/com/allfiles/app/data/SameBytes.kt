package com.allfiles.app.data

import java.io.InputStream

/** True when both streams hold exactly the same bytes. Reads both to the end (or to the first difference). */
internal fun sameBytes(a: InputStream, b: InputStream): Boolean {
    val bufA = ByteArray(64 * 1024)
    val bufB = ByteArray(64 * 1024)
    while (true) {
        val na = readFully(a, bufA)
        val nb = readFully(b, bufB)
        if (na != nb) return false
        if (na == 0) return true
        for (i in 0 until na) if (bufA[i] != bufB[i]) return false
    }
}

/** Fills [buf] as far as the stream allows; returns how many bytes were read (0 at the end). */
private fun readFully(input: InputStream, buf: ByteArray): Int {
    var total = 0
    while (total < buf.size) {
        val n = input.read(buf, total, buf.size - total)
        if (n < 0) break
        total += n
    }
    return total
}
