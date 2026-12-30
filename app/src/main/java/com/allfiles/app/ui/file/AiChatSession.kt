package com.allfiles.app.ui.file

import kotlinx.coroutines.withContext
import com.allfiles.app.ai.TextDiff
import com.allfiles.app.ai.AiExcerpt
import com.allfiles.app.ai.ChatInfo
import com.allfiles.app.ai.ChatHistory
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.allfiles.app.R
import com.allfiles.app.ai.AiErrors
import com.allfiles.app.ai.AiException
import com.allfiles.app.ai.AiPayload
import com.allfiles.app.ai.ChatClient
import com.allfiles.app.ai.ChatErrors
import com.allfiles.app.ai.ChatEvent
import com.allfiles.app.ai.ChatLimits
import com.allfiles.app.ai.ChatMsg
import com.allfiles.app.ai.ChatRequestBody
import com.allfiles.app.ai.ChatStore
import com.allfiles.app.ai.EditState
import com.allfiles.app.ai.withAiToken
import com.allfiles.app.ai.matches
import com.allfiles.app.ai.wireHistory
import com.allfiles.app.notify.Announcements
import com.allfiles.app.notify.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One file's AI chat. Lives as long as the app (not the screen), so an answer keeps coming in and is saved
 * even if the user leaves the file; they get a notification when it ends while the file isn't on screen.
 * All state changes happen on the main thread.
 */
class ChatSession(private val context: Context, val recentId: Long) {
    val messages = mutableStateListOf<ChatMsg>()
    var streaming by mutableStateOf(false)
        private set
    /** True once the saved history was read. */
    var loaded by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var nextId = System.currentTimeMillis()

    /** Earlier conversations about this file, newest first. */
    var earlier by mutableStateOf<List<ChatInfo>>(emptyList())
        private set
    private val store = ChatStore.of(context)
    private var chatId = nextId
    private var title: String? = null
    /** Switching between conversations: nothing may be sent or switched meanwhile. */
    private var switching = false

    init {
        scope.launch {
            show(store.load(recentId))
            earlier = store.list(recentId)
            loaded = true
        }
    }

    private fun show(chat: ChatHistory) {
        chatId = chat.id.takeIf { it != 0L } ?: nextId++
        title = chat.title
        val saved = chat.messages
        messages.clear()
        // An answer that was still coming in when the app closed is incomplete.
        messages.addAll(saved.map { if (!it.isUser && it.text.isEmpty() && it.edit == null && it.error == null) it.copy(error = ChatErrors.INTERRUPTED) else it })
    }

    private fun persist() {
        if (!scope.isActive) return
        val snapshot = ChatHistory(messages.toList(), chatId, title)
        scope.launch { store.save(recentId, snapshot) }
    }

