package com.allfiles.app.files

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.net.toFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/** Basic facts about a file behind a URI. */
data class FileFacts(val name: String, val size: Long, val modifiedAt: Long, val mimeType: String?)

/** The file is larger than the caller allows (e.g. a text file over the editor limit). */
class FileTooLargeException(val size: Long, val limit: Long) : IOException("File is $size bytes, limit $limit")

/** Thrown when there is not enough free space to write. */
class LowStorageException : IOException("Not enough storage space")

/**
 * The saved file read back differently from what we wrote. The original content has been put back
 * ([restored] true) or, if even that failed, the file may be damaged ([restored] false).
 */
class SaveCheckException(val restored: Boolean) : IOException("Saved file did not read back the same")

/**
 * Everything that touches file bytes behind a URI: reading facts, reading content, checking whether we
 * may write, and writing safely (temp file first, then copy over the original with "wt").
 */
class FileAccess(private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver

    fun facts(uri: Uri): FileFacts {
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val f = uri.toFile()
            if (!f.exists()) throw FileNotFoundException(f.path)
            return FileFacts(f.name, f.length(), f.lastModified(), mimeFromName(f.name))
        }
        var name: String? = null
        var size = -1L
        var modified = 0L
        // Some apps' providers (chat apps, for example) reject this query or some columns: then we use what we can
        // get from the URI itself instead of failing.
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    runCatching { c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let { name = c.getString(it) } }
                    runCatching { c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) } }
                    runCatching {
                        c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 && !c.isNull(it) }
                            ?.let { modified = c.getLong(it) }
                    }
                }
            }
        }.onFailure { android.util.Log.w("AllFiles", "File info query failed for $uri", it) }
        val finalName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val mime = runCatching { resolver.getType(uri) }.getOrNull()?.takeIf { it != "application/octet-stream" }
            ?: mimeFromName(finalName)
        if (size < 0) {
            size = runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
        }
        return FileFacts(finalName, size, modified, mime)
    }

    fun mimeFromName(name: String): String? {
        val ext = FileTypeDetector.extensionOf(name.lowercase(Locale.ROOT))
        return if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    fun open(uri: Uri): InputStream =
        resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())

    /** Returns true if the file can be opened for reading right now. */
    fun exists(uri: Uri): Boolean = try {
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.toFile().exists()
        else resolver.openFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    fun readHeader(uri: Uri, max: Int = FileTypeDetector.HEADER_SIZE): ByteArray = open(uri).use { input ->
        val buf = ByteArray(max)
        var total = 0
        while (total < max) {
            val n = input.read(buf, total, max - total)
            if (n < 0) break
            total += n
        }
        buf.copyOf(total)
    }

    /** Reads the whole file, refusing files bigger than [limit]. */
    fun readAll(uri: Uri, limit: Long): ByteArray = open(uri).use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw FileTooLargeException(total, limit)
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    /** Copies the file behind [uri] into [target], refusing more than [limit] bytes. */
    fun copyToFile(uri: Uri, target: File, limit: Long = Long.MAX_VALUE) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".part")
        try {
            open(uri).use { input ->
                tmp.outputStream().use { output -> copyLimited(input, output, limit) }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw IOException("Could not move copy into place")
        } finally {
            tmp.delete()
        }
    }

    private fun copyLimited(input: InputStream, output: OutputStream, limit: Long) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw FileTooLargeException(total, limit)
            output.write(buf, 0, n)
        }
    }

    /**
     * May we overwrite the file behind [uri]? Needs a write permission (persisted, or granted for this session)
     * and, for document URIs, a provider that supports writing.
     */
    fun canWrite(uri: Uri): Boolean {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return runCatching { uri.toFile().canWrite() }.getOrDefault(false)
        val granted = context.checkUriPermission(
            uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED ||
            resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!granted) return false
        if (!DocumentsContract.isDocumentUri(context, uri)) return true
        return try {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) (c.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0 else true
            } ?: true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Safely overwrites the file behind [uri]: [writer] writes to a temp file first; only when that fully
     * succeeds is the temp file copied over the original using mode "wt" (truncate), so old bytes never
     * remain at the end of the file.
     */
    fun overwrite(uri: Uri, writer: (OutputStream) -> Unit) {
        val tmp = File.createTempFile("save", ".tmp", context.cacheDir)
        try {
            tmp.outputStream().use(writer)
            ensureSpace(tmp.length())
            if (uri.scheme == ContentResolver.SCHEME_FILE) {
                val target = uri.toFile()
                val staged = File(target.parentFile, target.name + ".saving")
                tmp.copyTo(staged, overwrite = true)
                if (!staged.renameTo(target)) {
                    staged.delete()
                    throw IOException("Could not replace ${target.name}")
                }
                return
            }
            val out = try {
                resolver.openOutputStream(uri, "wt")
            } catch (e: IllegalArgumentException) {
                // A few providers do not understand "wt"; "rwt" also truncates.
                resolver.openOutputStream(uri, "rwt")
            } catch (e: FileNotFoundException) {
                resolver.openOutputStream(uri, "rwt") ?: throw e
            } ?: throw IOException("Cannot write to $uri")
            out.use { o -> tmp.inputStream().use { it.copyTo(o) } }
        } finally {
            tmp.delete()
        }
    }

    /** Writes a fresh file (e.g. one just created with ACTION_CREATE_DOCUMENT). */
    fun writeNew(uri: Uri, writer: (OutputStream) -> Unit) = overwrite(uri, writer)

    /**
     * Overwrites the file behind [uri] with [bytes] and then reads it back to check it. The original content is
     * kept in a backup first; if the file reads back differently (or the write fails half-way), the backup is
     * written back, so the user's file is never left damaged. Throws [SaveCheckException] on a bad read-back.
     */
    fun overwriteChecked(uri: Uri, bytes: ByteArray) {
        val backupDir = File(context.cacheDir, "save-backup").apply { mkdirs() }
        val backup = File.createTempFile("orig", ".bak", backupDir)
        try {
            val hasBackup = try {
                ensureSpace(bytes.size.toLong())
                open(uri).use { input -> backup.outputStream().use { input.copyTo(it) } }
                true
            } catch (e: LowStorageException) {
                throw e
            } catch (e: IOException) {
                false // a new or unreadable file: nothing to protect
            }
            try {
                overwrite(uri) { it.write(bytes) }
            } catch (e: Exception) {
                if (hasBackup) runCatching { restore(uri, backup) }
                throw e
            }
            val same = try {
                open(uri).use { sameAs(it, bytes) }
            } catch (e: IOException) {
                null // some providers can't be read right after writing: can't check, keep what we wrote
            }
            if (same == false) {
                val restored = hasBackup && runCatching { restore(uri, backup) }.isSuccess
                throw SaveCheckException(restored)
            }
        } finally {
            backup.delete()
        }
    }

    private fun restore(uri: Uri, backup: File) {
        overwrite(uri) { out -> backup.inputStream().use { it.copyTo(out) } }
    }

    private fun sameAs(input: InputStream, bytes: ByteArray): Boolean {
        val buf = ByteArray(64 * 1024)
        var pos = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (pos + n > bytes.size) return false
            for (i in 0 until n) if (buf[i] != bytes[pos + i]) return false
            pos += n
        }
        return pos == bytes.size
    }

    /** Copies the original bytes of [source] into [target] (Save as copy without changes). */
    fun copyUri(source: Uri, target: Uri) {
        overwrite(target) { out -> open(source).use { it.copyTo(out) } }
    }

    private fun ensureSpace(bytes: Long) {
        val free = context.cacheDir.usableSpace
        if (free in 0 until bytes + 1_000_000) throw LowStorageException()
    }

    /** A readable location for "Show file location" / "File info". */
    fun describeLocation(uri: Uri, internalStorageLabel: String): String? {
        if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.path
        return try {
            if (!DocumentsContract.isDocumentUri(context, uri)) return null
            val docId = DocumentsContract.getDocumentId(uri)
            when (uri.authority) {
                "com.android.externalstorage.documents" -> {
                    val volume = docId.substringBefore(':')
                    val path = docId.substringAfter(':', "")
                    val root = if (volume.equals("primary", true)) internalStorageLabel else volume
                    "$root/$path".trimEnd('/')
                }
                "com.android.providers.downloads.documents" -> "Download"
                "com.android.providers.media.documents" -> null
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}
