package com.allfiles.app.ui.file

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

    init {
        scope.launch {
            val saved = ChatStore.load(context, recentId)
            // An answer that was still coming in when the app closed is incomplete.
            messages.addAll(saved.map { if (!it.isUser && it.text.isEmpty() && it.edit == null && it.error == null) it.copy(error = ChatErrors.INTERRUPTED) else it })
            loaded = true
        }
    }

    private fun persist() {
        if (!scope.isActive) return
        val snapshot = messages.toList()
        scope.launch { ChatStore.save(context, recentId, snapshot) }
    }

    private fun update(id: Long, change: (ChatMsg) -> ChatMsg) {
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) messages[i] = change(messages[i])
    }

    /**
     * Sends [text] with the file's current content ([payload], null when it can't be read as text).
     * [canEdit]: the open viewer can take a changed version back. [part]: which part of the file [payload] is.
     */
    fun send(text: String, fileName: String, payload: AiPayload?, canEdit: Boolean, part: String?) {
        if (streaming || text.isBlank()) return
        val user = ChatMsg(nextId++, ChatMsg.ROLE_USER, text.trim().take(ChatLimits.MAX_MESSAGE_CHARS))
        messages.add(user)
        val history = wireHistory(messages.toList())
        val answer = ChatMsg(nextId++, ChatMsg.ROLE_AI, "")
        messages.add(answer)
        persist()
        streaming = true
        val file = payload?.takeIf { it.size <= AiPayload.MAX_CHARS }
        val tooBig = payload != null && file == null
        job = scope.launch {
            try {
                if (tooBig) throw AiException(AiErrors.TOO_LARGE)
                val body = ChatRequestBody(
                    language = Announcements.appLanguage(),
                    fileName = fileName.take(200),
                    file = file,
                    canEdit = canEdit && file != null,
                    messages = history,
                )
                withAiToken(context) { token ->
                    ChatClient().stream(body, token) { e -> scope.launch { onEvent(answer.id, e, file, part) }.join() }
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

    private fun onEvent(id: Long, e: ChatEvent, sent: AiPayload?, part: String?) {
        when (e) {
            ChatEvent.Start, ChatEvent.Done -> Unit
            is ChatEvent.Delta -> update(id) { it.copy(text = it.text + e.text) }
            is ChatEvent.Edit -> {
                val p = e.payload.copy(keepCount = sent?.keepCount ?: false)
                val fits = sent != null && com.allfiles.app.ai.AiResponse(p.format, p.text, p.paragraphs, p.table).matches(sent)
                update(id) {
                    if (fits) it.copy(edit = p, editState = EditState.PENDING, editBase = sent?.fingerprint(), editPart = part)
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

    /** Starts over: the conversation is deleted. */
    fun newChat() {
        stop()
        messages.clear()
        persist()
    }

    /** Sends the last question again after a failed answer. */
    fun retry(fileName: String, payload: AiPayload?, canEdit: Boolean, part: String?) {
        if (streaming) return
        val lastUser = messages.indexOfLast { it.isUser }
        if (lastUser < 0) return
        val text = messages[lastUser].text
        while (messages.size > lastUser) messages.removeAt(messages.size - 1)
        send(text, fileName, payload, canEdit, part)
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
