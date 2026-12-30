package com.allfiles.app.ui.file

import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material.icons.filled.History
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.ai.AiMerge
import com.allfiles.app.ai.AiPayload
import com.allfiles.app.ai.ChatErrors
import com.allfiles.app.ai.ChatMsg
import com.allfiles.app.ai.EditState
import com.allfiles.app.ai.TextDiff
import com.allfiles.app.notify.Announcements

/** Message for a chat error code. */
fun chatErrorRes(code: String?): Int = when (code) {
    ChatErrors.INTERRUPTED -> R.string.ai_chat_interrupted
    ChatErrors.EDIT_FAILED -> R.string.ai_chat_edit_failed
    ChatErrors.STOPPED -> R.string.ai_chat_stopped
    ChatErrors.OUTDATED -> R.string.ai_chat_outdated
    else -> aiErrorRes(code)
}

/**
 * The AI side chat for the open file. [host] is the open viewer: it gives the file's content and takes
 * suggested changes. [onMessage] shows a short message (snackbar).
 */
@Composable
fun AiChatPanel(
    session: ChatSession,
    host: DocumentHost?,
    fileName: String,
    onClose: () -> Unit,
    onMessage: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var input by rememberSaveable { mutableStateOf("") }
    var showEarlier by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ChatMsg?>(null) }
    var voiceLang by rememberSaveable { mutableStateOf(Announcements.appLanguage()) }
    val list = rememberLazyListState()
    val canEdit = host?.supportsAi == true

    fun content(): AiPayload? = runCatching { host?.aiContext() }.getOrNull()

    fun send(text: String) {
        if (text.isBlank() || !session.loaded || session.streaming) return
        session.send(text, fileName, host)
        input = ""
    }

    val scope = rememberCoroutineScope()
    var applyingNow by remember { mutableStateOf(false) }
    fun applying(m: ChatMsg) {
        if (applyingNow) return
        applyingNow = true
        scope.launch { try { apply(session, host, m, onMessage) } finally { applyingNow = false } }
    }

    // Voice typing: the words show while the user speaks; when they stop, the message is sent after a short
    // countdown they can cancel (unless auto-send is off in Settings).
    val settings = context.appContainer.settings
    val autoSend by settings.voiceAutoSend.collectAsState(initial = true)
    val voiceIn = rememberVoiceInput()
    var voiceBase by remember { mutableStateOf("") }
    var countdown by remember { mutableStateOf(false) }

    fun joined(said: String) = (voiceBase.trimEnd() + " " + said).trim().take(ChatLimits_MAX)
    fun heard(said: String) {
        if (said.isBlank()) return
        input = joined(said)
        if (autoSend && !session.streaming) countdown = true
    }

    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        voiceBase = input
        heard(r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty())
    }
    fun systemVoiceScreen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, VoiceInput.speechTag(voiceLang))
            .putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.ai_chat_voice_prompt))
        try { voice.launch(intent) } catch (e: ActivityNotFoundException) { onMessage(R.string.ai_chat_voice_unavailable) }
    }
    fun listen() {
        countdown = false
        voiceBase = input
        voiceIn.start(
            voiceLang,
            onPartial = { input = joined(it) },
            onFinal = { heard(it) },
            onError = { onMessage(it) },
        )
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else systemVoiceScreen() // the system screen needs no permission from us
    }
    fun onMic() {
        when {
            voiceIn.state != VoiceState.IDLE -> voiceIn.stopListening()
            !voiceIn.available -> systemVoiceScreen()
            voiceIn.hasPermission() -> listen()
            else -> micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }
    if (countdown) {
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(VOICE_SEND_DELAY_MS)
            countdown = false
            send(input)
        }
    }

    // Keep the newest message in view while an answer comes in.
    val last = session.messages.lastOrNull()
    LaunchedEffect(session.messages.size, last?.text?.length, last?.edit != null, last?.error) {
        if (session.messages.isNotEmpty()) list.animateScrollToItem(session.messages.size - 1)
    }

    Surface(modifier = modifier, color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp, shadowElevation = 8.dp) {
        Column(Modifier.fillMaxSize().imePadding()) {
            // Header
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.ai_chat_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (session.earlier.isNotEmpty()) {
                    IconButton(onClick = { showEarlier = true }) {
                        Icon(Icons.Filled.History, contentDescription = stringResource(R.string.ai_chat_earlier))
                    }
                }
                IconButton(onClick = { session.newChat() }, enabled = session.messages.isNotEmpty()) {
                    Icon(Icons.Filled.AddComment, contentDescription = stringResource(R.string.ai_chat_new))
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.ai_chat_close)) }
            }
            HorizontalDivider()
            if (session.streaming) LinearProgressIndicator(Modifier.fillMaxWidth())

            // Messages
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (session.loaded && session.messages.isEmpty()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.Center) {
                        Text(stringResource(if (canEdit) R.string.ai_chat_empty else R.string.ai_chat_empty_read_only), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(session.messages, key = { it.id }) { m ->
                            MessageBubble(
                                m = m,
                                streaming = session.streaming && m === session.messages.lastOrNull(),
                                canEdit = canEdit,
                                onPreview = { scope.launch { runCatching { host?.showAiPart(m.editPart) }; preview = m } },
                                onApply = { applying(m) },
                                onUndo = { undo(session, host, m, onMessage) },
                                onRetry = { session.retry(fileName, host) },
                                isLastAnswer = m === session.messages.lastOrNull(),
                            )
                        }
                    }
                }
            }

            // Quick requests when the chat is empty.
            if (session.messages.isEmpty()) {
                val chips = (if (canEdit) listOf(R.string.ai_chip_summary, R.string.ai_chip_fix, R.string.ai_chip_shorter, R.string.ai_chip_to_english, R.string.ai_chip_to_hebrew)
                    else listOf(R.string.ai_chip_summary, R.string.ai_chip_explain)).map { stringResource(it) }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chips.forEach { c -> AssistChip(onClick = { send(c) }, enabled = !session.streaming, label = { Text(c) }) }
                }
            }

            // Voice status: listening, or about to send (with Cancel).
            if (voiceIn.state != VoiceState.IDLE || countdown) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(
                            when {
                                countdown -> R.string.voice_sending
                                voiceIn.state == VoiceState.LISTENING -> R.string.voice_listening
                                else -> R.string.voice_thinking
                            },
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        if (countdown) countdown = false else voiceIn.stop()
                    }) { Text(stringResource(R.string.action_cancel)) }
                }
                if (countdown) {
                    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
                    LaunchedEffect(Unit) {
                        progress.animateTo(1f, androidx.compose.animation.core.tween(VOICE_SEND_DELAY_MS.toInt(), easing = androidx.compose.animation.core.LinearEasing))
                    }
                    LinearProgressIndicator(progress = { progress.value }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                }
            }

            // Input
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val listening = voiceIn.state != VoiceState.IDLE
                    IconButton(onClick = ::onMic) {
                        Icon(
                            if (listening) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = stringResource(if (listening) R.string.voice_stop else R.string.ai_chat_voice),
                            tint = if (listening) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                        )
                    }
                    // Which language the voice typing listens for.
                    TextButton(
                        onClick = { voiceLang = if (voiceLang == "he") "en" else "he" },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 24.dp).semantics { contentDescription = context.getString(R.string.ai_chat_voice_lang) },
                    ) { Text(if (voiceLang == "he") "עב" else "EN", style = MaterialTheme.typography.labelSmall) }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { countdown = false; input = it.take(ChatLimits_MAX) }, // typing cancels auto-send
                    placeholder = { Text(stringResource(if (canEdit) R.string.ai_chat_hint else R.string.ai_chat_hint_read_only)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                    maxLines = 5,
                    modifier = Modifier.weight(1f),
                )
                if (session.streaming) {
                    IconButton(onClick = { session.stop() }) { Icon(Icons.Filled.Stop, contentDescription = stringResource(R.string.ai_chat_stop)) }
                } else {
                    IconButton(onClick = { send(input) }, enabled = input.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.ai_send))
                    }
                }
            }
        }
    }

    if (showEarlier) EarlierChatsDialog(session) { showEarlier = false }
    preview?.let { m ->
        val edit = m.edit
        if (edit == null) { preview = null } else {
            val open = m.editState == EditState.PENDING || m.editState == EditState.UNDONE
            // Still to be applied: what Apply would do to the file as it is now. Otherwise: what the AI changed.
            val now = remember(m) { if (open) merged(host, m) else null }
            ChangePreviewDialog(
                before = remember(m) { if (now != null) content() else m.editFrom ?: content() },
                after = now ?: edit,
                canApply = canEdit && open,
                onApply = { preview = null; applying(m) },
                onDismiss = { preview = null },
            )
        }
    }
}

