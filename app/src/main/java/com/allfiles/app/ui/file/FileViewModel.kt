package com.allfiles.app.ui.file

import android.app.Application
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.RecentFile
import com.allfiles.app.data.RecentSource
import com.allfiles.app.data.SessionGrants
import com.allfiles.app.files.FileFacts
import com.allfiles.app.files.FileType
import com.allfiles.app.files.FileTypeDetector
import com.allfiles.app.files.Group
import com.allfiles.app.files.Kind
import com.allfiles.app.files.LowStorageException
import com.allfiles.app.files.SaveCheckException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileNotFoundException

/** How the user asked to open the file. */
enum class OpenMode { AUTO, TEXT, HEX }

/** Which viewer shows the file. */
enum class Viewer {
    TEXT, TABLE, HEX, PDF, DOCUMENT, SHEET, SLIDES, IMAGE, MEDIA, ARCHIVE, DATABASE, EPUB, CONTACTS, CALENDAR, FONT,
    CANT_OPEN, COMING_SOON,
}

/** Where "Save" writes. */
enum class SaveMode {
    /** Overwrite the original file. */
    ORIGINAL,

    /** Overwrite the original (temporary write grant from another app) and then our copy too. */
    ORIGINAL_AND_COPY,

    /** Only our own copy can be saved ("Save (AllFiles copy)"); "Save as copy" is the main action. */
    COPY_ONLY,

    /** Nothing writable: only "Save as copy". */
    NONE,
}

data class OpenedFile(
    val recent: RecentFile,
    /** The URI the viewer reads from. */
    val readUri: Uri,
    val facts: FileFacts,
    val type: FileType,
    val viewer: Viewer,
    val saveMode: SaveMode,
)

sealed interface FileState {
    data object Loading : FileState
    data class Failed(val messageRes: Int) : FileState
    data class Ready(val file: OpenedFile) : FileState
}

class FileViewModel(app: Application, private val recentId: Long, private val mode: OpenMode) : AndroidViewModel(app) {
    private val container = app.appContainer
    private val access = container.fileAccess
    private val recents = container.recents

    private val _state = MutableStateFlow<FileState>(FileState.Loading)
    val state: StateFlow<FileState> = _state

    init {
        load()
    }

    fun load() {
        _state.value = FileState.Loading
        viewModelScope.launch {
            _state.value = try {
                FileState.Ready(withContext(Dispatchers.IO) { open() })
            } catch (e: FileNotFoundException) {
                FileState.Failed(R.string.recent_file_not_found)
            } catch (e: SecurityException) {
                FileState.Failed(R.string.error_no_permission)
            } catch (e: ReopenException) {
                FileState.Failed(R.string.recent_reopen_from_app)
            } catch (e: Exception) {
                FileState.Failed(R.string.error_open_failed)
            }
        }
    }

    private class ReopenException : Exception()

    private suspend fun open(): OpenedFile {
        val recent = recents.get(recentId) ?: throw FileNotFoundException()
        if (recent.source == RecentSource.INCOMING_NO_COPY && !SessionGrants.readableOriginals.containsKey(recent.id)) {
            throw ReopenException()
        }
        val uri = recent.uri.toUri()
        // A stored copy keeps the name it was saved under; the recent may have a better one (see dropDuplicatesOf).
        val facts = access.facts(uri).let { if (recent.copyPath != null && recent.name.isNotBlank()) it.copy(name = recent.name) else it }
        val header = access.readHeader(uri)
        val type = FileTypeDetector.detect(facts.name, facts.mimeType ?: recent.mimeType, header)
        recents.touch(recent.id)
        container.settings.setOpenedAFile()
        if (facts.size != recent.size || (facts.modifiedAt != 0L && facts.modifiedAt != recent.modifiedAt)) {
            recents.updateSize(recent.id, facts.size, facts.modifiedAt)
        }
        val viewer = when (mode) {
            OpenMode.TEXT -> Viewer.TEXT
            OpenMode.HEX -> Viewer.HEX
            OpenMode.AUTO -> when (type.kind.group) {
                Group.TEXT -> Viewer.TEXT
                Group.TABLE -> Viewer.TABLE
                Group.PDF -> Viewer.PDF
                Group.OFFICE -> officeViewer(type.kind)
                // An SVG picture is text: it is shown as a picture and edited as text.
                Group.IMAGE -> if (type.isSvg) Viewer.TEXT else Viewer.IMAGE
                Group.MEDIA -> Viewer.MEDIA
                Group.ARCHIVE -> Viewer.ARCHIVE
                Group.DATABASE -> Viewer.DATABASE
                Group.OTHER -> when (type.kind) {
                    Kind.EPUB -> Viewer.EPUB
                    Kind.VCARD -> Viewer.CONTACTS
                    Kind.ICALENDAR -> Viewer.CALENDAR
                    Kind.FONT -> Viewer.FONT
                    else -> Viewer.CANT_OPEN
                }
                Group.UNSUPPORTED, Group.UNKNOWN -> Viewer.CANT_OPEN
                else -> Viewer.COMING_SOON
            }
        }
        return OpenedFile(recent, uri, facts, type, viewer, saveModeFor(recent, uri))
    }

