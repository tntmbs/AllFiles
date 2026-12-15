package com.allfiles.app.ui.home

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.AppFolder
import com.allfiles.app.data.Availability
import com.allfiles.app.data.LockedFile
import com.allfiles.app.data.RecentFile
import com.allfiles.app.data.RecentTag
import com.allfiles.app.data.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecentItem(
    val recent: RecentFile,
    val availability: Availability?,
    val tags: List<Tag> = emptyList(),
    val locked: Boolean = false,
)

/** Which recents the home list shows. */
sealed interface RecentFilter {
    data object All : RecentFilter
    data object Favorites : RecentFilter
    data class InFolder(val id: Long) : RecentFilter
    data class WithTag(val id: Long) : RecentFilter
}

/** Bulk rename: "Bio_#" → Bio_1, Bio_2… ('#' is the number; without one, the number goes at the end). */
object BulkRename {
    fun names(pattern: String, start: Int, originals: List<String>): List<String> {
        val digits = (start + originals.size - 1).toString().length
        return originals.mapIndexed { i, old ->
            val n = (start + i).toString().padStart(digits, '0')
            val dot = old.lastIndexOf('.')
            val ext = if (dot > 0 && old.length - dot <= 10) old.substring(dot) else ""
            val base = if (pattern.contains('#')) pattern.replace("#", n) else pattern + n
            base.trim() + ext
        }
    }
}

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val c = app.appContainer
    private val repo = c.recents
    private val organize = c.organize

    val query = MutableStateFlow("")
    val filter = MutableStateFlow<RecentFilter>(RecentFilter.All)
    private val availability = MutableStateFlow<Map<Long, Availability>>(emptyMap())

    val tags: StateFlow<List<Tag>> = organize.observeTags().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val folders: StateFlow<List<AppFolder>> = organize.observeFolders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val privateMode: StateFlow<Boolean> = c.settings.privateMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    sealed interface Event {
        data class Open(val id: Long) : Event
        data object OpenFailed : Event
        data class Message(val res: Int, val args: List<Any> = emptyList()) : Event
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    private val decorated = combine(repo.observe(), organize.observeRecentTags(), tags, organize.observeLocked()) { list, links, allTags, locked ->
        val byId = allTags.associateBy { it.id }
        val tagsOf = links.groupBy({ it.recentId }, { byId[it.tagId] }).mapValues { (_, v) -> v.filterNotNull() }
        val lockedSet = locked.toSet()
        list.map { Triple(it, tagsOf[it.id].orEmpty(), it.uri in lockedSet) }
    }

    /** Every recent with its tags and lock, ignoring the filter and search (used for selected files). */
    val all: StateFlow<List<RecentItem>> = combine(decorated, availability) { list, avail ->
        list.map { (r, t, locked) -> RecentItem(r, avail[r.id], t, locked) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val items: StateFlow<List<RecentItem>?> = combine(decorated, query, availability, filter) { list, q, avail, f ->
        list.asSequence()
            .filter { (r, t, _) ->
                when (f) {
                    RecentFilter.All -> true
                    RecentFilter.Favorites -> r.favorite
                    is RecentFilter.InFolder -> r.folderId == f.id
                    is RecentFilter.WithTag -> t.any { it.id == f.id }
                }
            }
            // Locked files are found by name only when the search is empty (they never match a search).
            .filter { (r, _, locked) -> q.isBlank() || (!locked && r.name.contains(q.trim(), ignoreCase = true)) }
            .sortedWith(compareByDescending<Triple<RecentFile, List<Tag>, Boolean>> { it.first.favorite }.thenByDescending { it.first.lastOpened })
            .map { (r, t, locked) -> RecentItem(r, avail[r.id], t, locked) }
            .toList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        viewModelScope.launch {
            repo.observe().collect { list -> refreshAvailability(list) }
        }
    }

    /** Checks in the background which recents still exist (moved/deleted files are shown greyed out). */
    private suspend fun refreshAvailability(list: List<RecentFile>) {
        val result = HashMap<Long, Availability>()
        for (r in list) result[r.id] = runCatching { repo.availability(r) }.getOrDefault(Availability.MISSING)
        availability.value = result
    }

    fun recheck() {
        viewModelScope.launch { items.value?.let { list -> refreshAvailability(list.map { it.recent }) } }
    }

    fun onPicked(uri: Uri) {
        viewModelScope.launch {
            try {
                _events.emit(Event.Open(repo.addPicked(uri, hidden = c.settings.privateModeNow())))
            } catch (_: Exception) {
                _events.emit(Event.OpenFailed)
            }
        }
    }

    fun remove(recent: RecentFile) {
        viewModelScope.launch { repo.remove(recent) }
        availability.update { it - recent.id }
    }

    fun clearAll() {
        viewModelScope.launch { repo.clearAll() }
    }

    // ---------------------------------------------------------------- organizing

    fun setPrivateMode(on: Boolean) = viewModelScope.launch { c.settings.setPrivateMode(on) }

    fun toggleFavorite(r: RecentFile) = viewModelScope.launch { repo.setFavorite(r.id, !r.favorite) }

    fun moveToFolder(ids: List<Long>, folderId: Long?) = viewModelScope.launch { repo.setFolder(ids, folderId) }

    fun createFolder(name: String, color: Int, thenAdd: List<Long> = emptyList()) = viewModelScope.launch {
        val id = organize.insertFolder(AppFolder(name = name, color = color, createdAt = System.currentTimeMillis()))
        if (thenAdd.isNotEmpty()) repo.setFolder(thenAdd, id)
    }

    fun updateFolder(f: AppFolder, name: String, color: Int) = viewModelScope.launch { organize.updateFolder(f.id, name, color) }

    fun deleteFolder(f: AppFolder) = viewModelScope.launch {
        c.database.recentDao().clearFolder(f.id)
        organize.deleteFolder(f.id)
        if (filter.value == RecentFilter.InFolder(f.id)) filter.value = RecentFilter.All
    }

    /** Creates a tag (or uses the one with that name) and adds it to [ids]. */
    fun createTag(name: String, color: Int, thenAdd: List<Long> = emptyList()) = viewModelScope.launch {
        val id = organize.findTag(name)?.id ?: runCatching { organize.insertTag(Tag(name = name, color = color)) }.getOrNull() ?: return@launch
        if (thenAdd.isNotEmpty()) organize.addRecentTags(thenAdd.map { RecentTag(it, id) })
    }

    fun updateTag(t: Tag, name: String, color: Int) = viewModelScope.launch { runCatching { organize.updateTag(t.id, name, color) } }

    fun deleteTag(t: Tag) = viewModelScope.launch {
        organize.untagAll(t.id)
        organize.deleteTag(t.id)
        if (filter.value == RecentFilter.WithTag(t.id)) filter.value = RecentFilter.All
    }

    fun setTag(ids: List<Long>, tag: Tag, on: Boolean) = viewModelScope.launch {
        if (on) organize.addRecentTags(ids.map { RecentTag(it, tag.id) }) else organize.removeRecentTag(ids, tag.id)
    }

    fun setLocked(recents: List<RecentFile>, locked: Boolean) = viewModelScope.launch {
        recents.forEach { r ->
            if (locked) organize.lock(LockedFile(r.uri, System.currentTimeMillis())) else organize.unlock(r.uri)
        }
        _events.emit(Event.Message(if (locked) R.string.lock_done else R.string.unlock_done))
    }

    fun trash(r: RecentFile) = viewModelScope.launch {
        _events.emit(Event.Message(com.allfiles.app.ui.organize.trashRecent(getApplication(), r)))
    }

    /** Renames the files on disk (where the folder allows it). Reports how many worked. */
    fun bulkRename(recents: List<RecentFile>, pattern: String, start: Int) = viewModelScope.launch {
        val names = BulkRename.names(pattern, start, recents.map { it.name })
        var ok = 0
        withContext(Dispatchers.IO) {
            recents.zip(names).forEach { (r, name) ->
                if (name == r.name) { ok++; return@forEach }
                // Only files reached through a folder the user allowed keep working after a rename (a file picked on
                // its own loses the app's permission when its name changes).
                if (!canRename(r)) return@forEach
                val newUri = runCatching { DocumentsContract.renameDocument(getApplication<Application>().contentResolver, r.uri.toUri(), name) }.getOrNull()
                if (newUri != null) {
                    ok++
                    repo.renamed(r.id, newUri.toString(), name)
                    c.library.fileByUri(r.uri)?.let { c.library.renamed(it.id, newUri.toString(), name) }
                    if (organize.isLocked(r.uri) > 0) { organize.unlock(r.uri); organize.lock(LockedFile(newUri.toString(), System.currentTimeMillis())) }
                }
            }
        }
        _events.emit(Event.Message(if (ok == recents.size) R.string.rename_done else R.string.rename_some_failed, listOf(ok, recents.size - ok)))
    }

    companion object {
        fun canRename(r: RecentFile): Boolean =
            r.source == com.allfiles.app.data.RecentSource.PICKED && runCatching { DocumentsContract.isTreeUri(r.uri.toUri()) }.getOrDefault(false)
    }
}
