package com.allfiles.app.ai

import android.content.Context
import android.util.Log
import com.allfiles.app.BuildConfig
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.auth.AuthException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One message of a file's AI chat, as shown and as kept on disk. */
@Serializable
data class ChatMsg(
    val id: Long,
    /** [ROLE_USER] or [ROLE_AI]. */
    val role: String,
    val text: String,
    /** A change to the file the AI suggested (the whole new content). */
    val edit: AiPayload? = null,
    val editState: String = EditState.NONE,
    /** The content [edit] was made from, to merge it with what the user typed since (null when too old). */
    val editFrom: AiPayload? = null,
    /** The part of the file [edit] is for (the sheet's name in a spreadsheet), or null for the whole file. */
    val editPart: String? = null,
    /** Why the answer failed or is incomplete: an [AiErrors] code. */
    val error: String? = null,
    val time: Long = System.currentTimeMillis(),
) {
    val isUser: Boolean get() = role == ROLE_USER

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_AI = "assistant"
    }
}

/** What happened to a suggested change. */
object EditState {
    const val NONE = "none"
    /** Waiting for the user to apply it. */
    const val PENDING = "pending"
    /** Applied and the most recent change: can be undone. */
    const val APPLIED = "applied"
    /** Applied, but a later change came after it (undo only goes back one step). */
    const val KEPT = "kept"
    const val UNDONE = "undone"
}

@Serializable
data class ChatHistory(val messages: List<ChatMsg> = emptyList())

@Serializable
data class ChatWireMessage(val role: String, val content: String)

/** What is sent to POST /ai/chat (see server/src/chat.ts). */
@Serializable
data class ChatRequestBody(
    val language: String,
    val fileName: String,
    val file: AiPayload? = null,
    val canEdit: Boolean,
    val messages: List<ChatWireMessage>,
)

/** What the server streams back. */
sealed interface ChatEvent {
    data object Start : ChatEvent
    data class Delta(val text: String) : ChatEvent
    data class Edit(val payload: AiPayload) : ChatEvent
    data object EditFailed : ChatEvent
    data object Done : ChatEvent
    data class Error(val code: String) : ChatEvent
}

/** Extra error codes of the chat (on top of [AiErrors]). */
object ChatErrors {
    /** The answer stopped half-way. */
    const val INTERRUPTED = "interrupted"
    /** The AI suggested a change but it couldn't be read. */
    const val EDIT_FAILED = "edit_failed"
    /** The user pressed Stop. */
    const val STOPPED = "stopped"
    /** The AI server doesn't have the chat yet (it needs to be deployed again). */
    const val OUTDATED = "outdated"
}

object ChatLimits {
    /** Most characters of earlier messages sent along (the server accepts 40,000). */
    const val MAX_HISTORY_CHARS = 36_000
    const val MAX_HISTORY_MESSAGES = 30
    const val MAX_MESSAGE_CHARS = 4_000
    /** Messages kept on disk per file. */
    const val MAX_STORED = 200
    /** Only the newest suggested changes keep the content they were made from (it can be large). */
    const val MAX_MERGEABLE = 5
}

/**
 * The earlier conversation in the shape the server wants: failed answers are left out, a suggested change is
 * mentioned in a short note (not the whole file again), messages of the same side next to each other are
 * joined, it starts with the user's message, and it stays under the size limits (oldest dropped first).
 */
fun wireHistory(messages: List<ChatMsg>): List<ChatWireMessage> {
    val usable = messages.filter { it.isUser || (it.error == null && (it.text.isNotBlank() || it.edit != null)) }
    val merged = ArrayList<ChatWireMessage>()
    for (m in usable) {
        val content = if (m.isUser) m.text else buildString {
            append(m.text.trim())
            if (m.edit != null) append(if (isEmpty()) "" else "\n").append("[I suggested a change to the file.]")
        }
        val last = merged.lastOrNull()
        if (last != null && last.role == m.role) merged[merged.size - 1] = last.copy(content = last.content + "\n\n" + content)
        else merged.add(ChatWireMessage(m.role, content))
    }
    var out: List<ChatWireMessage> = merged
    while (out.size > ChatLimits.MAX_HISTORY_MESSAGES || (out.sumOf { it.content.length } > ChatLimits.MAX_HISTORY_CHARS && out.size > 1)) {
        out = out.drop(1)
    }
    out = out.dropWhile { it.role != ChatMsg.ROLE_USER }
    // A single huge message: keep its end (the newest part of what the user wrote).
    return out.map { if (it.content.length > 20_000) it.copy(content = it.content.takeLast(20_000)) else it }
}

