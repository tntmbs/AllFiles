package com.allfiles.app.files.media

import kotlin.math.roundToInt

/** What a MIDI file holds, shown above the editor. */
data class MidiInfo(val format: Int, val tracks: Int, val notes: Int, val bpm: Double)

/** The user's changes to a MIDI file. */
data class MidiChange(
    /** Semitones up (+) or down (-). Drums (channel 10) are never transposed. */
    val transpose: Int = 0,
    /** 1.0 = as it was, 2.0 = twice as fast. */
    val tempo: Double = 1.0,
    /** How loud notes are played: 1.0 = as it was. */
    val velocity: Double = 1.0,
) {
    val isNone: Boolean get() = transpose == 0 && tempo == 1.0 && velocity == 1.0
}

class MidiFormatException(msg: String) : Exception(msg)

/**
 * Edits Standard MIDI Files (.mid) byte by byte: only the note numbers, velocities and tempo values change;
 * every other byte (instruments, lyrics, controllers, unknown chunks) is copied as it was.
 */
object MidiEdit {
    private const val DEFAULT_TEMPO = 500_000 // microseconds per quarter note = 120 BPM

    fun info(bytes: ByteArray): MidiInfo {
        var notes = 0
        var tempo: Int? = null
        val h = header(bytes)
        walk(bytes) { e ->
            if (e is Ev.Channel && e.type == 0x90 && e.data2 > 0) notes++
            if (e is Ev.Tempo && tempo == null) tempo = e.value
        }
        return MidiInfo(h.first, h.second, notes, 60_000_000.0 / (tempo ?: DEFAULT_TEMPO))
    }

    fun apply(bytes: ByteArray, change: MidiChange): ByteArray {
        header(bytes)
        if (change.isNone) return bytes.copyOf()
        val out = bytes.copyOf()
        var sawTempo = false
        walk(bytes) { e ->
            when (e) {
                is Ev.Channel -> {
                    val noteMsg = e.type == 0x80 || e.type == 0x90 || e.type == 0xA0
                    if (noteMsg && e.channel != 9 && change.transpose != 0) {
                        out[e.data1At] = (e.data1 + change.transpose).coerceIn(0, 127).toByte()
                    }
                    // Velocity 0 means "note off" and must stay 0; anything else stays between 1 and 127.
                    if (e.type == 0x90 && e.data2 > 0 && change.velocity != 1.0) {
                        out[e.data1At + 1] = (e.data2 * change.velocity).roundToInt().coerceIn(1, 127).toByte()
                    }
                }
                is Ev.Tempo -> {
                    sawTempo = true
                    if (change.tempo != 1.0) writeTempo(out, e.at, scaled(e.value, change.tempo))
                }
            }
        }
        if (sawTempo || change.tempo == 1.0) return out
        // No tempo in the file (so it plays at 120 BPM): add one at the start of the first track.
        return insertTempo(out, scaled(DEFAULT_TEMPO, change.tempo))
    }

    private fun scaled(tempo: Int, factor: Double) = (tempo / factor).roundToInt().coerceIn(1, 0xFFFFFF)

    private fun writeTempo(b: ByteArray, at: Int, v: Int) {
        b[at] = (v shr 16).toByte(); b[at + 1] = (v shr 8).toByte(); b[at + 2] = v.toByte()
    }

    private fun insertTempo(b: ByteArray, v: Int): ByteArray {
        val track = firstTrack(b) ?: throw MidiFormatException("no track")
        val event = byteArrayOf(0, 0xFF.toByte(), 0x51, 3, (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
        val out = ByteArray(b.size + event.size)
        System.arraycopy(b, 0, out, 0, track + 8)
        System.arraycopy(event, 0, out, track + 8, event.size)
        System.arraycopy(b, track + 8, out, track + 8 + event.size, b.size - track - 8)
        val len = u32(b, track + 4) + event.size
        out[track + 4] = (len ushr 24).toByte(); out[track + 5] = (len ushr 16).toByte()
        out[track + 6] = (len ushr 8).toByte(); out[track + 7] = len.toByte()
        return out
    }

    // ------------------------------------------------------------------ reading

    private sealed class Ev {
        class Channel(val type: Int, val channel: Int, val data1: Int, val data2: Int, val data1At: Int) : Ev()
        class Tempo(val value: Int, val at: Int) : Ev()
    }

    /** Format and number of tracks; throws when this isn't a MIDI file. */
    private fun header(b: ByteArray): Pair<Int, Int> {
        if (b.size < 14 || String(b, 0, 4, Charsets.ISO_8859_1) != "MThd") throw MidiFormatException("not a MIDI file")
        val len = u32(b, 4)
        if (len < 6 || 8 + len > b.size) throw MidiFormatException("bad header")
        return u16(b, 8) to u16(b, 10)
    }

    private fun firstTrack(b: ByteArray): Int? {
        var p = 8 + u32(b, 4)
        while (p + 8 <= b.size) {
            if (String(b, p, 4, Charsets.ISO_8859_1) == "MTrk") return p
            p += 8 + u32(b, p + 4)
        }
        return null
    }

    private fun walk(b: ByteArray, onEvent: (Ev) -> Unit) {
        var p = 8 + u32(b, 4)
        while (p + 8 <= b.size) {
            val id = String(b, p, 4, Charsets.ISO_8859_1)
            val len = u32(b, p + 4)
            val start = p + 8
            val end = start + len
            if (len < 0 || end > b.size) throw MidiFormatException("chunk past the end")
            if (id == "MTrk") track(b, start, end, onEvent)
            p = end
        }
    }

    private fun track(b: ByteArray, start: Int, end: Int, onEvent: (Ev) -> Unit) {
        var p = start
        var running = 0
        fun byte(): Int {
            if (p >= end) throw MidiFormatException("event past the end of the track")
            return b[p++].toInt() and 0xFF
        }
        fun varLen(): Int {
            var v = 0
            repeat(4) {
                val c = byte()
                v = (v shl 7) or (c and 0x7F)
                if (c and 0x80 == 0) return v
            }
            throw MidiFormatException("bad length")
        }
        while (p < end) {
            varLen() // delta time
            var status = byte()
            when {
                status == 0xFF -> {
                    val type = byte()
                    val len = varLen()
                    if (p + len > end) throw MidiFormatException("meta past the end")
                    if (type == 0x51 && len == 3) onEvent(Ev.Tempo(((b[p].toInt() and 0xFF) shl 16) or ((b[p + 1].toInt() and 0xFF) shl 8) or (b[p + 2].toInt() and 0xFF), p))
                    if (type == 0x2F) return // end of track
                    p += len
                    running = 0
                }
                status == 0xF0 || status == 0xF7 -> {
                    val len = varLen()
                    p += len
                    running = 0
                }
                else -> {
                    if (status < 0x80) {
                        if (running == 0) throw MidiFormatException("data without status")
                        status = running
                        p-- // the byte we read was the first data byte
                    } else {
                        running = status
                    }
                    val type = status and 0xF0
                    val at = p
                    val d1 = byte()
                    val d2 = if (type == 0xC0 || type == 0xD0) 0 else byte()
                    onEvent(Ev.Channel(type, status and 0x0F, d1, d2, at))
                }
            }
        }
    }

    private fun u16(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, at: Int) =
        ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
}
