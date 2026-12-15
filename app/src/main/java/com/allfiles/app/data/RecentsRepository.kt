package com.allfiles.app.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.allfiles.app.files.FileAccess
import com.allfiles.app.files.FileTooLargeException
import com.allfiles.app.files.FileType
import com.allfiles.app.files.FileTypeDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** How a recent can be reopened right now. */
enum class Availability { AVAILABLE, MISSING, REOPEN_FROM_ORIGINAL_APP }

/**
 * Temporary permissions that only last while this app process lives (files received from other apps).
 * Key = recent id.
 */
object SessionGrants {
    /** Originals we may overwrite during this session (the sending app granted write permission). */
    val writableOriginals = ConcurrentHashMap<Long, Uri>()

    /** Originals we may read during this session (used for files too big to copy). */
    val readableOriginals = ConcurrentHashMap<Long, Uri>()
}

class RecentsRepository(
    private val context: Context,
    private val dao: RecentDao,
    private val access: FileAccess,
    private val organize: OrganizeDao? = null,
) {
    private val copiesDir = File(context.filesDir, "copies")

    fun observe(): Flow<List<RecentFile>> = dao.observeAll()

    suspend fun get(id: Long): RecentFile? = dao.get(id)

    suspend fun touch(id: Long) = dao.touch(id, System.currentTimeMillis())

    suspend fun updateSize(id: Long, size: Long, modifiedAt: Long) = dao.updateSize(id, size, modifiedAt)

    /**
     * Adds a file picked with ACTION_OPEN_DOCUMENT (or opened from a library folder). Returns the recent id.
     * [hidden]: private mode, see [RecentFile.hidden]. A file that's already in Recents stays as it is.
     */
    suspend fun addPicked(uri: Uri, hidden: Boolean = false): Long = withContext(Dispatchers.IO) {
        val existing = dao.findByUri(uri.toString())
        if (hidden && existing != null && !existing.hidden) return@withContext existing.id
        if (!hidden) takePersistablePermission(uri)
        val facts = access.facts(uri)
        val type = detect(uri, facts.name, facts.mimeType)
        val recent = RecentFile(
            id = existing?.id ?: 0,
            uri = uri.toString(),
            source = RecentSource.PICKED,
            name = facts.name,
            mimeType = facts.mimeType,
            kind = type.kind.name,
            extension = type.extension,
            size = facts.size,
            modifiedAt = facts.modifiedAt,
            lastOpened = System.currentTimeMillis(),
            favorite = existing?.favorite ?: false,
            folderId = existing?.folderId,
            hidden = hidden,
        )
        upsertReturningId(recent).also { if (!hidden) dropDuplicatesOf(it) }
    }

    /** Removes what private mode left behind (called when the app starts). */
    suspend fun dropHidden() = withContext(Dispatchers.IO) { dao.getHidden().forEach { remove(it) } }

    suspend fun setFavorite(id: Long, favorite: Boolean) = dao.setFavorite(id, favorite)
    suspend fun setFolder(ids: List<Long>, folderId: Long?) = dao.setFolder(ids, folderId)

    /** After a rename on disk: the recent follows the file. */
    suspend fun renamed(id: Long, uri: String, name: String) = dao.moveTo(id, uri, name)

    private fun takePersistablePermission(uri: Uri) {
        val resolver = context.contentResolver
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            // The picker only granted read access.
            runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    /**
     * Adds a file that came from another app (ACTION_VIEW / ACTION_SEND). Files up to [MAX_COPY_BYTES] are copied
     * into our storage so the recent keeps working later; bigger ones only work while the permission lasts.
     */
    suspend fun addIncoming(uri: Uri, intentFlags: Int): Long = withContext(Dispatchers.IO) {
        // Our own FileProvider / file URIs (e.g. a file opened from inside an archive later) are treated as picked.
        if (uri.scheme == ContentResolver.SCHEME_FILE && uri.path?.startsWith(context.filesDir.path) == true) {
            return@withContext addOwnFile(File(uri.path!!))
        }
        val facts = access.facts(uri)
        val type = detect(uri, facts.name, facts.mimeType)
        val writable = (intentFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0 && access.canWrite(uri)

        val existing = dao.findByOriginal(uri.toString(), facts.name)
        val recentId: Long
        if (facts.size in 0..MAX_COPY_BYTES || facts.size < 0) {
            val copy = existing?.copyPath?.let { File(it) } ?: newCopyFile(facts.name)
            try {
                access.copyToFile(uri, copy, MAX_COPY_BYTES)
            } catch (e: FileTooLargeException) {
                copy.delete()
                return@withContext addIncomingNoCopy(uri, facts.name, facts.mimeType, type, e.size, facts.modifiedAt, existing, writable)
            }
            val recent = RecentFile(
                id = existing?.id ?: 0,
                uri = Uri.fromFile(copy).toString(),
                originalUri = uri.toString(),
                source = RecentSource.INCOMING_COPY,
                name = facts.name,
                mimeType = facts.mimeType,
                kind = type.kind.name,
                extension = type.extension,
                size = copy.length(),
                modifiedAt = facts.modifiedAt.takeIf { it > 0 } ?: System.currentTimeMillis(),
                lastOpened = System.currentTimeMillis(),
                copyPath = copy.absolutePath,
                favorite = existing?.favorite ?: false,
                folderId = existing?.folderId,
            )
            recentId = upsertReturningId(recent)
            enforceCopyCap(keep = copy)
            dropDuplicatesOf(recentId)
        } else {
            recentId = addIncomingNoCopy(uri, facts.name, facts.mimeType, type, facts.size, facts.modifiedAt, existing, writable)
        }
        SessionGrants.readableOriginals[recentId] = uri
        if (writable) SessionGrants.writableOriginals[recentId] = uri else SessionGrants.writableOriginals.remove(recentId)
        recentId
    }

    private suspend fun addIncomingNoCopy(
        uri: Uri, name: String, mime: String?, type: FileType, size: Long, modified: Long,
        existing: RecentFile?, writable: Boolean,
    ): Long {
        existing?.copyPath?.let { deleteCopy(it) }
        val recent = RecentFile(
            id = existing?.id ?: 0,
            uri = uri.toString(),
            originalUri = uri.toString(),
            source = RecentSource.INCOMING_NO_COPY,
            name = name,
            mimeType = mime,
            kind = type.kind.name,
            extension = type.extension,
            size = size,
            modifiedAt = modified,
            lastOpened = System.currentTimeMillis(),
            favorite = existing?.favorite ?: false,
            folderId = existing?.folderId,
        )
        val id = upsertReturningId(recent)
        SessionGrants.readableOriginals[id] = uri
        if (writable) SessionGrants.writableOriginals[id] = uri
        return id
    }

    /** Adds a file that already lives in our own storage (e.g. extracted from an archive). [hidden]: never listed. */
    suspend fun addOwnFile(file: File, hidden: Boolean = false): Long = withContext(Dispatchers.IO) {
        val uri = Uri.fromFile(file)
        val mime = access.mimeFromName(file.name)
        val type = detect(uri, file.name, mime)
        val existing = dao.findByUri(uri.toString())
        upsertReturningId(
            RecentFile(
                id = existing?.id ?: 0,
                uri = uri.toString(),
                source = RecentSource.INCOMING_COPY,
                name = file.name,
                mimeType = mime,
                kind = type.kind.name,
                extension = type.extension,
                size = file.length(),
                modifiedAt = file.lastModified(),
                lastOpened = System.currentTimeMillis(),
                copyPath = file.absolutePath,
                favorite = existing?.favorite ?: false,
                folderId = existing?.folderId,
                hidden = hidden,
            ),
        )
    }

    /**
     * The same file opened two ways (picked in the app, and later sent from WhatsApp or "Open with") used to show up
     * twice, sometimes under two names (WhatsApp renames files to e.g. DOC-20241203-WA0012.pptx). Older recents with
     * exactly the same bytes are removed, whatever their name; the newest one stays and keeps the better name.
     * Files that differ in any byte (for example an edited copy) are never merged. Never fails the open.
     */
    private suspend fun dropDuplicatesOf(keepId: Long) {
        try {
            val keep = dao.get(keepId) ?: return
            // A file we can only read this session must not replace one that keeps working later.
            if (keep.source == RecentSource.INCOMING_NO_COPY || keep.size <= 0 || keep.size > MAX_COPY_BYTES) return
            var name = keep.name
            for (other in dao.findSameSize(keep.size, keepId)) {
                val same = runCatching {
                    access.open(keep.uri.toUri()).use { a -> access.open(other.uri.toUri()).use { b -> sameBytes(a, b) } }
                }.getOrDefault(false)
                if (same) {
                    name = betterName(name, other.name)
                    remove(other)
                }
            }
            if (name != keep.name) dao.rename(keepId, name)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("AllFiles", "Couldn't check recents for duplicates", e)
        }
    }

    private suspend fun upsertReturningId(recent: RecentFile): Long {
        val rowId = dao.upsert(recent)
        // Upsert returns -1 when it updated an existing row.
        return if (rowId > 0) rowId else recent.id.takeIf { it > 0 } ?: dao.findByUri(recent.uri)?.id ?: rowId
    }

    private fun detect(uri: Uri, name: String, mime: String?): FileType {
        val header = runCatching { access.readHeader(uri) }.getOrDefault(ByteArray(0))
        return FileTypeDetector.detect(name, mime, header)
    }

    private fun newCopyFile(name: String): File {
        var safe = name.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").ifBlank { "file" }
        // Android limits a file name to 255 bytes (a Hebrew letter takes 2): shorten long names, keep the extension.
        if (safe.toByteArray().size > 200) {
            val dot = safe.lastIndexOf('.')
            val ext = if (dot > 0 && safe.length - dot <= 10) safe.substring(dot) else ""
            safe = safe.removeSuffix(ext).take(80) + ext
        }
        return File(File(copiesDir, UUID.randomUUID().toString()), safe)
    }

    private fun deleteCopy(path: String) {
        val f = File(path)
        // Only ever delete inside our copies folder.
        if (!f.absolutePath.startsWith(copiesDir.absolutePath)) return
        f.delete()
        f.parentFile?.takeIf { it != copiesDir && it.listFiles().isNullOrEmpty() }?.delete()
    }

    /** Keeps total copy storage under [MAX_TOTAL_COPY_BYTES], deleting the oldest copies first. */
    private fun enforceCopyCap(keep: File) {
        val files = copiesDir.walkTopDown().filter { it.isFile }.toMutableList()
        var total = files.sumOf { it.length() }
        if (total <= MAX_TOTAL_COPY_BYTES) return
        files.sortBy { it.lastModified() }
        for (f in files) {
            if (total <= MAX_TOTAL_COPY_BYTES) break
            if (f == keep) continue
            total -= f.length()
            deleteCopy(f.absolutePath)
        }
    }

    suspend fun remove(recent: RecentFile) = withContext(Dispatchers.IO) {
        dao.delete(recent.id)
        organize?.clearRecentTags(recent.id)
        recent.copyPath?.let { deleteCopy(it) }
        java.io.File(java.io.File(context.filesDir, "chat"), "${recent.id}.json").delete() // its AI chat
        com.allfiles.app.ui.file.ChatSessions.drop(recent.id)
        SessionGrants.writableOriginals.remove(recent.id)
        SessionGrants.readableOriginals.remove(recent.id)
        if (recent.source == RecentSource.PICKED) releasePermission(recent.uri.toUri())
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        val all = dao.getAll()
        dao.deleteAll()
        organize?.clearAllRecentTags()
        copiesDir.deleteRecursively()
        java.io.File(context.filesDir, "chat").deleteRecursively() // the AI chats
        com.allfiles.app.ui.file.ChatSessions.dropAll()
        SessionGrants.writableOriginals.clear()
        SessionGrants.readableOriginals.clear()
        all.filter { it.source == RecentSource.PICKED }.forEach { releasePermission(it.uri.toUri()) }
    }

    private fun releasePermission(uri: Uri) {
        val resolver = context.contentResolver
        resolver.persistedUriPermissions.filter { it.uri == uri }.forEach { p ->
            var flags = 0
            if (p.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (p.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { resolver.releasePersistableUriPermission(uri, flags) }
        }
    }

    /** Checks (on a background thread) whether a recent can still be opened. */
    suspend fun availability(recent: RecentFile): Availability = withContext(Dispatchers.IO) {
        when (recent.source) {
            RecentSource.PICKED -> if (access.exists(recent.uri.toUri())) Availability.AVAILABLE else Availability.MISSING
            RecentSource.INCOMING_COPY ->
                if (recent.copyPath != null && File(recent.copyPath).exists()) Availability.AVAILABLE else Availability.MISSING
            RecentSource.INCOMING_NO_COPY ->
                if (SessionGrants.readableOriginals.containsKey(recent.id) && access.exists(recent.uri.toUri())) {
                    Availability.AVAILABLE
                } else {
                    Availability.REOPEN_FROM_ORIGINAL_APP
                }
        }
    }

    companion object {
        const val MAX_COPY_BYTES = 100L * 1024 * 1024
        const val MAX_TOTAL_COPY_BYTES = 500L * 1024 * 1024
    }
}