/** The messages as kept on disk: the newest ones, and only the last few changes can still be merged. */
fun storable(messages: List<ChatMsg>): List<ChatMsg> {
    val kept = messages.takeLast(ChatLimits.MAX_STORED)
    val mergeable = kept.filter { it.editFrom != null }.takeLast(ChatLimits.MAX_MERGEABLE).mapTo(HashSet()) { it.id }
    return kept.map { if (it.editFrom != null && it.id !in mergeable) it.copy(editFrom = null) else it }
}

/** A fresh Firebase ID token of a signed-in user with a confirmed e-mail, or an [AiException]. */
suspend fun aiToken(context: Context, forceRefresh: Boolean = false): String {
    val auth = context.appContainer.auth
    if (!auth.available) throw AiException(AiErrors.NOT_CONFIGURED)
    // Re-reading the account only refreshes "e-mail confirmed". If it fails for a passing reason, the account
    // Firebase still holds is good enough: only a real "you're signed out" may ask the user to sign in again.
    val account = try {
        auth.reload()
    } catch (e: AuthException) {
        Log.w("AllFiles", "AI: account reload failed", e.cause ?: e)
        authError(e)?.let { throw AiException(it) }
        auth.signedInAccount()
    } ?: throw AiException(AiErrors.SIGN_IN)
    if (!account.verified) throw AiException(AiErrors.VERIFY)
    return try {
        auth.idToken(forceRefresh) ?: throw AiException(AiErrors.SIGN_IN)
    } catch (e: AuthException) {
        Log.w("AllFiles", "AI: getting the sign-in token failed", e.cause ?: e)
        throw AiException(authError(e) ?: AiErrors.FAILED)
    }
}

/** The AI error for a sign-in failure that the user must act on (no internet, signed out), or null for a passing one. */
private fun authError(e: AuthException): String? = when (e.messageRes) {
    R.string.error_no_internet -> AiErrors.NETWORK
    R.string.auth_wrong_credentials, R.string.auth_sign_in_again -> AiErrors.SIGN_IN
    else -> null
}

/**
 * Runs [block] with a sign-in token. If the server says the token isn't valid (401), tries once more with a
 * brand-new token before telling the user to sign in again.
 */
suspend fun <T> withAiToken(context: Context, block: suspend (String) -> T): T = try {
    block(aiToken(context))
} catch (e: AiException) {
    if (e.code != AiErrors.UNAUTHORIZED) throw e
    Log.w("AllFiles", "AI: server refused the sign-in token, retrying with a new one")
    block(aiToken(context, forceRefresh = true))
}