    private fun update(id: Long, change: (ChatMsg) -> ChatMsg) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages[i] = change(messages[i])
    }

    /** Sends [text] with the open file's content. [host] is the open viewer. */
    fun send(text: String, fileName: String, host: DocumentHost?) {
        if (!loaded || streaming || switching || text.isBlank()) return
        val user = ChatMsg(nextId++, ChatMsg.ROLE_USER, text.trim().take(ChatLimits.MAX_MESSAGE_CHARS))
        messages.add(user)
        val history = wireHistory(messages.toList())
        // Words to look for in a large file: the question, and the one before it ("and what about the second one?").
        val question = messages.filter { it.isUser }.takeLast(2).joinToString(" ") { it.text }
        val answer = ChatMsg(nextId++, ChatMsg.ROLE_AI, "")
        messages.add(answer)
        persist()
        streaming = true
        val canEdit = host?.supportsAi == true
        val part = host?.aiPart
        job = scope.launch {
            try {
                val full = host?.let { h -> reading { h.aiRead() } }?.takeIf { it.size > 0 || canEdit }
                val more = host?.let { h -> reading { h.aiExtra() } }?.takeIf { it.isNotBlank() }
                val (excerpt, extra) = withContext(Dispatchers.Default) {
                    val room = if (full != null && more != null && full.size > AiPayload.MAX_CHARS) minOf(more.length, ChatLimits.MIN_EXTRA_CHARS) else 0
                    val e = full?.let { AiExcerpt.of(it, question, AiPayload.MAX_CHARS - room, canEdit) }
                    val left = AiPayload.MAX_CHARS - (e?.payload?.size ?: 0)
                    e to more?.takeIf { left >= 500 || it.length <= left }?.let { AiExcerpt.text(it, question, left) }
                }
                if (excerpt?.partial == true || (more != null && extra != more)) update(answer.id) { it.copy(partial = true) }
                val body = ChatRequestBody(
                    language = Announcements.appLanguage(),
                    fileName = fileName.take(200),
                    file = excerpt?.payload,
                    canEdit = excerpt?.canEdit == true,
                    messages = history,
                    extra = extra,
                    gaps = if (excerpt?.canEdit == true && full != null) excerpt.gaps(TextDiff.linesOf(full).size).ifEmpty { null } else null,
                )
                withAiToken(context) { token ->
                    ChatClient().stream(body, token) { e -> scope.launch { onEvent(answer.id, e, full, excerpt, part) }.join() }
                }
            } catch (e: CancellationException) {
                update(answer.id) { it.copy(error = it.error ?: ChatErrors.STOPPED) }
                throw e
            } catch (e: AiException) {
                update(answer.id) { it.copy(error = e.code) }
            } catch (e: Exception) {
                update(answer.id) { it.copy(error = AiErrors.FAILED) }
            } finally {
                streaming = false
                job = null
                persist()
                notifyIfAway(fileName, answer.id)
            }
        }
    }

    /** What the viewer gives, or null when the file can't be read as text (the AI is told so). */
    private suspend fun <T> reading(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        android.util.Log.w("AllFiles", "AI chat: couldn't read the file", e)
        null
    }

    private suspend fun onEvent(id: Long, e: ChatEvent, full: AiPayload?, excerpt: AiExcerpt?, part: String?) {
        when (e) {
            ChatEvent.Start, ChatEvent.Done -> Unit
            is ChatEvent.Delta -> update(id) { it.copy(text = it.text + e.text) }
            is ChatEvent.Edit -> {
                val sent = excerpt?.payload
                val p = e.payload.copy(keepCount = sent?.keepCount ?: false)
                val fits = sent != null && com.allfiles.app.ai.AiResponse(p.format, p.text, p.paragraphs, p.table).matches(sent)
                val whole = if (fits && full != null) withContext(Dispatchers.Default) { excerpt?.whole(full, p) } else null
                update(id) {
                    if (whole != null) it.copy(edit = whole, editState = EditState.PENDING, editFrom = full, editPart = part)
                    else it.copy(error = ChatErrors.EDIT_FAILED)
                }
            }
            ChatEvent.EditFailed -> update(id) { it.copy(error = ChatErrors.EDIT_FAILED) }
            is ChatEvent.Error -> update(id) { it.copy(error = e.code) }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** Stops everything without saving (the chat file is deleted by the caller). */
    internal fun close() {
        scope.cancel()
    }

    /** Keeps this conversation with the earlier ones and starts an empty one. */
    fun newChat() = switch {
        messages.clear()
        chatId = nextId++
        title = null
        store.save(recentId, ChatHistory())
    }

    /** Opens an earlier conversation; the one on screen joins the list. */
    fun openChat(id: Long) = switch {
        val chat = store.open(recentId, id)
        if (chat != null) show(chat)
    }

    /** Puts the open conversation away safely, then runs [then]. If it can't be saved, it stays open. */
    private fun switch(then: suspend () -> Unit) {
        if (switching || !loaded) return
        switching = true
        scope.launch {
            try {
                job?.let { it.cancel(); it.join() }
                forgetUndo() // "Undo" only works for the conversation that made the last change
                if (store.archive(recentId, ChatHistory(messages.toList(), chatId, title))) then()
                earlier = store.list(recentId)
            } finally {
                switching = false
            }
        }
    }

    fun renameChat(id: Long, name: String) {
        scope.launch { store.rename(recentId, id, name); earlier = store.list(recentId) }
    }

    fun deleteChat(id: Long) {
        scope.launch { store.delete(recentId, id); earlier = store.list(recentId) }
    }

    /** Sends the last question again after a failed answer. */
    fun retry(fileName: String, host: DocumentHost?) {
        if (streaming) return
        val lastUser = messages.indexOfLast { it.isUser }
        if (lastUser < 0) return
        val text = messages[lastUser].text
        while (messages.size > lastUser) messages.removeAt(messages.size - 1)
        send(text, fileName, host)
    }

    /** Marks [id]'s change as applied; an earlier applied change can no longer be undone. */
    fun markApplied(id: Long) {
        for (i in messages.indices) {
            val m = messages[i]
            if (m.editState == EditState.APPLIED && m.id != id) messages[i] = m.copy(editState = EditState.KEPT)
        }
        update(id) { it.copy(editState = EditState.APPLIED) }
        persist()
    }

    fun markUndone(id: Long) {
        update(id) { it.copy(editState = EditState.UNDONE) }
        persist()
    }

    /** After the file was reloaded or edits were thrown away, earlier changes can't be undone any more. */
    fun forgetUndo() {
        var changed = false
        for (i in messages.indices) {
            val m = messages[i]
            if (m.editState == EditState.APPLIED) { messages[i] = m.copy(editState = EditState.KEPT); changed = true }
        }
        if (changed) persist()
    }

    private fun notifyIfAway(fileName: String, answerId: Long) {
        val foreground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (foreground && ChatSessions.visibleRecent == recentId) return
        val failed = messages.firstOrNull { it.id == answerId }?.error.let { it != null && it != ChatErrors.STOPPED }
        if (messages.firstOrNull { it.id == answerId }?.error == ChatErrors.STOPPED) return
        val id = Notifications.ID_AI_DONE_BASE + (recentId % 1000).toInt()
        val text = context.getString(if (failed) R.string.ai_failed_body else R.string.ai_chat_done_body, fileName)
        runCatching {
            Notifications.show(
                context, id,
                Notifications.builder(context, Notifications.CHANNEL_AI_DONE, context.getString(R.string.ai_done_title), text)
                    .setContentIntent(Notifications.openAppIntent(context, id) { putExtra(Notifications.EXTRA_OPEN_RECENT, recentId) }),
            )
        }
    }
}

/** The open chats, one per file. */
object ChatSessions {
    private val sessions = HashMap<Long, ChatSession>()

    /** The file whose screen is open right now. */
    @Volatile var visibleRecent: Long? = null

    @Synchronized
    fun get(context: Context, recentId: Long): ChatSession =
        sessions.getOrPut(recentId) { ChatSession(context.applicationContext, recentId) }

    /** The file left the recent list: forget its chat (its id may be given to another file later). */
    @Synchronized
    fun drop(recentId: Long) {
        sessions.remove(recentId)?.close()
    }

    @Synchronized
    fun dropAll() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }
}
