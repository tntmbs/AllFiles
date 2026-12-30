package com.allfiles.app.files.media

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** The details a song file carries. [track] is "3" or "3/12"; [cover] is a JPEG or PNG. */
data class SongInfo(
    val title: String = "", val artist: String = "", val album: String = "", val year: String = "",
    val genre: String = "", val track: String = "", val cover: ByteArray? = null,
) {
    override fun equals(other: Any?) = other is SongInfo && title == other.title && artist == other.artist && album == other.album &&
        year == other.year && genre == other.genre && track == other.track && (cover?.contentEquals(other.cover) ?: (other.cover == null))
    override fun hashCode() = title.hashCode() * 31 + artist.hashCode()
}

/** The file isn't built as expected, so its details can't be changed safely. */
class SongFormatException(msg: String) : Exception(msg)

/**
 * Reads and changes the details inside MP3 (ID3), M4A and FLAC files. Only what changed is written; the sound itself and
 * every detail the app doesn't show stay exactly as they were.
 */
object SongTags {
    val EXTENSIONS = setOf("mp3", "m4a", "flac")

    fun read(bytes: ByteArray, ext: String): SongInfo = when (ext) {
        "mp3" -> Id3.read(bytes)
        "m4a" -> Mp4Tags.read(bytes)
        "flac" -> FlacTags.read(bytes)
        else -> throw SongFormatException(ext)
    }

    fun write(bytes: ByteArray, ext: String, old: SongInfo, new: SongInfo): ByteArray = when (ext) {
        "mp3" -> Id3.write(bytes, old, new)
        "m4a" -> Mp4Tags.write(bytes, old, new)
        "flac" -> FlacTags.write(bytes, old, new)
        else -> throw SongFormatException(ext)
    }

    /** A fingerprint of the sound alone, to check it is the same after a change. */
    fun sound(bytes: ByteArray, ext: String): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        val parts = when (ext) { "mp3" -> listOf(Id3.sound(bytes)); "m4a" -> Mp4Tags.sound(bytes); "flac" -> listOf(FlacTags.sound(bytes)); else -> emptyList() }
        for (p in parts) md.update(bytes, p.first, p.last - p.first + 1)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun mime(picture: ByteArray) = if (picture.size > 1 && picture[0] == 0x89.toByte()) "image/png" else "image/jpeg"
}

internal fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
internal fun ByteArray.u32(i: Int): Long = (u8(i).toLong() shl 24) or (u8(i + 1).toLong() shl 16) or (u8(i + 2).toLong() shl 8) or u8(i + 3).toLong()
internal fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
private fun ByteArray.ascii(i: Int, n: Int) = String(this, i, n, Charsets.ISO_8859_1)

// ======================================================================== MP3

private object Id3 {
    /** [format] are the frame's own flags (only version 2.4 uses them here). */
    class Frame(val id: String, val flags: Int, val data: ByteArray)
    class Tag(val version: Int, val frames: List<Frame>, val end: Int)

    private val NAMES = mapOf(
        2 to listOf("TT2", "TP1", "TAL", "TYE", "TCO", "TRK", "PIC"),
        3 to listOf("TIT2", "TPE1", "TALB", "TYER", "TCON", "TRCK", "APIC"),
        4 to listOf("TIT2", "TPE1", "TALB", "TDRC", "TCON", "TRCK", "APIC"),
    )

    private fun syncsafe(b: ByteArray, i: Int) = (b.u8(i) and 0x7F shl 21) or (b.u8(i + 1) and 0x7F shl 14) or (b.u8(i + 2) and 0x7F shl 7) or (b.u8(i + 3) and 0x7F)
    private fun toSyncsafe(n: Int) = byteArrayOf((n shr 21 and 0x7F).toByte(), (n shr 14 and 0x7F).toByte(), (n shr 7 and 0x7F).toByte(), (n and 0x7F).toByte())

    private fun undoSync(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(b.size)
        var i = 0
        while (i < b.size) {
            out.write(b[i].toInt())
            i += if (b.u8(i) == 0xFF && i + 1 < b.size && b[i + 1] == 0.toByte()) 2 else 1
        }
        return out.toByteArray()
    }