/** Streams a chat answer from the AI server (Server-Sent Events). */
class ChatClient(private val baseUrl: String = BuildConfig.AI_SERVER_URL) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        // Time between two pieces of the answer (the server tries several providers before the first one).
        .readTimeout(100, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(200, TimeUnit.SECONDS)
        .build()

    val configured: Boolean get() = baseUrl.startsWith("https://")

    /** Calls [onEvent] for every event until the answer ends. Throws [AiException] when it can't start. */
    suspend fun stream(body: ChatRequestBody, idToken: String, onEvent: suspend (ChatEvent) -> Unit) = withContext(Dispatchers.IO) {
        if (!configured) throw AiException(AiErrors.NOT_CONFIGURED)
        val json = aiJson.encodeToString(ChatRequestBody.serializer(), body).toRequestBody("application/json; charset=utf-8".toMediaType())
        val call = http.newCall(
            Request.Builder().url("$baseUrl/ai/chat")
                .header("Authorization", "Bearer $idToken")
                .header("Accept", "text/event-stream")
                .post(json).build(),
        )
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        val handle = job?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { res ->
                when (res.code) {
                    200 -> Unit
                    401 -> throw AiException(AiErrors.UNAUTHORIZED)
                    403 -> throw AiException(
                        if (runCatching { aiJson.decodeFromString(AiError.serializer(), res.body.string()).code }.getOrNull() == "email_not_verified") AiErrors.VERIFY
                        else AiErrors.UNAUTHORIZED,
                    )
                    404 -> throw AiException(ChatErrors.OUTDATED)
                    413 -> throw AiException(AiErrors.TOO_LARGE)
                    429, 503 -> throw AiException(AiErrors.BUSY)
                    else -> throw AiException(AiErrors.FAILED)
                }
                val source = res.body.source()
                var event = "message"
                val data = StringBuilder()
                var finished = false
                while (!finished) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) {
                                val e = parseEvent(event, data.toString())
                                if (e != null) {
                                    onEvent(e)
                                    if (e is ChatEvent.Done || e is ChatEvent.Error) finished = true
                                }
                            }
                            event = "message"; data.setLength(0)
                        }
                        line.startsWith("event:") -> event = line.substring(6).trim()
                        line.startsWith("data:") -> { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).trimStart()) }
                    }
                }
                if (!finished) onEvent(ChatEvent.Error(ChatErrors.INTERRUPTED))
            }
        } catch (e: AiException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw AiException(AiErrors.NETWORK)
        } finally {
            handle?.dispose()
        }
    }

    companion object {
        /** One server-sent event; null for events the app doesn't know. */
        fun parseEvent(event: String, data: String): ChatEvent? = runCatching {
            when (event) {
                "start" -> ChatEvent.Start
                "delta" -> ChatEvent.Delta(aiJson.decodeFromString(JsonObject.serializer(), data)["text"]?.jsonPrimitive?.content.orEmpty())
                "edit" -> ChatEvent.Edit(aiJson.decodeFromString(AiResponse.serializer(), data).toPayload(keepCount = false))
                "edit_failed" -> ChatEvent.EditFailed
                "done" -> ChatEvent.Done
                "error" -> ChatEvent.Error(
                    when (aiJson.decodeFromString(AiError.serializer(), data).code) {
                        "ai_busy" -> AiErrors.BUSY
                        "interrupted" -> ChatErrors.INTERRUPTED
                        else -> AiErrors.FAILED
                    },
                )
                else -> null
            }
        }.getOrElse { if (event == "delta" || event == "edit") ChatEvent.Error(AiErrors.BAD_RESULT) else null }
    }
}

/** Keeps each file's chat in filesDir/chat/<recent id>.json (private to the app). */
object ChatStore {
    private fun file(context: Context, recentId: Long) = File(File(context.filesDir, "chat").apply { mkdirs() }, "$recentId.json")

    suspend fun load(context: Context, recentId: Long): List<ChatMsg> = withContext(Dispatchers.IO) {
        val f = file(context, recentId)
        if (!f.exists()) emptyList()
        else runCatching { aiJson.decodeFromString(ChatHistory.serializer(), f.readText()).messages }.getOrDefault(emptyList())
    }

    /** One save at a time, in the order they were asked for (Mutex is fair), so the newest state wins. */
    private val lock = kotlinx.coroutines.sync.Mutex()

    suspend fun save(context: Context, recentId: Long, messages: List<ChatMsg>) = lock.withLock {
        withContext(Dispatchers.IO) {
            val f = file(context, recentId)
            runCatching {
                if (messages.isEmpty()) { f.delete(); return@runCatching }
                val tmp = File.createTempFile("$recentId-", ".tmp", f.parentFile)
                try {
                    tmp.writeText(aiJson.encodeToString(ChatHistory.serializer(), ChatHistory(storable(messages))))
                    // rename replaces the old file in one step; the old file is never deleted first.
                    if (!tmp.renameTo(f)) throw IOException("rename failed")
                } finally {
                    tmp.delete()
                }
            }.onFailure { android.util.Log.w("AllFiles", "Couldn't save the AI chat", it) }
        }
    }
}
