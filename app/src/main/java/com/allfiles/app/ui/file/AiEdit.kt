package com.allfiles.app.ui.file

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.allfiles.app.R
import com.allfiles.app.ai.AiClient
import com.allfiles.app.ai.AiErrors
import com.allfiles.app.ai.AiJobInput
import com.allfiles.app.ai.AiJobs
import com.allfiles.app.ai.AiOutcome
import com.allfiles.app.ai.AiPayload
import com.allfiles.app.appContainer
import com.allfiles.app.notify.Announcements
import com.allfiles.app.notify.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Message for each AI error code. */
fun aiErrorRes(code: String?): Int = when (code) {
    AiErrors.NOT_CONFIGURED -> R.string.ai_error_not_configured
    AiErrors.SIGN_IN, AiErrors.UNAUTHORIZED -> R.string.ai_error_sign_in
    AiErrors.VERIFY -> R.string.ai_error_verify
    AiErrors.BUSY -> R.string.ai_error_busy
    AiErrors.TOO_LARGE -> R.string.ai_error_too_large
    AiErrors.NETWORK -> R.string.ai_error_network
    AiErrors.BAD_RESULT -> R.string.ai_error_bad_result
    else -> R.string.ai_error_failed
}

/** A readable preview of an AI answer. */
fun aiPreviewText(p: AiPayload): String = when (p.format) {
    AiPayload.FORMAT_TEXT -> p.text.orEmpty()
    AiPayload.FORMAT_PARAGRAPHS -> p.paragraphs.orEmpty().joinToString("\n\n")
    else -> p.table.orEmpty().joinToString("\n") { it.joinToString("  |  ") }
}

/** Everything the file screen needs for "Edit with AI": the button, a progress banner and the dialogs. */
class AiEditController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    val recentId: Long,
    private val onSignIn: () -> Unit,
) {
    var showNotice by mutableStateOf(false)
    var showSignIn by mutableStateOf(false)
    var showPrompt by mutableStateOf(false)
    var preview by mutableStateOf<AiOutcome?>(null)
    var running by mutableStateOf(false)

    private val container = context.appContainer

    private fun message(res: Int) = scope.launch { snackbar.showSnackbar(context.getString(res)) }

    /** The ✨ button: notice (once) → sign-in check → instruction dialog. */
    fun onButton() {
        scope.launch {
            if (!AiClient().configured || !container.auth.available) { message(R.string.ai_error_not_configured); return@launch }
            if (!container.settings.aiNoticeSeen.first()) { showNotice = true; return@launch }
            checkAccountThenAsk()
        }
    }

    fun acceptNotice() {
        showNotice = false
        scope.launch {
            container.settings.setAiNoticeSeen()
            checkAccountThenAsk()
        }
    }

    private fun checkAccountThenAsk() {
        val account = container.auth.account.value
        when {
            account == null -> showSignIn = true
            !account.verified -> {
                // Maybe they just clicked the link: check again before complaining.
                scope.launch {
                    val fresh = runCatching { container.auth.reload() }.getOrNull()
                    if (fresh?.verified == true) showPrompt = true else message(R.string.ai_error_verify)
                }
            }
            else -> showPrompt = true
        }
    }

    fun goSignIn() {
        showSignIn = false
        onSignIn()
    }

    fun send(host: DocumentHost?, fileName: String, instruction: String) {
        showPrompt = false
        val payload = host?.aiPayload()
        when {
            payload == null -> { message(R.string.ai_error_cant_send); return }
            payload.size > AiPayload.MAX_CHARS -> { message(R.string.ai_error_too_large); return }
        }
        scope.launch {
            try {
                AiJobs.start(context, AiJobInput(recentId, fileName, instruction.trim(), Announcements.appLanguage(), payload!!))
            } catch (e: Exception) {
                message(R.string.ai_error_failed)
            }
        }
    }

    fun cancel() {
        AiJobs.cancel(context, recentId)
    }

    /** Looks for a finished job's answer (when the screen opens, or when a job ends). */
    suspend fun checkOutcome() {
        val outcome = AiJobs.outcome(context, recentId) ?: return
        NotificationManagerCompat.from(context).cancel(Notifications.ID_AI_DONE_BASE + (recentId % 1000).toInt())
        if (outcome.result != null) {
            preview = outcome
        } else {
            AiJobs.clear(context, recentId)
            message(aiErrorRes(outcome.error))
            if (outcome.error == AiErrors.SIGN_IN || outcome.error == AiErrors.UNAUTHORIZED) showSignIn = true
        }
    }

    fun apply(host: DocumentHost?) {
        val result = preview?.result ?: return
        preview = null
        scope.launch { AiJobs.clear(context, recentId) }
        if (host == null || !host.applyAi(result)) {
            message(R.string.ai_error_bad_result)
            return
        }
        scope.launch {
            val r = snackbar.showSnackbar(
                context.getString(R.string.ai_applied),
                actionLabel = context.getString(R.string.ai_undo),
                duration = SnackbarDuration.Long,
            )
            if (r == SnackbarResult.ActionPerformed) host.undoAi()
        }
    }

    fun discard() {
        preview = null
        scope.launch { AiJobs.clear(context, recentId) }
    }
}