    private fun tag(b: ByteArray): Tag? {
        if (b.size < 10 || b.ascii(0, 3) != "ID3") return null
        val version = b.u8(3)
        val flags = b.u8(5)
        val size = syncsafe(b, 6)
        val end = 10 + size + if (version == 4 && flags and 0x10 != 0) 10 else 0
        if (version !in 2..4 || end > b.size) throw SongFormatException("ID3 2.$version")
        if (version == 2 && flags and 0x40 != 0) throw SongFormatException("compressed ID3")
        val allSynced = flags and 0x80 != 0
        var body = b.copyOfRange(10, 10 + size)
        if (allSynced && version < 4) body = undoSync(body)
        var p = 0
        if (version > 2 && flags and 0x40 != 0 && body.size >= 4) p = if (version == 4) syncsafe(body, 0) else body.u32(0).toInt() + 4
        val idLen = if (version == 2) 3 else 4
        val head = if (version == 2) 6 else 10
        fun idAt(i: Int) = i + idLen <= body.size && (0 until idLen).all { body[i + it].toInt().toChar().let { c -> c in 'A'..'Z' || c in '0'..'9' } }
        val frames = ArrayList<Frame>()
        while (p + head <= body.size && idAt(p)) {
            var n = when (version) {
                2 -> (body.u8(p + 3) shl 16) or (body.u8(p + 4) shl 8) or body.u8(p + 5)
                3 -> body.u32(p + 4).toInt()
                else -> syncsafe(body, p + 4)
            }
            if (version == 4) {
                // Some programs wrote plain sizes here: use the one that leads to another frame or the padding.
                val plain = body.u32(p + 4).toInt()
                fun fits(size: Int) = size >= 0 && (p + head + size).let { it == body.size || it in 0 until body.size && (body[it] == 0.toByte() || idAt(it)) }
                if (plain != n && !fits(n) && fits(plain)) n = plain
            }
            if (n < 0 || p + head + n > body.size) throw SongFormatException("frame size")
            var data = body.copyOfRange(p + head, p + head + n)
            var f = if (version == 2) 0 else (body.u8(p + 8) shl 8) or body.u8(p + 9)
            if (version == 4 && (allSynced || f and 2 != 0)) { data = undoSync(data); f = f and 2.inv() }
            frames.add(Frame(body.ascii(p, idLen), f, data))
            p += head + n
        }
        return Tag(version, frames, end)
    }

    /** The frame's content, or null when it is compressed or encrypted. */
    private fun content(f: Frame, version: Int): ByteArray? = when (version) {
        2 -> f.data
        3 -> if (f.flags and 0xC0 != 0) null else if (f.flags and 0x20 != 0) f.data.drop(1).toByteArray() else f.data
        else -> if (f.flags and 0x0C != 0) null else f.data.drop((if (f.flags and 0x40 != 0) 1 else 0) + if (f.flags and 1 != 0) 4 else 0).toByteArray()
    }

