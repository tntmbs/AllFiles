package com.allfiles.app.files.archive

import java.io.File
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One entry of an archive being edited: either an entry of the original archive ([original] is its path there)
 * or a file the user added ([added]). [path] is where it will be in the saved archive.
 */
data class PlanEntry(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modified: Long,
    val original: String? = null,
    val added: File? = null,
) {
    val name: String get() = path.substringAfterLast('/')
    val parent: String get() = if ('/' in path) path.substringBeforeLast('/') else ""
    fun asItem() = ArchiveItem(path, isDirectory, size, modified, encrypted = false)
}

/** Why an edit was refused (shown to the user). */
enum class PlanProblem { NAME_TAKEN, BAD_NAME, TOO_LARGE }

/**
 * The archive's file list with the user's changes (delete, rename, add files, new folders). It never touches the
 * original: [ArchiveWriter] builds a new ZIP from it. Immutable, so undo is just keeping old plans.
 */
class ArchivePlan private constructor(val entries: List<PlanEntry>) {

    private val byPath: Map<String, PlanEntry> = entries.associateBy { it.path }

    fun exists(path: String) = path in byPath

    /** Total size of the files (uncompressed), used to keep the saved archive within memory limits. */
    val totalSize: Long get() = entries.sumOf { if (it.isDirectory) 0L else it.size }

    val fileCount: Int get() = entries.count { !it.isDirectory }

    fun children(dir: String): List<PlanEntry> = entries.filter { it.parent == dir }

    /** Removes a file, or a folder with everything in it. */
    fun delete(path: String): ArchivePlan =
        ArchivePlan(entries.filterNot { it.path == path || it.path.startsWith("$path/") })

    /** Renames a file or folder (everything inside a folder moves with it). */
    fun rename(path: String, newName: String): Result {
        val name = cleanName(newName) ?: return Result(problem = PlanProblem.BAD_NAME)
        val parent = if ('/' in path) path.substringBeforeLast('/') + "/" else ""
        val target = parent + name
        if (target == path) return Result(this)
        if (exists(target)) return Result(problem = PlanProblem.NAME_TAKEN)
        return Result(ArchivePlan(entries.map { e ->
            when {
                e.path == path -> e.copy(path = target)
                e.path.startsWith("$path/") -> e.copy(path = target + e.path.substring(path.length))
                else -> e
            }
        }))
    }

    /** Adds an empty folder inside [dir]. */
    fun newFolder(dir: String, name: String): Result {
        val n = cleanName(name) ?: return Result(problem = PlanProblem.BAD_NAME)
        val path = join(dir, n)
        if (exists(path)) return Result(problem = PlanProblem.NAME_TAKEN)
        return Result(ArchivePlan(entries + PlanEntry(path, true, 0, System.currentTimeMillis())))
    }

    /**
     * Adds a file into [dir]. A name that is already used gets " (2)", " (3)"... so nothing is overwritten.
     * Refused when the archive would become bigger than [maxTotal].
     */
    fun addFile(dir: String, name: String, file: File, maxTotal: Long): Result {
        val n = cleanName(name) ?: "file"
        if (totalSize + file.length() > maxTotal) return Result(problem = PlanProblem.TOO_LARGE)
        var path = join(dir, n)
        var i = 2
        while (exists(path)) {
            val dot = n.lastIndexOf('.')
            val numbered = if (dot > 0) n.substring(0, dot) + " ($i)" + n.substring(dot) else "$n ($i)"
            path = join(dir, numbered)
            i++
        }
        return Result(ArchivePlan(entries + PlanEntry(path, false, file.length(), System.currentTimeMillis(), added = file)))
    }

    /** Gives the file at [path] new content, taken from [file]. */
    fun replace(path: String, file: File, maxTotal: Long): Result {
        val old = byPath[path]?.takeIf { !it.isDirectory } ?: return Result(problem = PlanProblem.BAD_NAME)
        if (totalSize - old.size.coerceAtLeast(0) + file.length() > maxTotal) return Result(problem = PlanProblem.TOO_LARGE)
        return Result(ArchivePlan(entries.map { if (it.path == path) it.copy(size = file.length(), modified = System.currentTimeMillis(), original = null, added = file) else it }))
    }

    data class Result(val plan: ArchivePlan? = null, val problem: PlanProblem? = null)

    companion object {
        fun of(items: List<ArchiveItem>) = ArchivePlan(items.map {
            PlanEntry(it.path, it.isDirectory, it.size, it.modified, original = if (it.isDirectory) null else it.path)
        })

        private fun join(dir: String, name: String) = if (dir.isEmpty()) name else "$dir/$name"

        /** A single file or folder name: no slashes, not "." or "..", not blank. */
        fun cleanName(name: String): String? {
            val n = name.trim()
            if (n.isEmpty() || n == "." || n == ".." || '/' in n || '\\' in n || n.any { it < ' ' }) return null
            return n
        }
    }
}

/** Writes an [ArchivePlan] as a ZIP file. */
object ArchiveWriter {

    /**
     * [readOriginals] must stream the original archive's files: for each original path it calls the given
     * sink, which returns the stream to copy the content to (or null to skip that entry). The streams are
     * closed by [readOriginals] after each entry.
     */
    fun writeZip(
        plan: ArchivePlan,
        out: OutputStream,
        readOriginals: (want: Set<String>, sink: (String) -> OutputStream?) -> Unit,
    ) {
        val zip = ZipOutputStream(out)
        zip.setLevel(6)
        val writtenDirs = HashSet<String>()

        fun dirEntries(path: String) {
            // Each folder gets its own entry, so empty folders survive and other tools show the tree right.
            val parts = path.split('/')
            for (i in 1 until parts.size) {
                val d = parts.subList(0, i).joinToString("/")
                if (writtenDirs.add(d)) {
                    zip.putNextEntry(ZipEntry("$d/"))
                    zip.closeEntry()
                }
            }
        }

        val fromOriginal = plan.entries.filter { it.original != null && !it.isDirectory }.associateBy { it.original!! }
        if (fromOriginal.isNotEmpty()) {
            readOriginals(fromOriginal.keys) { original ->
                val e = fromOriginal[original] ?: return@readOriginals null
                dirEntries(e.path)
                zip.putNextEntry(ZipEntry(e.path).apply { if (e.modified > 0) time = e.modified })
                EntryStream(zip)
            }
        }
        for (e in plan.entries) {
            when {
                e.isDirectory -> { dirEntries(e.path + "/x") }
                e.added != null -> {
                    dirEntries(e.path)
                    zip.putNextEntry(ZipEntry(e.path).apply { time = e.modified })
                    e.added.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        zip.finish()
    }

    /** The files (path -> size) a ZIP holds; used to check a saved archive. */
    fun zipFiles(input: InputStream): Map<String, Long> {
        val files = HashMap<String, Long>()
        ZipInputStream(input).use { z ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                var n = 0L
                while (true) {
                    val r = z.read(buf)
                    if (r < 0) break
                    n += r
                }
                files[e.name] = n
            }
        }
        return files
    }

    /** Lets [ArchiveReader.extract] "close" the stream it was given: that only ends the current ZIP entry. */
    private class EntryStream(private val zip: ZipOutputStream) : FilterOutputStream(zip) {
        override fun write(b: ByteArray, off: Int, len: Int) = zip.write(b, off, len)
        override fun close() = zip.closeEntry()
    }
}
