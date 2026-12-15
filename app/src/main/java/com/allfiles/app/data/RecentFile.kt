package com.allfiles.app.data

import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Where a recent came from; decides how it can be reopened and saved. */
enum class RecentSource {
    /** Picked with the system picker; we hold a persistable permission on [RecentFile.uri]. */
    PICKED,

    /** Received from another app; [RecentFile.uri] points at our own copy, [RecentFile.originalUri] at the original. */
    INCOMING_COPY,

    /** Received from another app but too big to copy; only reopenable while the temporary permission lasts. */
    INCOMING_NO_COPY,
}

@Entity(tableName = "recents", indices = [Index(value = ["uri"], unique = true)])
data class RecentFile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The URI we open: a picked content:// URI, a file:// URI of our copy, or a temporary URI. */
    val uri: String,
    @ColumnInfo(name = "original_uri") val originalUri: String? = null,
    val source: RecentSource,
    val name: String,
    @ColumnInfo(name = "mime_type") val mimeType: String?,
    /** [com.allfiles.app.files.Kind] name, stored so the list can show the right icon without reading the file. */
    val kind: String,
    val extension: String,
    val size: Long,
    /** The file's own modification date (0 if unknown). */
    @ColumnInfo(name = "modified_at") val modifiedAt: Long,
    @ColumnInfo(name = "last_opened") val lastOpened: Long,
    /** Absolute path of our copy (INCOMING_COPY only). */
    @ColumnInfo(name = "copy_path") val copyPath: String? = null,
    /** Starred: shown at the top. */
    @ColumnInfo(defaultValue = "0") val favorite: Boolean = false,
    /** The in-app folder it's filed in (see [AppFolder]), or null. */
    @ColumnInfo(name = "folder_id") val folderId: Long? = null,
    /** Opened in private mode: never listed, searched or suggested, and removed when the app starts again. */
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
)

@Dao
interface RecentDao {
    @Query("SELECT * FROM recents WHERE hidden = 0 ORDER BY last_opened DESC")
    fun observeAll(): Flow<List<RecentFile>>

    @Query("SELECT * FROM recents ORDER BY last_opened DESC")
    suspend fun getAll(): List<RecentFile>

    @Query("SELECT * FROM recents WHERE hidden = 1")
    suspend fun getHidden(): List<RecentFile>

    @Query("UPDATE recents SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE recents SET folder_id = :folderId WHERE id IN (:ids)")
    suspend fun setFolder(ids: List<Long>, folderId: Long?)

    @Query("UPDATE recents SET folder_id = NULL WHERE folder_id = :folderId")
    suspend fun clearFolder(folderId: Long)

    @Query("UPDATE recents SET uri = :uri, name = :name WHERE id = :id")
    suspend fun moveTo(id: Long, uri: String, name: String)

    @Query("SELECT * FROM recents WHERE id = :id")
    suspend fun get(id: Long): RecentFile?

    @Query("SELECT * FROM recents WHERE uri = :uri LIMIT 1")
    suspend fun findByUri(uri: String): RecentFile?

    @Query("SELECT * FROM recents WHERE original_uri = :originalUri AND name = :name LIMIT 1")
    suspend fun findByOriginal(originalUri: String, name: String): RecentFile?

    /** Other recents that may be the same file reached another way (checked byte by byte before merging). */
    @Query("SELECT * FROM recents WHERE size = :size AND id != :exceptId")
    suspend fun findSameSize(size: Long, exceptId: Long): List<RecentFile>

    @Query("UPDATE recents SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Upsert
    suspend fun upsert(recent: RecentFile): Long

    @Query("UPDATE recents SET last_opened = :time WHERE id = :id")
    suspend fun touch(id: Long, time: Long)

    @Query("UPDATE recents SET size = :size, modified_at = :modifiedAt WHERE id = :id")
    suspend fun updateSize(id: Long, size: Long, modifiedAt: Long)

    @Query("DELETE FROM recents WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM recents")
    suspend fun deleteAll()
}

@Database(
    entities = [
        RecentFile::class, Tag::class, RecentTag::class, AppFolder::class, LockedFile::class,
        LibraryRoot::class, IndexedFile::class, FileText::class, TrashItem::class, VaultItem::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recentDao(): RecentDao
    abstract fun organizeDao(): OrganizeDao
    abstract fun libraryDao(): LibraryDao
    abstract fun trashDao(): TrashDao
    abstract fun vaultDao(): VaultDao
}