    private fun charset(enc: Int): Charset = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }

    private fun decode(b: ByteArray, from: Int, to: Int, enc: Int): String {
        if (from >= to) return ""
        val s = String(b, from, to - from, charset(enc))
        // Old Hebrew songs have Windows-1255 letters in a "Latin" text: words made only of those letters.
        if (enc == 0 && s.any { it >= '\u0080' } && Regex("[\\u0080-\\u00FF]+").findAll(s).all { m -> m.value.length > 1 && m.value.all { it in '\u00E0'..'\u00FA' } }) {
            return String(b, from, to - from, com.allfiles.app.files.TextCodec.WINDOWS_1255)
        }
        return s
    }

    private fun text(c: ByteArray): String {
        if (c.isEmpty()) return ""
        return decode(c, 1, c.size, c.u8(0)).split('\u0000').map { it.trim('\uFEFF', ' ') }.filter { it.isNotEmpty() }.joinToString(" / ")
    }

    private fun encodeText(s: String, version: Int): ByteArray = when {
        s.all { it in ' '..'~' } -> byteArrayOf(0) + s.toByteArray(Charsets.ISO_8859_1)
        version == 4 -> byteArrayOf(3) + s.toByteArray(Charsets.UTF_8)
        else -> byteArrayOf(1, 0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)
    }

    /** The picture's kind (3 = front cover) and its bytes. */
    private fun picture(c: ByteArray, version: Int): Pair<Int, ByteArray>? {
        if (c.size < 6) return null
        val enc = c.u8(0)
        var p = 1
        if (version == 2) p = 4 else { while (p < c.size && c[p] != 0.toByte()) p++; p++ }
        val kind = if (p < c.size) c.u8(p) else return null
        p++
        if (enc == 1 || enc == 2) { while (p + 1 < c.size && (c[p] != 0.toByte() || c[p + 1] != 0.toByte())) p += 2; p += 2 } else { while (p < c.size && c[p] != 0.toByte()) p++; p++ }
        return if (p < c.size) kind to c.copyOfRange(p, c.size) else null
    }

    private fun coverFrame(tag: Tag): Pair<Frame, ByteArray>? {
        val all = tag.frames.filter { it.id == NAMES.getValue(tag.version)[6] }.mapNotNull { f -> content(f, tag.version)?.let { picture(it, tag.version) }?.let { Triple(f, it.first, it.second) } }
        return (all.firstOrNull { it.second == 3 } ?: all.firstOrNull())?.let { it.first to it.third }
    }

    private fun hasV1(b: ByteArray) = b.size >= 128 && b.ascii(b.size - 128, 3) == "TAG"

    fun read(b: ByteArray): SongInfo {
        val tag = tag(b)
        if (tag == null) {
            if (!hasV1(b)) return SongInfo()
            val o = b.size - 128
            fun f(at: Int, n: Int): String {
                var end = o + at
                while (end < o + at + n && b[end] != 0.toByte()) end++
                return decode(b, o + at, end, 0).trim()
            }
            val track = if (b[o + 125] == 0.toByte() && b.u8(o + 126) != 0) b.u8(o + 126).toString() else ""
            return SongInfo(f(3, 30), f(33, 30), f(63, 30), f(93, 4), GENRES.getOrElse(b.u8(o + 127)) { "" }, track)
        }
        val names = NAMES.getValue(tag.version)
        fun f(i: Int) = tag.frames.firstOrNull { it.id == names[i] || i == 3 && tag.version == 4 && it.id == "TYER" }?.let { content(it, tag.version) }?.let(::text) ?: ""
        return SongInfo(f(0), f(1), f(2), f(3), genre(f(4)), f(5), coverFrame(tag)?.second)
    }

    /** "(17)", "17" and "(17)Rock" all mean Rock. */
    private fun genre(s: String): String {
        val m = Regex("\\(?(\\d{1,3})\\)?(.*)").matchEntire(s) ?: return s
        return m.groupValues[2].trim().ifEmpty { GENRES.getOrElse(m.groupValues[1].toInt()) { s } }
    }

    fun write(b: ByteArray, old: SongInfo, new: SongInfo): ByteArray {
        val tag = tag(b) ?: Tag(3, emptyList(), 0)
        val v = tag.version
        val names = NAMES.getValue(v)
        // Without a tag of its own yet, the song keeps what its old-style details said.
        val from = if (tag.end == 0) SongInfo() else old
        val frames = tag.frames.toMutableList()
        fun set(i: Int, before: String, now: String) {
            if (before == now) return
            val at = frames.indexOfFirst { it.id == names[i] }
            frames.removeAll { it.id == names[i] || i == 3 && it.id == "TYER" }
            if (now.isNotBlank()) frames.add(if (at >= 0) at.coerceAtMost(frames.size) else frames.size, Frame(names[i], 0, encodeText(now.trim(), v)))
        }
        set(0, from.title, new.title); set(1, from.artist, new.artist); set(2, from.album, new.album)
        set(3, from.year, new.year); set(4, from.genre, new.genre); set(5, from.track, new.track)
        if (from.cover !== new.cover && !(from.cover?.contentEquals(new.cover) ?: (new.cover == null))) {
            coverFrame(tag)?.let { (f, _) -> frames.remove(f) }
            new.cover?.let { c ->
                val mime = SongTags.mime(c)
                val head = if (v == 2) byteArrayOf(0) + (if (mime == "image/png") "PNG" else "JPG").toByteArray() else byteArrayOf(0) + mime.toByteArray() + 0
                // First, because players take the first picture when no kind fits.
                val first = frames.indexOfFirst { it.id == names[6] }.let { if (it < 0) frames.size else it }
                frames.add(first, Frame(names[6], 0, head + byteArrayOf(3, 0) + c))
            }
        }
        val body = ByteArrayOutputStream()
        for (f in frames) {
            body.write(f.id.toByteArray(Charsets.ISO_8859_1))
            when (v) {
                2 -> body.write(be32(f.data.size.toLong()), 1, 3)
                3 -> body.write(be32(f.data.size.toLong()))
                else -> body.write(toSyncsafe(f.data.size))
            }
            if (v > 2) { body.write(f.flags shr 8); body.write(f.flags) }
            body.write(f.data)
        }
        repeat(512) { body.write(0) }
        if (body.size() >= 1 shl 28) throw SongFormatException("too large")
        val out = ByteArrayOutputStream(b.size + body.size() + 10)
        out.write("ID3".toByteArray()); out.write(v); out.write(0); out.write(0); out.write(toSyncsafe(body.size()))
        body.writeTo(out)
        out.write(b, tag.end, b.size - tag.end)
        val res = out.toByteArray()
        if (hasV1(b)) {
            // Older players read these; letters they can't hold are left out rather than shown wrong.
            val o = res.size - 128
            fun f(at: Int, n: Int, before: String, now: String) {
                if (before == now) return
                val enc = if (now.all { it <= '\u00FF' }) now.toByteArray(Charsets.ISO_8859_1) else ByteArray(0)
                for (i in 0 until n) res[o + at + i] = enc.getOrElse(i) { 0 }
            }
            f(3, 30, old.title, new.title); f(33, 30, old.artist, new.artist); f(63, 30, old.album, new.album); f(93, 4, old.year, new.year)
            if (old.genre != new.genre) res[o + 127] = GENRES.indexOfFirst { it.equals(new.genre, true) }.let { if (it < 0) 255 else it }.toByte()
            if (old.track != new.track && res[o + 125] == 0.toByte()) res[o + 126] = (new.track.substringBefore('/').trim().toIntOrNull()?.takeIf { it in 1..255 } ?: 0).toByte()
        }
        return res
    }

    fun sound(b: ByteArray): IntRange = (tag(b)?.end ?: 0) until (if (hasV1(b)) b.size - 128 else b.size)

    private val GENRES = ("Blues,Classic Rock,Country,Dance,Disco,Funk,Grunge,Hip-Hop,Jazz,Metal,New Age,Oldies,Other,Pop,R&B,Rap,Reggae,Rock,Techno,Industrial," +
        "Alternative,Ska,Death Metal,Pranks,Soundtrack,Euro-Techno,Ambient,Trip-Hop,Vocal,Jazz+Funk,Fusion,Trance,Classical,Instrumental,Acid,House,Game,Sound Clip,Gospel,Noise," +
        "AlternRock,Bass,Soul,Punk,Space,Meditative,Instrumental Pop,Instrumental Rock,Ethnic,Gothic,Darkwave,Techno-Industrial,Electronic,Pop-Folk,Eurodance,Dream,Southern Rock,Comedy,Cult,Gangsta," +
        "Top 40,Christian Rap,Pop/Funk,Jungle,Native American,Cabaret,New Wave,Psychadelic,Rave,Showtunes,Trailer,Lo-Fi,Tribal,Acid Punk,Acid Jazz,Polka,Retro,Musical,Rock & Roll,Hard Rock").split(',')

    fun genreName(i: Int) = GENRES.getOrElse(i) { "" }
}

