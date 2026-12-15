package com.allfiles.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.allfiles.app.appContainer
import com.allfiles.app.files.FileTypeDetector
import com.allfiles.app.files.Kind
import com.allfiles.app.files.TextExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** What the background scan is doing, for the screens that show it. */
data class IndexProgress(val running: Boolean = false, val files: Int = 0, val read: Int = 0)

/**
 * The folders the user let AllFiles read ("library"), and the list of files in them with their words, kept up
 * to date by [LibraryIndexWorker]. Used for the type lists, search inside files, smart lists and the cleaner.
 * Locked files and the secret folder are never searched or listed here.
 */
class LibraryRepository(private val context: Context, private val dao: LibraryDao, private val organize: OrganizeDao) {
    private val _progress = MutableStateFlow(IndexProgress())
    val progress: StateFlow<IndexProgress> = _progress.asStateFlow()

    fun observeRoots(): Flow<List<LibraryRoot>> = dao.observeRoots()
    suspend fun roots() = dao.roots()
    fun observeOfKinds(kinds: Set<Kind>, limit: Int = 2000) = dao.observeOfKinds(kinds.map { it.name }, limit)
    fun observeBiggest(limit: Int = 300) = dao.observeBiggest(limit)
    fun observeCount() = dao.observeCount()
    fun observeTotalSize() = dao.observeTotalSize()

    /** Adds a folder picked with "choose a folder" (OpenDocumentTree). */
    suspend fun addRoot(tree: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(tree, flags) }
            .onFailure { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        dao.addRoot(LibraryRoot(tree.toString(), rootName(tree), System.currentTimeMillis()))
        LibraryIndexWorker.runNow(context)
    }

