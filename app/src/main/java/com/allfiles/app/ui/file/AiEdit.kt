package com.allfiles.app.ui.file

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import com.allfiles.app.R
import com.allfiles.app.ai.AiErrors
import com.allfiles.app.ai.AiPayload
import com.allfiles.app.ai.ChatClient
import com.allfiles.app.appContainer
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

/**
 * The ✨ button: shows the AI notice once, checks the account (signed in, e-mail confirmed) and then opens
 * the side chat ([chatOpen]).
 */
class AiChatGate(
    private val context: Context,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val onSignIn: () -> Unit,
) {
    var showNotice by mutableStateOf(false)
    var showSignIn by mutableStateOf(false)
    var chatOpen by mutableStateOf(false)

    private val container = context.appContainer

    private fun message(res: Int) = scope.launch { snackbar.showSnackbar(context.getString(res)) }

    fun onButton() {
        if (chatOpen) { chatOpen = false; return }
        scope.launch {
            if (!ChatClient().configured || !container.auth.available) { message(R.string.ai_error_not_configured); return@launch }
            if (!container.settings.aiNoticeSeen.first()) { showNotice = true; return@launch }
            checkAccountThenOpen()
        }
    }

    fun acceptNotice() {
        showNotice = false
        scope.launch {
            container.settings.setAiNoticeSeen()
            checkAccountThenOpen()
        }
    }

    private fun checkAccountThenOpen() {
        val account = container.auth.account.value
        when {
            account == null -> showSignIn = true
            !account.verified -> scope.launch {
                // Maybe they just clicked the link: check again before complaining.
                val fresh = runCatching { container.auth.reload() }.getOrNull()
                if (fresh?.verified == true) chatOpen = true else message(R.string.ai_error_verify)
            }
            else -> chatOpen = true
        }
    }

    fun goSignIn() {
        showSignIn = false
        onSignIn()
    }
}

@Composable
fun rememberAiChatGate(recentId: Long, scope: CoroutineScope, snackbar: SnackbarHostState, onSignIn: () -> Unit): AiChatGate {
    val context = LocalContext.current
    val gate = remember(recentId) { AiChatGate(context.applicationContext, scope, snackbar, onSignIn) }
    DisposableEffect(recentId) {
        ChatSessions.visibleRecent = recentId
        NotificationManagerCompat.from(context).cancel(Notifications.ID_AI_DONE_BASE + (recentId % 1000).toInt())
        onDispose { if (ChatSessions.visibleRecent == recentId) ChatSessions.visibleRecent = null }
    }
    return gate
}

@Composable
fun AiButton(gate: AiChatGate, enabled: Boolean, busy: Boolean) {
    IconButton(onClick = { gate.onButton() }, enabled = enabled) {
        Icon(
            Icons.Filled.AutoAwesome,
            contentDescription = stringResource(R.string.ai_chat_title),
            tint = if (gate.chatOpen || busy) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
    }
}

@Composable
fun AiDialogs(gate: AiChatGate) {
    if (gate.showNotice) {
        AlertDialog(
            onDismissRequest = { gate.showNotice = false },
            icon = { Icon(Icons.Filled.AutoAwesome, contentDescription = null) },
            title = { Text(stringResource(R.string.ai_notice_title)) },
            text = { Text(stringResource(R.string.ai_notice_body)) },
            confirmButton = { TextButton(onClick = { gate.acceptNotice() }) { Text(stringResource(R.string.ai_notice_ok)) } },
            dismissButton = { TextButton(onClick = { gate.showNotice = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
    if (gate.showSignIn) {
        AlertDialog(
            onDismissRequest = { gate.showSignIn = false },
            title = { Text(stringResource(R.string.ai_sign_in_title)) },
            text = { Text(stringResource(R.string.ai_sign_in_body)) },
            confirmButton = { TextButton(onClick = { gate.goSignIn() }) { Text(stringResource(R.string.ai_go_sign_in)) } },
            dismissButton = { TextButton(onClick = { gate.showSignIn = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