// ======================================================================== FLAC

private object FlacTags {
    class Block(val type: Int, val data: ByteArray)

    private val KEYS = listOf("TITLE", "ARTIST", "ALBUM", "DATE", "GENRE", "TRACKNUMBER")

    private fun parse(b: ByteArray): Pair<List<Block>, Int> {
        if (b.size < 8 || String(b, 0, 4, Charsets.ISO_8859_1) != "fLaC") throw SongFormatException("not FLAC")
        val blocks = ArrayList<Block>()
        var p = 4
        while (true) {
            if (p + 4 > b.size) throw SongFormatException("block")
            val last = b.u8(p) and 0x80 != 0
            val n = (b.u32(p) and 0xFFFFFF).toInt()
            if (p + 4 + n > b.size) throw SongFormatException("block size")
            blocks.add(Block(b.u8(p) and 0x7F, b.copyOfRange(p + 4, p + 4 + n)))
            p += 4 + n
            if (last) return blocks to p
        }
    }

    private fun le32(b: ByteArray, i: Int): Int = b.u8(i) or (b.u8(i + 1) shl 8) or (b.u8(i + 2) shl 16) or (b.u8(i + 3) shl 24)
    private fun le32(n: Int) = be32(n.toLong()).reversedArray()

    /** The program that made the file, and "NAME=value" lines. */
    private fun comments(b: ByteArray): Pair<ByteArray, List<String>> {
        fun size(at: Int): Int = if (at + 4 > b.size) throw SongFormatException("comment") else le32(b, at).also { if (it < 0 || at + 4 + it.toLong() > b.size) throw SongFormatException("comment") }
        val n = size(0)
        var p = 4 + n
        val count = if (p + 4 > b.size) throw SongFormatException("comment") else le32(b, p)
        p += 4
        val list = ArrayList<String>()
        repeat(count) { val k = size(p); list.add(String(b, p + 4, k, Charsets.UTF_8)); p += 4 + k }
        return b.copyOfRange(4, 4 + n) to list
    }