    private fun officeViewer(kind: Kind): Viewer = when (kind) {
        Kind.XLSX, Kind.XLS, Kind.ODS -> Viewer.SHEET
        Kind.PPTX, Kind.PPT, Kind.ODP -> Viewer.SLIDES
        else -> Viewer.DOCUMENT
    }

    private fun saveModeFor(recent: RecentFile, uri: Uri): SaveMode = when (recent.source) {
        RecentSource.PICKED -> if (access.canWrite(uri)) SaveMode.ORIGINAL else SaveMode.NONE
        RecentSource.INCOMING_COPY -> {
            val original = SessionGrants.writableOriginals[recent.id]
            when {
                recent.originalUri == null -> SaveMode.ORIGINAL // a file that lives in our own storage
                original != null && access.canWrite(original) -> SaveMode.ORIGINAL_AND_COPY
                else -> SaveMode.COPY_ONLY
            }
        }
        RecentSource.INCOMING_NO_COPY -> {
            val original = SessionGrants.writableOriginals[recent.id]
            if (original != null && access.canWrite(original)) SaveMode.ORIGINAL else SaveMode.NONE
        }
    }

    /** Result of a save, as a string resource to show the user. */
    suspend fun save(bytes: ByteArray): Int = withContext(Dispatchers.IO) {
        val file = (state.value as? FileState.Ready)?.file ?: return@withContext R.string.error_save_failed
        try {
            when (file.saveMode) {
                SaveMode.ORIGINAL -> access.overwriteChecked(file.readUri, bytes)
                SaveMode.ORIGINAL_AND_COPY -> {
                    val original = SessionGrants.writableOriginals[file.recent.id] ?: throw SecurityException()
                    access.overwriteChecked(original, bytes)
                    // Keep our copy in step, so reopening from Recents shows the latest version.
                    access.overwriteChecked(file.readUri, bytes)
                }
                SaveMode.COPY_ONLY -> access.overwriteChecked(file.readUri, bytes)
                SaveMode.NONE -> return@withContext R.string.error_not_writable
            }
            updateSize(file, bytes.size.toLong())
            if (file.saveMode == SaveMode.COPY_ONLY) R.string.saved_copy_only else R.string.saved
        } catch (e: LowStorageException) {
            R.string.error_low_storage
        } catch (e: SaveCheckException) {
            if (e.restored) R.string.error_save_check_restored else R.string.error_save_check_failed
        } catch (e: SecurityException) {
            R.string.error_not_writable
        } catch (e: Exception) {
            R.string.error_save_failed
        }
    }

    /** Writes [bytes] (or the unchanged original when null) to a new document the user created. */
    suspend fun saveAsCopy(target: Uri, bytes: ByteArray?): Int = withContext(Dispatchers.IO) {
        val file = (state.value as? FileState.Ready)?.file ?: return@withContext R.string.error_save_failed
        try {
            if (bytes == null) access.copyUri(file.readUri, target) else access.writeNew(target) { it.write(bytes) }
            R.string.saved_as_copy
        } catch (e: LowStorageException) {
            R.string.error_low_storage
        } catch (e: Exception) {
            R.string.error_save_failed
        }
    }

    private suspend fun updateSize(file: OpenedFile, size: Long) {
        recents.updateSize(file.recent.id, size, System.currentTimeMillis())
        val f = file.readUri.path?.let { File(it) }
        if (file.readUri.scheme == "file" && f != null) f.setLastModified(System.currentTimeMillis())
    }

    companion object {
        fun factory(app: Application, recentId: Long, mode: OpenMode) = viewModelFactory {
            initializer { FileViewModel(app, recentId, mode) }
        }
    }
}

