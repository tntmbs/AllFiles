package com.allfiles.app.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.auth.AuthException
import com.allfiles.app.ui.settings.findActivity
import kotlinx.coroutines.launch

private enum class AuthMode { SIGN_IN, REGISTER, FORGOT }

/**
 * Sign in / create account / forgot password, plus "Check your e-mail" while the address isn't verified.
 * [onDone] is called when the user is signed in and verified, or chose to continue without an account.
 */
@Composable
fun AuthScreen(onDone: () -> Unit, showSkip: Boolean = true) {
    val context = LocalContext.current
    val auth = context.appContainer.auth
    val settings = context.appContainer.settings
    val account by auth.account.collectAsState()
    val scope = rememberCoroutineScope()

    var mode by rememberSaveable { mutableStateOf(AuthMode.SIGN_IN) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var info by remember { mutableStateOf<Int?>(null) }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        info = null
        scope.launch {
            try {
                block()
            } catch (e: AuthException) {
                message = e.messageRes
            } finally {
                busy = false
            }
        }
    }

    val acc = account
    Scaffold { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            // Same purple-to-coral gradient as the home screen header.
            Box(
                Modifier
                    .size(104.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF4F3FD0), Color(0xFF8A4BD8), Color(0xFFFF6B4A)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(104.dp), tint = Color.White)
            }
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.home_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )

            if (acc != null && !acc.verified) {
                // Signed in but the e-mail address isn't confirmed yet.
                Icon(Icons.Filled.MarkEmailRead, null, Modifier.size(48.dp))
                Text(stringResource(R.string.auth_verify_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.auth_verify_body, acc.email ?: ""), textAlign = TextAlign.Center)
                Button(onClick = { run { if (auth.reload()?.verified == true) onDone() else message = R.string.auth_not_verified_yet } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.auth_i_verified))
                }
                OutlinedButton(onClick = { run { auth.resendVerification(); info = R.string.auth_verification_sent } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.auth_resend))
                }
                TextButton(onClick = onDone) { Text(stringResource(R.string.auth_later)) }
                TextButton(onClick = { scope.launch { auth.signOut() } }) { Text(stringResource(R.string.auth_sign_out)) }
            } else {
                Text(
                    stringResource(
                        when (mode) {
                            AuthMode.SIGN_IN -> R.string.auth_sign_in_title
                            AuthMode.REGISTER -> R.string.auth_register_title
                            AuthMode.FORGOT -> R.string.auth_forgot_title
                        },
                    ),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(stringResource(R.string.auth_why), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                OutlinedTextField(
                    value = email, onValueChange = { email = it }, singleLine = true,
                    label = { Text(stringResource(R.string.auth_email)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
                )
                if (mode != AuthMode.FORGOT) {
                    OutlinedTextField(
                        value = password, onValueChange = { password = it }, singleLine = true,
                        label = { Text(stringResource(R.string.auth_password)) },
                        supportingText = if (mode == AuthMode.REGISTER) { { Text(stringResource(R.string.auth_password_hint)) } } else null,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
                    )
                }
                val ready = email.contains('@') && (mode == AuthMode.FORGOT || password.length >= 6)
                Button(
                    onClick = {
                        when (mode) {
                            AuthMode.SIGN_IN -> run { auth.signIn(email, password); if (auth.account.value?.verified == true) onDone() }
                            AuthMode.REGISTER -> run { auth.register(email, password) }
                            AuthMode.FORGOT -> run { auth.sendPasswordReset(email); info = R.string.auth_reset_sent; mode = AuthMode.SIGN_IN }
                        }
                    },
                    enabled = ready && !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(
                            when (mode) {
                                AuthMode.SIGN_IN -> R.string.auth_sign_in
                                AuthMode.REGISTER -> R.string.auth_register
                                AuthMode.FORGOT -> R.string.auth_send_reset
                            },
                        ),
                    )
                }
                when (mode) {
                    AuthMode.SIGN_IN -> {
                        TextButton(onClick = { mode = AuthMode.FORGOT }) { Text(stringResource(R.string.auth_forgot)) }
                        TextButton(onClick = { mode = AuthMode.REGISTER }) { Text(stringResource(R.string.auth_no_account)) }
                    }
                    else -> TextButton(onClick = { mode = AuthMode.SIGN_IN }) { Text(stringResource(R.string.auth_have_account)) }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                OutlinedButton(
                    onClick = { context.findActivity()?.let { a -> run { auth.signInWithGoogle(a); onDone() } } },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.auth_google)) }
                if (showSkip) {
                    TextButton(onClick = { scope.launch { settings.setSkippedSignIn(true); onDone() } }) {
                        Text(stringResource(R.string.auth_skip))
                    }
                }
            }
            if (busy) CircularProgressIndicator()
            message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
            info?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center) }
        }
    }
}