    suspend fun removeRoot(root: LibraryRoot) = withContext(Dispatchers.IO) {
        dao.deleteRoot(root.uri)
        dao.deleteFilesOf(root.uri)
        dao.deleteOrphanText()
        // Keep the permission if a recent still uses a file under it? Recents keep their own permission when
        // picked; files opened from the library lose access, which the recents list shows as "not found".
        val tree = root.uri.toUri()
        context.contentResolver.persistedUriPermissions.filter { it.uri == tree }.forEach { p ->
            var f = 0
            if (p.isReadPermission) f = f or Intent.FLAG_GRANT_READ_URI_PERMISSION
            if (p.isWritePermission) f = f or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.releasePersistableUriPermission(tree, f) }
        }
    }

    private fun rootName(tree: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return tree.lastPathSegment ?: "?"
        // "primary:Documents/School" → "Documents/School"; "primary:" → internal storage.
        val path = docId.substringAfter(':', docId)
        return path.ifBlank { docId.substringBefore(':') }
    }

    /** Files whose name contains [q] (not locked). */
    suspend fun searchNames(q: String, limit: Int = 100): List<IndexedFile> {
        val escaped = q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        if (escaped.isEmpty()) return emptyList()
        val locked = organize.lockedUris().toSet()
        return dao.searchNames(escaped, limit).filter { it.uri !in locked }
    }

    /** Files containing the words (not locked). */
    suspend fun searchText(q: String, limit: Int = 200): List<TextHit> {
        val match = TextExtractor.matchQuery(q) ?: return emptyList()
        val locked = organize.lockedUris().toSet()
        return runCatching { dao.searchText(match, limit) }
            .onFailure { Log.w("AllFiles", "Search failed for $match", it) }
            .getOrDefault(emptyList())
            .filter { it.uri !in locked }
    }

    suspend fun fileByUri(uri: String) = dao.fileByUri(uri)

    suspend fun forget(id: Long) {
        dao.deleteFile(id)
        dao.deleteText(id)
    }

    suspend fun renamed(id: Long, uri: String, name: String) = dao.renameFile(id, uri, name)

    // ---------------------------------------------------------------- scanning

    /** Scans every root: file list first (quick), then the words of new or changed files. */
    suspend fun scan() = withContext(Dispatchers.IO) {
        if (_progress.value.running) return@withContext
        _progress.value = IndexProgress(running = true)
        try {
            val locked = organize.lockedUris().toSet()
            val scanId = System.currentTimeMillis()
            var count = 0
            for (root in dao.roots()) {
                count += scanRoot(root, scanId) { n -> _progress.value = _progress.value.copy(files = count + n) }
            }
            dao.deleteOrphanText()
            readTexts(locked)
        } finally {
            _progress.value = _progress.value.copy(running = false)
        }
    }

    private suspend fun scanRoot(root: LibraryRoot, scanId: Long, onCount: (Int) -> Unit): Int {
        val tree = root.uri.toUri()
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return 0
        val existing = dao.filesOf(root.uri).associateBy { it.uri }
        val seenIds = ArrayList<Long>()
        var count = 0
        // Breadth-first walk; (document id, folder path).
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "")
        var complete = true
        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (dirId, path) = queue.removeFirst()
            val dirUri = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
            val cursor = try {
                context.contentResolver.query(children, PROJECTION, null, null, null)
            } catch (e: Exception) {
                Log.w("AllFiles", "Library: can't list ${root.name}/$path", e)
                complete = false
                null
            } ?: continue
            cursor.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2)
                    if (name.startsWith(".")) continue // hidden files and folders
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (path.isEmpty() && name == "Android") continue // apps' private data
                        queue.add(id to (if (path.isEmpty()) name else "$path/$name"))
                        continue
                    }
                    val size = if (c.isNull(3)) 0L else c.getLong(3)
                    val modified = if (c.isNull(4)) 0L else c.getLong(4)
                    val flags = if (c.isNull(5)) 0 else c.getInt(5)
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()
                    val kind = FileTypeDetector.detect(name, mime, ByteArray(0)).kind
                    val old = existing[uri]
                    val changed = old == null || old.size != size || old.modified != modified || old.name != name
                    val rowId = if (changed) {
                        val file = IndexedFile(
                            id = old?.id ?: 0,
                            uri = uri,
                            rootUri = root.uri,
                            parentUri = dirUri.toString(),
                            folder = path,
                            name = name,
                            mime = mime,
                            kind = kind.name,
                            size = size,
                            modified = modified,
                            canDelete = flags and DocumentsContract.Document.FLAG_SUPPORTS_DELETE != 0,
                            canRename = flags and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0,
                            textOf = if (old != null && old.modified == modified && old.size == size) old.textOf else 0,
                            seen = scanId,
                        )
                        dao.upsertFile(file).takeIf { it > 0 } ?: old?.id ?: dao.fileByUri(uri)?.id
                    } else {
                        old.id
                    }
                    rowId?.let { seenIds.add(it) }
                    count++
                    if (count % 200 == 0) onCount(count)
                    if (count >= MAX_FILES_PER_ROOT) { queue.clear(); break }
                }
            }
        }
        seenIds.chunked(500).forEach { dao.markSeen(it, scanId) }
        // Only forget missing files after a full walk, so a folder that failed to list doesn't lose its files.
        if (complete) dao.deleteUnseen(root.uri, scanId)
        onCount(count)
        return count
    }

    private suspend fun readTexts(locked: Set<String>) {
        var read = 0
        for (root in dao.roots()) {
            for (f in dao.filesOf(root.uri)) {
                currentCoroutineContext().ensureActive()
                val kind = runCatching { Kind.valueOf(f.kind) }.getOrDefault(Kind.UNKNOWN)
                val version = f.modified.takeIf { it != 0L } ?: 1L
                if (f.uri in locked || !TextExtractor.canRead(kind) || f.textOf == version) continue
                if (f.size > TextExtractor.MAX_FILE_BYTES) { dao.setTextOf(f.id, version); continue }
                val bytes = runCatching { context.appContainer.fileAccess.readAll(f.uri.toUri(), TextExtractor.MAX_FILE_BYTES) }.getOrNull()
                val text = bytes?.let { TextExtractor.extract(kind, it, ::pdfText) }
                if (text != null) {
                    val normal = TextExtractor.normalize(text)
                    dao.insertText(FileText(f.id, normal, TextExtractor.hebrewVariants(normal)))
                } else {
                    dao.deleteText(f.id)
                }
                // Remember this version was read even when it had no text, so it isn't read again and again.
                dao.setTextOf(f.id, version)
                read++
                _progress.value = _progress.value.copy(read = read)
            }
        }
    }

    private fun pdfText(bytes: ByteArray): String? {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
        return com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            if (doc.isEncrypted) return null
            val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
            stripper.endPage = minOf(doc.numberOfPages, 300)
            stripper.getText(doc)
        }
    }

    companion object {
        const val MAX_FILES_PER_ROOT = 30_000
        private val PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
        )
    }
}

/** Keeps the library's file list and words up to date: when the app starts, twice a day, and after changes. */
class LibraryIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            applicationContext.appContainer.library.scan()
            Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("AllFiles", "Library scan failed", e)
            Result.success() // try again next time
        }
    }

    companion object {
        private const val NOW = "library-scan-now"
        private const val PERIODIC = "library-scan"

        /** Scans now; [restart] stops a scan in progress first (after folders were added or removed). */
        fun runNow(context: Context, restart: Boolean = true) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NOW, if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<LibraryIndexWorker>().build(),
            )
        }

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<LibraryIndexWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
            runNow(context, restart = false)
        }
    }
}
