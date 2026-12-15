package com.allfiles.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// ------------------------------------------------------------------ tags and in-app folders

/** A label like "school" with a colour (ARGB). */
@Entity(tableName = "tags", indices = [Index(value = ["name"], unique = true)])
data class Tag(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: Int,
)

@Entity(tableName = "recent_tags", primaryKeys = ["recent_id", "tag_id"], indices = [Index("tag_id")])
data class RecentTag(
    @ColumnInfo(name = "recent_id") val recentId: Long,
    @ColumnInfo(name = "tag_id") val tagId: Long,
)

/** A folder inside the app for organizing recents (the files themselves don't move). */
@Entity(tableName = "app_folders")
data class AppFolder(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val color: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** A file that needs the fingerprint / phone PIN to open. Keyed by the URI it's opened with. */
@Entity(tableName = "locked_files")
data class LockedFile(
    @PrimaryKey val uri: String,
    @ColumnInfo(name = "locked_at") val lockedAt: Long,
)

@Dao
interface OrganizeDao {
    @Query("SELECT * FROM tags ORDER BY name COLLATE NOCASE")
    fun observeTags(): Flow<List<Tag>>

    @Query("SELECT * FROM tags WHERE name = :name COLLATE NOCASE LIMIT 1")
    suspend fun findTag(name: String): Tag?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTag(tag: Tag): Long

    @Query("UPDATE tags SET name = :name, color = :color WHERE id = :id")
    suspend fun updateTag(id: Long, name: String, color: Int)

    @Query("DELETE FROM tags WHERE id = :id")
    suspend fun deleteTag(id: Long)

    @Query("DELETE FROM recent_tags WHERE tag_id = :tagId")
    suspend fun untagAll(tagId: Long)

    @Query("SELECT * FROM recent_tags")
    fun observeRecentTags(): Flow<List<RecentTag>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addRecentTags(links: List<RecentTag>)

    @Query("DELETE FROM recent_tags WHERE recent_id IN (:recentIds) AND tag_id = :tagId")
    suspend fun removeRecentTag(recentIds: List<Long>, tagId: Long)

    @Query("DELETE FROM recent_tags WHERE recent_id = :recentId")
    suspend fun clearRecentTags(recentId: Long)

    @Query("DELETE FROM recent_tags")
    suspend fun clearAllRecentTags()

    @Query("SELECT * FROM app_folders ORDER BY name COLLATE NOCASE")
    fun observeFolders(): Flow<List<AppFolder>>

    @Insert
    suspend fun insertFolder(folder: AppFolder): Long

    @Query("UPDATE app_folders SET name = :name, color = :color WHERE id = :id")
    suspend fun updateFolder(id: Long, name: String, color: Int)

    @Query("DELETE FROM app_folders WHERE id = :id")
    suspend fun deleteFolder(id: Long)

    @Query("SELECT uri FROM locked_files")
    fun observeLocked(): Flow<List<String>>

    @Query("SELECT uri FROM locked_files")
    suspend fun lockedUris(): List<String>

    @Query("SELECT COUNT(*) FROM locked_files WHERE uri = :uri")
    suspend fun isLocked(uri: String): Int

    @Query("SELECT COUNT(*) FROM locked_files WHERE uri = :uri")
    fun observeIsLocked(uri: String): Flow<Int>

    @Upsert
    suspend fun lock(file: LockedFile)

    @Query("DELETE FROM locked_files WHERE uri = :uri")
    suspend fun unlock(uri: String)
}

// ------------------------------------------------------------------ library: folders the user let the app read

/** A folder (with everything under it) the user allowed the app to read, for search, lists and cleaning. */
@Entity(tableName = "library_roots")
data class LibraryRoot(
    /** The tree URI from "choose a folder". */
    @PrimaryKey val uri: String,
    val name: String,
    @ColumnInfo(name = "added_at") val addedAt: Long,
)

/** One file found in a [LibraryRoot]. */
@Entity(tableName = "indexed_files", indices = [Index(value = ["uri"], unique = true), Index("root_uri"), Index("size")])
data class IndexedFile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Document URI (under the root's tree URI), openable with the root's permission. */
    val uri: String,
    @ColumnInfo(name = "root_uri") val rootUri: String,
    /** Document URI of the folder it's in (to put a file back there after Trash, and for bulk rename). */
    @ColumnInfo(name = "parent_uri") val parentUri: String,
    /** Folder path inside the root, for display ("School/Bio"). */
    val folder: String,
    val name: String,
    val mime: String?,
    /** [com.allfiles.app.files.Kind] name. */
    val kind: String,
    val size: Long,
    val modified: Long,
    /** The provider says it can be deleted / renamed. */
    @ColumnInfo(name = "can_delete") val canDelete: Boolean,
    @ColumnInfo(name = "can_rename") val canRename: Boolean,
    /** [modified] of the version whose text is in [FileText] (0 = text not read yet / not readable). */
    @ColumnInfo(name = "text_of") val textOf: Long = 0,
    /** Scan number that last saw the file; files not seen by a finished scan are removed. */
    val seen: Long = 0,
)

/**
 * Words inside files, for search. rowid = [IndexedFile.id]. [variants] holds extra forms of Hebrew words without
 * their one-letter prefixes (ה, ו, ב, ל, מ, ש, כ), so "בית" also finds "הבית" and "ובבית".
 */
@Fts4(tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "file_text")
data class FileText(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Long,
    val text: String,
    val variants: String,
)

/** A search hit: the file and a short piece of text around the words found. */
data class TextHit(
    val id: Long,
    val uri: String,
    val name: String,
    val folder: String,
    val kind: String,
    val size: Long,
    val modified: Long,
    val snippet: String?,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library_roots ORDER BY name COLLATE NOCASE")
    fun observeRoots(): Flow<List<LibraryRoot>>

    @Query("SELECT * FROM library_roots")
    suspend fun roots(): List<LibraryRoot>

    @Upsert
    suspend fun addRoot(root: LibraryRoot)

    @Query("DELETE FROM library_roots WHERE uri = :uri")
    suspend fun deleteRoot(uri: String)

    @Query("SELECT * FROM indexed_files WHERE root_uri = :rootUri")
    suspend fun filesOf(rootUri: String): List<IndexedFile>

    @Query("SELECT * FROM indexed_files WHERE uri = :uri LIMIT 1")
    suspend fun fileByUri(uri: String): IndexedFile?

    @Query("SELECT * FROM indexed_files WHERE id = :id")
    suspend fun file(id: Long): IndexedFile?

    @Upsert
    suspend fun upsertFile(file: IndexedFile): Long

    @Query("UPDATE indexed_files SET seen = :seen WHERE id IN (:ids)")
    suspend fun markSeen(ids: List<Long>, seen: Long)

    @Query("UPDATE indexed_files SET text_of = :textOf WHERE id = :id")
    suspend fun setTextOf(id: Long, textOf: Long)

    @Query("DELETE FROM indexed_files WHERE root_uri = :rootUri AND seen != :seen")
    suspend fun deleteUnseen(rootUri: String, seen: Long)

    @Query("DELETE FROM indexed_files WHERE root_uri = :rootUri")
    suspend fun deleteFilesOf(rootUri: String)

    @Query("DELETE FROM indexed_files WHERE id = :id")
    suspend fun deleteFile(id: Long)

    @Query("UPDATE indexed_files SET uri = :uri, name = :name WHERE id = :id")
    suspend fun renameFile(id: Long, uri: String, name: String)

    /** Text rows whose file is gone. */
    @Query("DELETE FROM file_text WHERE rowid NOT IN (SELECT id FROM indexed_files)")
    suspend fun deleteOrphanText()

    @Query("DELETE FROM file_text WHERE rowid = :id")
    suspend fun deleteText(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertText(text: FileText)

    @Query("SELECT * FROM indexed_files WHERE kind IN (:kinds) ORDER BY modified DESC LIMIT :limit")
    fun observeOfKinds(kinds: List<String>, limit: Int): Flow<List<IndexedFile>>

    @Query("SELECT * FROM indexed_files ORDER BY size DESC LIMIT :limit")
    fun observeBiggest(limit: Int): Flow<List<IndexedFile>>

    @Query("SELECT COUNT(*) FROM indexed_files")
    fun observeCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(size), 0) FROM indexed_files")
    fun observeTotalSize(): Flow<Long>

    @Query("SELECT * FROM indexed_files WHERE name LIKE '%' || :q || '%' ESCAPE '\\' ORDER BY modified DESC LIMIT :limit")
    suspend fun searchNames(q: String, limit: Int): List<IndexedFile>

    @Query(
        """
        SELECT f.id, f.uri, f.name, f.folder, f.kind, f.size, f.modified,
               snippet(file_text, '[', ']', '…', 0, 14) AS snippet
        FROM file_text JOIN indexed_files f ON f.id = file_text.rowid
        WHERE file_text MATCH :match
        ORDER BY f.modified DESC
        LIMIT :limit
        """,
    )
    suspend fun searchText(match: String, limit: Int): List<TextHit>
}

// ------------------------------------------------------------------ Trash

/** A file moved to the in-app Trash. Its bytes are in [path]; it's deleted for good after 30 days. */
@Entity(tableName = "trash")
data class TrashItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "original_uri") val originalUri: String,
    /** Folder to put it back in (a document URI under a library root), or null: ask where. */
    @ColumnInfo(name = "parent_uri") val parentUri: String?,
    /** Where it was, for display. */
    val location: String,
    val mime: String?,
    val kind: String,
    val size: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long,
    val path: String,
)