    private fun picture(d: ByteArray): Pair<Int, ByteArray>? = runCatching {
        var p = 4
        p += 4 + d.u32(p).toInt()
        p += 4 + d.u32(p).toInt()
        p += 16
        val n = d.u32(p).toInt()
        d.u32(0).toInt() to d.copyOfRange(p + 4, p + 4 + n)
    }.getOrNull()

    private fun cover(blocks: List<Block>): Pair<Block, ByteArray>? {
        val all = blocks.filter { it.type == 6 }.mapNotNull { bl -> picture(bl.data)?.let { Triple(bl, it.first, it.second) } }
        return (all.firstOrNull { it.second == 3 } ?: all.firstOrNull())?.let { it.first to it.third }
    }

    fun read(b: ByteArray): SongInfo {
        val blocks = parse(b).first
        val list = blocks.firstOrNull { it.type == 4 }?.let { comments(it.data).second } ?: emptyList()
        fun f(key: String) = list.filter { it.substringBefore('=').equals(key, true) }.joinToString(" / ") { it.substringAfter('=', "") }
        return SongInfo(f(KEYS[0]), f(KEYS[1]), f(KEYS[2]), f(KEYS[3]), f(KEYS[4]), f(KEYS[5]), cover(blocks)?.second)
    }

    fun write(b: ByteArray, old: SongInfo, new: SongInfo): ByteArray {
        val (parsed, end) = parse(b)
        val blocks = parsed.toMutableList()
        val at = blocks.indexOfFirst { it.type == 4 }
        val (vendor, lines) = if (at >= 0) comments(blocks[at].data) else ByteArray(0) to emptyList()
        val list = lines.toMutableList()
        val before = listOf(old.title, old.artist, old.album, old.year, old.genre, old.track)
        val now = listOf(new.title, new.artist, new.album, new.year, new.genre, new.track)
        for (i in KEYS.indices) if (before[i] != now[i]) {
            list.removeAll { it.substringBefore('=').equals(KEYS[i], true) }
            if (now[i].isNotBlank()) list.add("${KEYS[i]}=${now[i].trim()}")
        }
        val c = ByteArrayOutputStream()
        c.write(le32(vendor.size)); c.write(vendor); c.write(le32(list.size))
        for (l in list) l.toByteArray(Charsets.UTF_8).let { c.write(le32(it.size)); c.write(it) }
        if (at >= 0) blocks[at] = Block(4, c.toByteArray()) else blocks.add(1.coerceAtMost(blocks.size), Block(4, c.toByteArray()))
        if (!(old.cover?.contentEquals(new.cover) ?: (new.cover == null))) {
            cover(blocks)?.let { blocks.remove(it.first) }
            new.cover?.let { pic ->
                val p = ByteArrayOutputStream()
                val mime = SongTags.mime(pic).toByteArray()
                p.write(be32(3)); p.write(be32(mime.size.toLong())); p.write(mime); p.write(be32(0))
                repeat(4) { p.write(be32(0)) } // size and colours: "not known", which the format allows
                p.write(be32(pic.size.toLong())); p.write(pic)
                val i = blocks.indexOfFirst { it.type == 6 }.let { first -> if (first >= 0) first else blocks.indexOfFirst { it.type == 4 } + 1 }
                blocks.add(i, Block(6, p.toByteArray()))
            }
        }
        val out = ByteArrayOutputStream(b.size + 1024)
        out.write(b, 0, 4)
        blocks.forEachIndexed { i, bl ->
            if (bl.data.size >= 1 shl 24) throw SongFormatException("too large")
            out.write(bl.type or if (i == blocks.lastIndex) 0x80 else 0)
            out.write(be32(bl.data.size.toLong()), 1, 3)
            out.write(bl.data)
        }
        out.write(b, end, b.size - end)
        return out.toByteArray()
    }

