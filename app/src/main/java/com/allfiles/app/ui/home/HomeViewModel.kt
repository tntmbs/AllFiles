package com.allfiles.app.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.allfiles.app.appContainer
import com.allfiles.app.data.Availability
import com.allfiles.app.data.RecentFile
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RecentItem(val recent: RecentFile, val availability: Availability?)

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = app.appContainer.recents

    val query = MutableStateFlow("")
    private val availability = MutableStateFlow<Map<Long, Availability>>(emptyMap())

    sealed interface Event {
        data class Open(val id: Long) : Event
        data object OpenFailed : Event
    }

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    val items: StateFlow<List<RecentItem>?> = combine(repo.observe(), query, availability) { list, q, avail ->
        val filtered = if (q.isBlank()) list else list.filter { it.name.contains(q.trim(), ignoreCase = true) }
        filtered.map { RecentItem(it, avail[it.id]) }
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
                _events.emit(Event.Open(repo.addPicked(uri)))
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
}