private const val ChatLimits_MAX = com.allfiles.app.ai.ChatLimits.MAX_MESSAGE_CHARS

/** How long the user has to cancel a voice message before it's sent by itself. */
private const val VOICE_SEND_DELAY_MS = 2000L

private suspend fun apply(session: ChatSession, host: DocumentHost?, m: ChatMsg, onMessage: (Int) -> Unit) {
    if (m.edit == null) return
    // Merged with anything typed since; refused when both changed the same place.
    if (host != null && !host.showAiPart(m.editPart)) { onMessage(R.string.ai_chat_file_changed); return }
    if (host == null || !host.supportsAi) { onMessage(R.string.ai_chat_cant_edit); return }
    val merged = merged(host, m) ?: run { onMessage(R.string.ai_chat_file_changed); return }
    if (!runCatching { host.applyAi(merged) }.getOrDefault(false)) { onMessage(R.string.ai_error_bad_result); return }
    session.markApplied(m.id)
    onMessage(R.string.ai_chat_applied)
}

/** [m]'s change put into the file as it is now, or null when the two don't fit together. */
private fun merged(host: DocumentHost?, m: ChatMsg): AiPayload? = runCatching {
    AiMerge.merge(m.editFrom ?: return null, m.edit ?: return null, host?.aiContext() ?: return null)
}.getOrNull()