    fun sound(b: ByteArray): IntRange = parse(b).second until b.size
}

// ======================================================================== M4A

private object Mp4Tags {
    class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private const val C = "\u00A9"
    private val KEYS = listOf("${C}nam", "${C}ART", "${C}alb", "${C}day", "${C}gen", "trkn", "covr")

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val list = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            var n = b.u32(p)
            var body = p + 8
            if (n == 1L && p + 16 <= to) { n = (b.u32(p + 8) shl 32) or b.u32(p + 12); body = p + 16 } else if (n == 0L) n = (to - p).toLong()
            if (n < body - p || p + n > to) throw SongFormatException("box size")
            list.add(Box(String(b, p + 4, 4, Charsets.ISO_8859_1), p, body, (p + n).toInt()))
            p += n.toInt()
        }
        return list
    }

    private fun make(type: String, vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(be32(8L + parts.sumOf { it.size }))
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** Where the boxes inside "meta" start: after its version number, which QuickTime files leave out. */
    private fun metaBody(b: ByteArray, meta: Box) = if (meta.body + 8 <= meta.end && String(b, meta.body + 4, 4, Charsets.ISO_8859_1) == "hdlr") meta.body else meta.body + 4

    private fun top(b: ByteArray): List<Box> = boxes(b, 0, b.size).also { l ->
        if (l.none { it.type == "moov" }) throw SongFormatException("no moov")
        if (l.any { it.type == "moof" }) throw SongFormatException("fragmented")
    }

    private fun items(b: ByteArray): List<Box> {
        val moov = top(b).first { it.type == "moov" }
        val udta = boxes(b, moov.body, moov.end).firstOrNull { it.type == "udta" } ?: return emptyList()
        val meta = boxes(b, udta.body, udtaEnd(b, udta)).firstOrNull { it.type == "meta" } ?: return emptyList()
        val ilst = boxes(b, metaBody(b, meta), meta.end).firstOrNull { it.type == "ilst" } ?: return emptyList()
        return boxes(b, ilst.body, ilst.end)
    }

    /** QuickTime ends "udta" with four zero bytes. */
    private fun udtaEnd(b: ByteArray, udta: Box): Int {
        var p = udta.body
        while (p + 8 <= udta.end && b.u32(p) >= 8) p += b.u32(p).toInt()
        return p.coerceAtMost(udta.end)
    }

    private fun data(b: ByteArray, item: Box): ByteArray? =
        boxes(b, item.body, item.end).firstOrNull { it.type == "data" && it.end - it.body >= 8 }?.let { b.copyOfRange(it.body + 8, it.end) }

    fun read(b: ByteArray): SongInfo {
        val items = items(b)
        fun d(key: String) = items.firstOrNull { it.type == key }?.let { data(b, it) }
        fun f(i: Int) = d(KEYS[i])?.toString(Charsets.UTF_8) ?: ""
        val genre = f(4).ifEmpty { d("gnre")?.takeIf { it.size >= 2 }?.let { Id3.genreName((it.u8(0) shl 8 or it.u8(1)) - 1) } ?: "" }
        val track = d("trkn")?.takeIf { it.size >= 6 }?.let {
            val n = it.u8(2) shl 8 or it.u8(3)
            val of = it.u8(4) shl 8 or it.u8(5)
            if (n == 0) "" else if (of == 0) "$n" else "$n/$of"
        } ?: ""
        return SongInfo(f(0), f(1), f(2), f(3), genre, track, d("covr"))
    }

    fun write(b: ByteArray, old: SongInfo, new: SongInfo): ByteArray {
        val tops = top(b)
        val moov = tops.first { it.type == "moov" }
        val inMoov = boxes(b, moov.body, moov.end)
        val udta = inMoov.firstOrNull { it.type == "udta" }
        val inUdta = udta?.let { boxes(b, it.body, udtaEnd(b, it)) } ?: emptyList()
        val meta = inUdta.firstOrNull { it.type == "meta" }
        val inMeta = meta?.let { boxes(b, metaBody(b, it), it.end) } ?: emptyList()
        fun raw(x: Box) = b.copyOfRange(x.start, x.end)

        fun item(key: String, flags: Int, value: ByteArray) = key to make(key, make("data", be32(flags.toLong()), be32(0), value))
        val list = items(b).map { it.type to raw(it) }.toMutableList()
        fun set(key: String, new: Pair<String, ByteArray>?) {
            val at = list.indexOfFirst { it.first == key }
            list.removeAll { it.first == key }
            if (new != null) list.add(if (at >= 0) at else list.size, new)
        }
        val before = listOf(old.title, old.artist, old.album, old.year, old.genre)
        val now = listOf(new.title, new.artist, new.album, new.year, new.genre)
        for (i in now.indices) if (before[i] != now[i]) {
            if (i == 4) set("gnre", null)
            set(KEYS[i], if (now[i].isBlank()) null else item(KEYS[i], 1, now[i].trim().toByteArray(Charsets.UTF_8)))
        }
        if (old.track != new.track) {
            val n = new.track.split('/').map { it.trim().toIntOrNull()?.takeIf { t -> t in 0..65535 } ?: 0 }
            val of = n.getOrElse(1) { 0 }
            set("trkn", if (n[0] == 0) null else item("trkn", 0, byteArrayOf(0, 0, (n[0] shr 8).toByte(), n[0].toByte(), (of shr 8).toByte(), of.toByte(), 0, 0)))
        }
        if (!(old.cover?.contentEquals(new.cover) ?: (new.cover == null))) set("covr", new.cover?.let { item("covr", if (SongTags.mime(it) == "image/png") 14 else 13, it) })

        val ilst = make("ilst", *list.map { it.second }.toTypedArray())
        fun List<Box>.with(type: String, new: ByteArray): Array<ByteArray> =
            (map { if (it.type == type) new else raw(it) } + if (none { it.type == type }) listOf(new) else emptyList()).toTypedArray()
        val newMeta = if (meta == null) {
            make("meta", be32(0), make("hdlr", be32(0), be32(0), "mdirappl".toByteArray(), ByteArray(9)), ilst)
        } else make("meta", b.copyOfRange(meta.body, metaBody(b, meta)), *inMeta.with("ilst", ilst))
        val newUdta = make("udta", *inUdta.with("meta", newMeta), if (udta != null) b.copyOfRange(udtaEnd(b, udta), udta.end) else ByteArray(0))
        val newMoov = make("moov", *inMoov.with("udta", newUdta))
        // The sound moves when it comes after the details: every place that points into it moves along.
        shift(newMoov, 0, newMoov.size, moov.end.toLong(), (newMoov.size - (moov.end - moov.start)).toLong())
        val out = ByteArrayOutputStream(b.size + newMoov.size)
        out.write(b, 0, moov.start); out.write(newMoov); out.write(b, moov.end, b.size - moov.end)
        return out.toByteArray()
    }

    private val PARENTS = setOf("moov", "trak", "mdia", "minf", "stbl")

    private fun shift(b: ByteArray, from: Int, to: Int, after: Long, by: Long) {
        for (x in boxes(b, from, to)) when (x.type) {
            in PARENTS -> shift(b, x.body, x.end, after, by)
            "stco", "co64" -> {
                val size = if (x.type == "stco") 4 else 8
                val n = b.u32(x.body + 4)
                if (x.body + 8 + n * size > x.end) throw SongFormatException(x.type)
                for (i in 0 until n.toInt()) {
                    val p = x.body + 8 + i * size
                    val old = if (size == 4) b.u32(p) else (b.u32(p) shl 32) or b.u32(p + 4)
                    if (old < after) continue
                    val new = old + by
                    if (size == 4) be32(new).copyInto(b, p) else { be32(new shr 32).copyInto(b, p); be32(new).copyInto(b, p + 4) }
                }
            }
        }
    }

    fun sound(b: ByteArray): List<IntRange> = top(b).filter { it.type == "mdat" }.map { it.body until it.end }
}