@Dao
interface TrashDao {
    @Query("SELECT * FROM trash ORDER BY deleted_at DESC")
    fun observe(): Flow<List<TrashItem>>

    @Query("SELECT * FROM trash")
    suspend fun all(): List<TrashItem>

    @Query("SELECT * FROM trash WHERE id = :id")
    suspend fun get(id: Long): TrashItem?

    @Insert
    suspend fun insert(item: TrashItem): Long

    @Query("DELETE FROM trash WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM trash WHERE deleted_at < :before")
    suspend fun olderThan(before: Long): List<TrashItem>
}

// ------------------------------------------------------------------ Secret folder

/** A file kept encrypted in the secret folder ([path] is the encrypted file in the app's private storage). */
@Entity(tableName = "vault")
data class VaultItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val mime: String?,
    val kind: String,
    val size: Long,
    @ColumnInfo(name = "added_at") val addedAt: Long,
    val path: String,
)

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault ORDER BY name COLLATE NOCASE")
    fun observe(): Flow<List<VaultItem>>

    @Query("SELECT * FROM vault WHERE id = :id")
    suspend fun get(id: Long): VaultItem?

    @Insert
    suspend fun insert(item: VaultItem): Long

    @Query("UPDATE vault SET size = :size WHERE id = :id")
    suspend fun updateSize(id: Long, size: Long)

    @Query("UPDATE vault SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM vault WHERE id = :id")
    suspend fun delete(id: Long)
}
