package com.allfiles.app.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.auth.AuthException
import com.allfiles.app.notify.Announcements
import com.allfiles.app.notify.TipsWorker
import com.allfiles.app.ui.common.AppListItem
import kotlinx.coroutines.launch

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun AccountSection(onSignIn: () -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val auth = context.appContainer.auth
    val account by auth.account.collectAsState()
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    SettingsSectionTitle(stringResource(R.string.settings_section_account))
    val acc = account
    when {
        !auth.available -> AppListItem(
            leadingContent = { Icon(Icons.Filled.AccountCircle, null) },
            headlineContent = { Text(stringResource(R.string.account_not_available)) },
        )
        acc == null -> AppListItem(
            modifier = Modifier.clickable(onClick = onSignIn),
            leadingContent = { Icon(Icons.Filled.AccountCircle, null) },
            headlineContent = { Text(stringResource(R.string.account_sign_in)) },
            supportingContent = { Text(stringResource(R.string.account_sign_in_why)) },
        )
        else -> {
            AppListItem(
                modifier = if (!acc.verified) Modifier.clickable(onClick = onSignIn) else Modifier,
                leadingContent = { Icon(Icons.Filled.AccountCircle, null) },
                headlineContent = { Text(acc.email ?: "") },
                supportingContent = {
                    Text(stringResource(if (acc.verified) R.string.account_verified else R.string.account_not_verified))
                },
            )
            AppListItem(
                modifier = Modifier.clickable(enabled = !busy) { scope.launch { auth.signOut() } },
                leadingContent = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
                headlineContent = { Text(stringResource(R.string.auth_sign_out)) },
            )
            AppListItem(
                modifier = Modifier.clickable(enabled = !busy) { confirmDelete = true },
                leadingContent = { Icon(Icons.Filled.DeleteForever, null, tint = MaterialTheme.colorScheme.error) },
                headlineContent = { Text(stringResource(R.string.account_delete), color = MaterialTheme.colorScheme.error) },
            )
        }
    }
    HorizontalDivider()

    if (confirmDelete && acc != null) {
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.account_delete)) },
            text = {
                Column {
                    Text(stringResource(if (acc.google) R.string.account_delete_body_google else R.string.account_delete_body))
                    if (!acc.google) {
                        OutlinedTextField(
                            value = password, onValueChange = { password = it }, singleLine = true,
                            label = { Text(stringResource(R.string.auth_password)) },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && (acc.google || password.isNotEmpty()),
                    onClick = {
                        val activity = context.findActivity() ?: return@TextButton
                        busy = true
                        scope.launch {
                            try {
                                auth.deleteAccount(activity, password)
                                confirmDelete = false
                                onMessage(R.string.account_deleted)
                            } catch (e: AuthException) {
                                onMessage(e.messageRes)
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
fun NotificationsSection() {
    val context = LocalContext.current
    val container = context.appContainer
    val settings = container.settings
    val scope = rememberCoroutineScope()
    val tips by settings.tipsEnabled.collectAsState(initial = true)
    val announcements by settings.announcementsEnabled.collectAsState(initial = true)
    val updates by settings.updatesEnabled.collectAsState(initial = true)

    SettingsSectionTitle(stringResource(R.string.settings_section_notifications))
    SwitchRow(Icons.Filled.SystemUpdate, R.string.notif_updates, R.string.notif_updates_desc, updates) {
        scope.launch { settings.setUpdatesEnabled(it); com.allfiles.app.notify.Announcements.sync(context.applicationContext) }
    }
    SwitchRow(Icons.Filled.Lightbulb, R.string.notif_tips, R.string.notif_tips_desc, tips) { on ->
        scope.launch {
            settings.setTipsEnabled(on)
            if (on) TipsWorker.schedule(context) else TipsWorker.cancel(context)
        }
    }
    if (container.auth.available) {
        SwitchRow(Icons.Filled.Campaign, R.string.notif_announcements, R.string.notif_announcements_desc, announcements) { on ->
            container.appScope.launch { settings.setAnnouncementsEnabled(on); Announcements.sync(context.applicationContext) }
        }
    }
    AppListItem(
        modifier = Modifier.clickable {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            runCatching { context.startActivity(intent) }
        },
        leadingContent = { Icon(Icons.Filled.NotificationsActive, null) },
        headlineContent = { Text(stringResource(R.string.notif_system_settings)) },
        supportingContent = { Text(stringResource(R.string.notif_system_settings_desc)) },
    )
    HorizontalDivider()
}

@Composable
internal fun SwitchRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, desc: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    AppListItem(
        modifier = Modifier.clickable { onChange(!checked) },
        leadingContent = { Icon(icon, null) },
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(desc)) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
fun SettingsSectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}
