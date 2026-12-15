package com.allfiles.app.data

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.util.Log
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.allfiles.app.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Why a file couldn't go to the Trash. */
enum class TrashProblem { CANT_DELETE, NO_SPACE, FAILED }

class TrashException(val problem: TrashProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/** Something that can be moved to the Trash: a file in a library folder or a picked recent. */
data class TrashSource(
    val uri: Uri,
    val name: String,
    val mime: String?,
    val kind: String,
    val size: Long,
    /** Folder to put it back in, when known (library files). */
    val parentUri: Uri?,
    val location: String,
)

/**
 * The Trash: a deleted file's bytes are kept in the app's private storage for [KEEP_DAYS] days and can be put back,
 * then they're deleted for good. A file is only deleted from its folder after its copy is safely written and
 * checked, so nothing is lost if something fails halfway.
 */
class TrashRepository(private val context: Context, private val dao: TrashDao) {
    private val dir = File(context.filesDir, "trash")

    fun observe(): Flow<List<TrashItem>> = dao.observe()

    /** Free space needed to keep a copy of [bytes] (plus a margin so the phone doesn't run out). */
    fun hasRoomFor(bytes: Long): Boolean = runCatching {
        StatFs(context.filesDir.path).availableBytes > bytes + SPACE_MARGIN
    }.getOrDefault(false)

    /** Moves a file to the Trash. Throws [TrashException]. */
    suspend fun moveToTrash(src: TrashSource): Long = withContext(Dispatchers.IO) {
        if (!hasRoomFor(src.size)) throw TrashException(TrashProblem.NO_SPACE)
        val target = File(File(dir, UUID.randomUUID().toString()), safeName(src.name))
        target.parentFile?.mkdirs()
        try {
            context.contentResolver.openInputStream(src.uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
            if (src.size > 0 && target.length() != src.size) throw TrashException(TrashProblem.FAILED)
        } catch (e: TrashException) {
            target.parentFile?.deleteRecursively(); throw e
        } catch (e: Exception) {
            target.parentFile?.deleteRecursively(); throw TrashException(TrashProblem.FAILED, e)
        }
        val deleted = runCatching { DocumentsContract.deleteDocument(context.contentResolver, src.uri) }
            .onFailure { Log.w("AllFiles", "Trash: couldn't delete ${src.name}", it) }
            .getOrDefault(false)
        if (!deleted) {
            target.parentFile?.deleteRecursively()
            throw TrashException(TrashProblem.CANT_DELETE)
        }
        dao.insert(
            TrashItem(
                name = src.name, originalUri = src.uri.toString(), parentUri = src.parentUri?.toString(),
                location = src.location, mime = src.mime, kind = src.kind, size = target.length(),
                deletedAt = System.currentTimeMillis(), path = target.absolutePath,
            ),
        )
    }

    /** Deletes a file for good, without the Trash (used when there's no room for a copy). */
    suspend fun deleteForGood(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
    }

    /**
     * Puts a file back in its folder. Returns the new document URI, or null when the folder can't be reached
     * (then the caller asks where to save it and calls [restoreTo]).
     */
    suspend fun restore(item: TrashItem): Uri? = withContext(Dispatchers.IO) {
        val parent = item.parentUri?.toUri() ?: return@withContext null
        val created = runCatching {
            DocumentsContract.createDocument(context.contentResolver, parent, item.mime ?: "application/octet-stream", item.name)
        }.getOrNull() ?: return@withContext null
        try {
            restoreTo(item, created)
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, created) } // no half-written file
            throw e
        }
        created
    }

    /** Writes a Trash item to [target] (a new document), then removes it from the Trash. */
    suspend fun restoreTo(item: TrashItem, target: Uri) = withContext(Dispatchers.IO) {
        val file = File(item.path)
        context.contentResolver.openOutputStream(target, "wt")!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        // Check it arrived complete before the Trash copy goes.
        val written = context.appContainer.fileAccess.facts(target).size
        if (written >= 0 && written != file.length()) error("restore incomplete")
        purge(item)
    }

    suspend fun purge(item: TrashItem) = withContext(Dispatchers.IO) {
        val f = File(item.path)
        if (f.absolutePath.startsWith(dir.absolutePath)) f.parentFile?.deleteRecursively()
        dao.delete(item.id)
    }

    suspend fun emptyTrash() = withContext(Dispatchers.IO) { dao.all().forEach { purge(it) } }

    /** Deletes items older than [KEEP_DAYS] days, and stray files left by an interrupted move. */
    suspend fun purgeOld() = withContext(Dispatchers.IO) {
        val before = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(KEEP_DAYS.toLong())
        dao.olderThan(before).forEach { purge(it) }
        val known = dao.all().map { File(it.path).parentFile?.absolutePath }.toSet()
        dir.listFiles()?.forEach { if (it.absolutePath !in known && System.currentTimeMillis() - it.lastModified() > 3_600_000) it.deleteRecursively() }
    }

    /** Days left before an item is deleted for good. */
    fun daysLeft(item: TrashItem): Int {
        val left = item.deletedAt + TimeUnit.DAYS.toMillis(KEEP_DAYS.toLong()) - System.currentTimeMillis()
        return maxOf(0, ((left + TimeUnit.DAYS.toMillis(1) - 1) / TimeUnit.DAYS.toMillis(1)).toInt())
    }

    private fun safeName(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").take(150).ifBlank { "file" }

    companion object {
        const val KEEP_DAYS = 30
        private const val SPACE_MARGIN = 200L * 1024 * 1024
    }
}

/** Empties Trash items older than 30 days, once a day. */
class TrashWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { applicationContext.appContainer.trash.purgeOld() }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "trash-purge", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<TrashWorker>(1, TimeUnit.DAYS).build(),
            )
        }
    }
}
