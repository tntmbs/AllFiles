package com.allfiles.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.allfiles.app.BuildConfig
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.notify.Announcements
import com.allfiles.app.ui.common.AppListItem
import com.allfiles.app.update.UpdateState
import kotlinx.coroutines.launch

/** "Check for updates" row in Settings, with download progress and the install step. */
@Composable
fun UpdatesSection() {
    val context = LocalContext.current
    val container = context.appContainer
    val updater = container.updater
    val state by updater.state.collectAsState()
    var askUnknownSources by remember { mutableStateOf(false) }
    var installWhenAllowed by remember { mutableStateOf(false) }

    // Opened from the update notification (or just Settings): check once.
    LaunchedEffect(Unit) {
        if (updater.configured && state is UpdateState.Idle) updater.check()
    }

    fun install() {
        val s = updater.state.value as? UpdateState.Ready ?: return
        if (!updater.canInstall()) { askUnknownSources = true; return }
        updater.install(s.apk)
    }

    // Coming back from the "Install unknown apps" screen: carry on if it was allowed.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && installWhenAllowed && updater.canInstall()) {
                installWhenAllowed = false
                install()
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    val subtitle = when (val s = state) {
        UpdateState.Idle -> stringResource(R.string.update_tap_to_check)
        UpdateState.Checking -> stringResource(R.string.update_checking)
        UpdateState.UpToDate -> stringResource(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
        is UpdateState.Available -> stringResource(R.string.update_available, s.info.versionName)
        is UpdateState.Downloading -> stringResource(R.string.update_downloading, (s.progress * 100).toInt())
        is UpdateState.Ready -> stringResource(R.string.update_ready, s.info.versionName)
        is UpdateState.Failed -> stringResource(s.messageRes)
    }
    val busy = state is UpdateState.Checking || state is UpdateState.Downloading
    AppListItem(
        modifier = Modifier.clickable(enabled = !busy) {
            container.appScope.launch { updater.check() }
        },
        leadingContent = { Icon(Icons.Filled.SystemUpdate, null) },
        headlineContent = { Text(stringResource(R.string.update_check)) },
        supportingContent = { Text(subtitle) },
    )
    when (val s = state) {
        is UpdateState.Downloading -> LinearProgressIndicator(
            progress = { s.progress },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        is UpdateState.Available -> Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            val notes = if (Announcements.appLanguage() == "he") s.info.notesHe ?: s.info.notes else s.info.notes
            if (!notes.isNullOrBlank()) {
                Text(notes, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content))
            }
            Button(onClick = { updater.markStarting(s.info); com.allfiles.app.update.UpdateDownloadWorker.start(context, s.info) }, modifier = Modifier.padding(top = 6.dp)) {
                Text(stringResource(R.string.update_download))
            }
        }
        is UpdateState.Ready -> Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Button(onClick = { install() }) { Text(stringResource(R.string.update_install)) }
        }
        else -> Unit
    }

    if (askUnknownSources) {
        AlertDialog(
            onDismissRequest = { askUnknownSources = false },
            title = { Text(stringResource(R.string.update_permission_title)) },
            text = { Text(stringResource(R.string.update_permission_body)) },
            confirmButton = {
                TextButton(onClick = {
                    askUnknownSources = false
                    installWhenAllowed = true
                    runCatching { context.startActivity(updater.unknownSourcesIntent()) }
                }) { Text(stringResource(R.string.update_permission_open)) }
            },
            dismissButton = { TextButton(onClick = { askUnknownSources = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
