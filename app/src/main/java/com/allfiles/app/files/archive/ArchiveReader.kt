package com.allfiles.app.files.archive

import android.os.ParcelFileDescriptor
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset

/** One file or folder inside an archive. [path] uses "/" and never starts with "/" or contains "..". */
data class ArchiveItem(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long,
    val encrypted: Boolean,
) {
    val name: String get() = path.substringAfterLast('/')
    val parent: String get() = if ('/' in path) path.substringBeforeLast('/') else ""
}

/** Thrown when the archive (or an entry) needs a password, or the password was wrong. */
class PasswordNeededException(val wrong: Boolean) : Exception()

/**
 * Reads zip, 7z, rar (including RAR5), tar, gz, bz2, xz... through libarchive. Each operation opens the
 * archive again from a file descriptor, so nothing big stays in memory.
 */
object ArchiveReader {

    /** Lists everything in the archive. Folders that only appear inside paths are added too. */
    fun list(open: () -> ParcelFileDescriptor, password: String?): List<ArchiveItem> {
        val items = LinkedHashMap<String, ArchiveItem>()
        read(open, password) { archive, entry, path ->
            val dir = isDir(entry)
            items[path] = ArchiveItem(
                path = path,
                isDirectory = dir,
                size = if (dir) 0 else ArchiveEntry.size(entry).coerceAtLeast(0),
                modified = ArchiveEntry.mtime(entry) * 1000,
                encrypted = runCatching { ArchiveEntry.isEncrypted(entry) }.getOrDefault(false),
            )
            Archive.readDataSkip(archive)
            true
        }
        // Add missing parent folders.
        for (item in items.values.toList()) {
            var p = item.parent
            while (p.isNotEmpty() && p !in items) {
                items[p] = ArchiveItem(p, true, 0, 0, false)
                p = if ('/' in p) p.substringBeforeLast('/') else ""
            }
        }
        return items.values.toList()
    }

    /**
     * Streams the entries whose path [want] accepts to [sink] (which returns the stream to write to, or
     * null to skip). Stops early when [all] is false and one entry was written.
     */
    fun extract(
        open: () -> ParcelFileDescriptor,
        password: String?,
        want: (String) -> Boolean,
        all: Boolean,
        sink: (path: String) -> OutputStream?,
        onProgress: (Long) -> Unit = {},
    ) {
        var written = 0L
        read(open, password) { archive, entry, path ->
            if (isDir(entry) || !want(path)) {
                Archive.readDataSkip(archive)
                return@read true
            }
            val out = sink(path)
            if (out == null) {
                Archive.readDataSkip(archive)
                return@read true
            }
            out.use { stream ->
                val buffer = ByteBuffer.allocateDirect(64 * 1024)
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    buffer.clear()
                    Archive.readData(archive, buffer)
                    val n = buffer.position()
                    if (n <= 0) break
                    buffer.flip()
                    buffer.get(bytes, 0, n)
                    stream.write(bytes, 0, n)
                    written += n
                    onProgress(written)
                }
            }
            all
        }
    }

    private fun isDir(entry: Long) = ArchiveEntry.filetype(entry) == ArchiveEntry.AE_IFDIR

    /** Opens the archive and calls [onEntry] for each entry until it returns false. */
    private fun read(open: () -> ParcelFileDescriptor, password: String?, onEntry: (Long, Long, String) -> Boolean) {
        open().use { pfd ->
            val archive = Archive.readNew()
            try {
                Archive.readSupportFilterAll(archive)
                Archive.readSupportFormatAll(archive)
                if (!password.isNullOrEmpty()) Archive.readAddPassphrase(archive, password.toByteArray(Charsets.UTF_8))
                Archive.readOpenFd(archive, pfd.fd, 64 * 1024)
                while (true) {
                    val entry = Archive.readNextHeader(archive)
                    if (entry == 0L) break
                    val path = clean(name(entry)) ?: run { Archive.readDataSkip(archive); null } ?: continue
                    if (!onEntry(archive, entry, path)) break
                }
            } catch (e: ArchiveException) {
                if (e.message?.contains("assphrase", ignoreCase = true) == true || e.message?.contains("encrypt", ignoreCase = true) == true) {
                    throw PasswordNeededException(wrong = !password.isNullOrEmpty())
                }
                throw e
            } finally {
                runCatching { Archive.readFree(archive) }
            }
        }
    }

    private fun name(entry: Long): String {
        ArchiveEntry.pathnameUtf8(entry)?.let { return it }
        val raw = ArchiveEntry.pathname(entry) ?: return ""
        // Old zip files store names in the PC's code page; try UTF-8, then Hebrew Windows, then DOS.
        val utf8 = String(raw, Charsets.UTF_8)
        if ('�' !in utf8) return utf8
        return runCatching { String(raw, Charset.forName("IBM862")) }.getOrElse { String(raw, Charset.forName("windows-1252")) }
    }

    /** Makes a safe relative path: "/" separators, no leading "/", no "." or ".." parts. Null if nothing is left. */
    fun clean(path: String): String? {
        val parts = path.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }
}