@Composable
fun rememberAiEdit(recentId: Long, scope: CoroutineScope, snackbar: SnackbarHostState, onSignIn: () -> Unit): AiEditController {
    val context = LocalContext.current
    val ctrl = remember(recentId) { AiEditController(context.applicationContext, scope, snackbar, recentId, onSignIn) }
    val running by remember(recentId) { AiJobs.running(context.applicationContext, recentId) }.collectAsState(initial = false)
    ctrl.running = running
    DisposableEffect(recentId) {
        AiJobs.visibleRecent = recentId
        onDispose { if (AiJobs.visibleRecent == recentId) AiJobs.visibleRecent = null }
    }
    // When the screen opens and every time a job stops, show its answer if there is one.
    LaunchedEffect(recentId, running) {
        if (!running) ctrl.checkOutcome()
    }
    return ctrl
}

@Composable
fun AiButton(ctrl: AiEditController, enabled: Boolean) {
    IconButton(onClick = { ctrl.onButton() }, enabled = enabled && !ctrl.running) {
        Icon(Icons.Filled.AutoAwesome, contentDescription = stringResource(R.string.action_ai_edit))
    }
}

@Composable
fun AiRunningBanner(ctrl: AiEditController) {
    if (!ctrl.running) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ai_running_banner), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { ctrl.cancel() }) { Text(stringResource(R.string.action_cancel)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiDialogs(ctrl: AiEditController, host: DocumentHost?, fileName: String) {
    if (ctrl.showNotice) {
        AlertDialog(
            onDismissRequest = { ctrl.showNotice = false },
            icon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
            title = { Text(stringResource(R.string.ai_notice_title)) },
            text = { Text(stringResource(R.string.ai_notice_body)) },
            confirmButton = { TextButton(onClick = { ctrl.acceptNotice() }) { Text(stringResource(R.string.ai_notice_ok)) } },
            dismissButton = { TextButton(onClick = { ctrl.showNotice = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (ctrl.showSignIn) {
        AlertDialog(
            onDismissRequest = { ctrl.showSignIn = false },
            title = { Text(stringResource(R.string.ai_sign_in_title)) },
            text = { Text(stringResource(R.string.ai_sign_in_body)) },
            confirmButton = { TextButton(onClick = { ctrl.goSignIn() }) { Text(stringResource(R.string.ai_go_sign_in)) } },
            dismissButton = { TextButton(onClick = { ctrl.showSignIn = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (ctrl.showPrompt) {
        var instruction by remember { mutableStateOf("") }
        val chips = listOf(
            R.string.ai_chip_fix, R.string.ai_chip_shorter, R.string.ai_chip_formal,
            R.string.ai_chip_simple, R.string.ai_chip_to_english, R.string.ai_chip_to_hebrew,
        ).map { stringResource(it) }
        AlertDialog(
            onDismissRequest = { ctrl.showPrompt = false },
            icon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
            title = { Text(stringResource(R.string.action_ai_edit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = instruction,
                        onValueChange = { if (it.length <= 1000) instruction = it },
                        label = { Text(stringResource(R.string.ai_instruction_hint)) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                        chips.forEach { c -> SuggestionChip(onClick = { instruction = c }, label = { Text(c) }) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { ctrl.send(host, fileName, instruction) }, enabled = instruction.isNotBlank()) {
                    Text(stringResource(R.string.ai_send))
                }
            },
            dismissButton = { TextButton(onClick = { ctrl.showPrompt = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    val p = ctrl.preview
    if (p?.result != null && host?.supportsAi == true) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.ai_preview_title)) },
            text = {
                Column {
                    Text("“${p.instruction}”", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.ai_preview_note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                    HorizontalDivider()
                    SelectionContainer {
                        Text(
                            aiPreviewText(p.result),
                            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                            modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(top = 6.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { ctrl.apply(host) }) { Text(stringResource(R.string.ai_apply)) } },
            dismissButton = { TextButton(onClick = { ctrl.discard() }) { Text(stringResource(R.string.action_discard)) } },
        )
    }
}