private fun undo(session: ChatSession, host: DocumentHost?, m: ChatMsg, onMessage: (Int) -> Unit) {
    if (host == null) return
    runCatching { host.undoAi() }
    session.markUndone(m.id)
    onMessage(R.string.ai_chat_undone)
}

@Composable
private fun MessageBubble(
    m: ChatMsg,
    streaming: Boolean,
    canEdit: Boolean,
    isLastAnswer: Boolean,
    onPreview: () -> Unit,
    onApply: () -> Unit,
    onUndo: () -> Unit,
    onRetry: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val user = m.isUser
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        val shape = RoundedCornerShape(16.dp)
        if (user || m.text.isNotBlank() || streaming) {
            Surface(
                shape = shape,
                color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.widthIn(max = 520.dp),
            ) {
                SelectionContainer {
                    Text(
                        text = if (user) AnnotatedString(m.text) else simpleMarkdown(m.text.ifEmpty { "…" }),
                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
        if (!user && m.partial) {
            Text(stringResource(R.string.ai_chat_partial), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
        }
        if (!user && m.edit != null) {
            EditCard(m, canEdit, onPreview, onApply, onUndo)
        }
        if (!user && m.error != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Text(stringResource(chatErrorRes(m.error)), style = MaterialTheme.typography.bodySmall, color = if (m.error == ChatErrors.STOPPED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f, fill = false))
                if (isLastAnswer && m.error != ChatErrors.STOPPED) TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            }
        }
        if (!user && !streaming && m.text.isNotBlank()) {
            IconButton(onClick = { clipboard.setText(AnnotatedString(m.text)) }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.ai_chat_copy), modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EditCard(m: ChatMsg, canEdit: Boolean, onPreview: () -> Unit, onApply: () -> Unit, onUndo: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.padding(top = 6.dp).widthIn(max = 520.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.ai_chat_edit_ready), style = MaterialTheme.typography.labelLarge)
            val status = when (m.editState) {
                EditState.APPLIED, EditState.KEPT -> R.string.ai_chat_applied
                EditState.UNDONE -> R.string.ai_chat_undone
                else -> null
            }
            if (status != null) Text(stringResource(status), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            if (!canEdit) Text(stringResource(R.string.ai_chat_cant_edit), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                OutlinedButton(onClick = onPreview) { Text(stringResource(R.string.ai_chat_preview)) }
                when (m.editState) {
                    EditState.PENDING, EditState.UNDONE -> if (canEdit) FilledTonalButton(onClick = onApply) { Text(stringResource(R.string.ai_apply)) }
                    EditState.APPLIED -> if (canEdit) FilledTonalButton(onClick = onUndo) { Text(stringResource(R.string.ai_undo)) }
                }
            }
        }
    }
}

/** Before / after of a suggested change: removed lines struck out in red, added lines in green. */
@Composable
private fun ChangePreviewDialog(before: AiPayload?, after: AiPayload, canApply: Boolean, onApply: () -> Unit, onDismiss: () -> Unit) {
    val diff = remember(before, after) {
        if (before == null || before.format != after.format) null
        else TextDiff.lines(TextDiff.linesOf(before), TextDiff.linesOf(after))?.let { TextDiff.compact(it) }
    }
    val removed = Color(0xFFC62828)
    val added = Color(0xFF2E7D32)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_chat_edit_ready)) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                if (diff == null) {
                    Text(stringResource(R.string.ai_chat_preview_full), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp))
                    SelectionContainer { Text(aiPreviewText(after).take(20_000), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)) }
                } else if (diff.none { it != null && it.kind != TextDiff.Kind.SAME }) {
                    Text(stringResource(R.string.ai_chat_no_changes))
                } else {
                    diff.take(1500).forEach { line ->
                        if (line == null) {
                            Text("⋯", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 2.dp))
                        } else {
                            val (bg, fg, deco) = when (line.kind) {
                                TextDiff.Kind.REMOVED -> Triple(removed.copy(alpha = 0.12f), removed, TextDecoration.LineThrough)
                                TextDiff.Kind.ADDED -> Triple(added.copy(alpha = 0.12f), added, TextDecoration.None)
                                TextDiff.Kind.SAME -> Triple(Color.Transparent, MaterialTheme.colorScheme.onSurface, TextDecoration.None)
                            }
                            Text(
                                (if (line.kind == TextDiff.Kind.REMOVED) "− " else if (line.kind == TextDiff.Kind.ADDED) "+ " else "  ") + line.text.ifEmpty { " " },
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content, textDecoration = deco, fontFamily = FontFamily.Default),
                                color = fg,
                                modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { if (canApply) TextButton(onClick = onApply) { Text(stringResource(R.string.ai_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

/** **bold**, `code` and "- " bullets; everything else as written. */
fun simpleMarkdown(s: String): AnnotatedString = buildAnnotatedString {
    s.split('\n').forEachIndexed { index, raw ->
        if (index > 0) append('\n')
        var line = raw
        val bullet = Regex("^\\s*[-*•]\\s+").find(line)
        if (bullet != null) { append("• "); line = line.substring(bullet.range.last + 1) }
        val heading = Regex("^#{1,6}\\s+").find(line)
        if (heading != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(line.substring(heading.range.last + 1)) }
        } else {
            inline(line)
        }
    }
}

private fun AnnotatedString.Builder.inline(s: String) {
    var i = 0
    while (i < s.length) {
        if (s.startsWith("**", i)) {
            val end = s.indexOf("**", i + 2)
            if (end > i + 2) { withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(s.substring(i + 2, end)) }; i = end + 2; continue }
        }
        if (s[i] == '`') {
            val end = s.indexOf('`', i + 1)
            if (end > i + 1) { withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(s.substring(i + 1, end)) }; i = end + 1; continue }
        }
        append(s[i]); i++
    }
}
