package com.allfiles.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.allfiles.app.data.ThemeMode
import com.allfiles.app.notify.Notifications
import com.allfiles.app.ui.AppNavHost
import com.allfiles.app.ui.theme.AllFilesTheme
import com.allfiles.app.ui.theme.LocalIsDark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The single activity. It extends AppCompatActivity (needed for per-app languages on Android 12 and below,
 * and later to host the PDF viewer Fragment).
 */
class MainActivity : AppCompatActivity() {

    /** Events from incoming intents that the UI should react to. */
    sealed interface IncomingEvent {
        data class Open(val recentId: Long) : IncomingEvent
        data object Failed : IncomingEvent
        data object OpenUpdate : IncomingEvent
    }

    val incoming = MutableStateFlow<IncomingEvent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Only handle the launch intent once (not again after rotation or a language change).
        if (savedInstanceState == null) handleIntent(intent)

        val settings = appContainer.settings
        setContent {
            val themeMode by settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
            AllFilesTheme(themeMode) {
                val dark = LocalIsDark.current
                LaunchedEffect(dark) {
                    val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                }
                AppNavHost(incoming = incoming)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        // Tapped an "AI edit is ready" notification: open that file.
        val recentId = intent?.getLongExtra(Notifications.EXTRA_OPEN_RECENT, -1L) ?: -1L
        if (recentId > 0) {
            intent?.removeExtra(Notifications.EXTRA_OPEN_RECENT)
            incoming.value = IncomingEvent.Open(recentId)
            return
        }
        if (intent?.getBooleanExtra(Notifications.EXTRA_OPEN_UPDATE, false) == true) {
            intent.removeExtra(Notifications.EXTRA_OPEN_UPDATE)
            incoming.value = IncomingEvent.OpenUpdate
            return
        }
        val uri = incomingUri(intent) ?: return
        val flags = intent?.flags ?: 0
        lifecycleScope.launch {
            incoming.value = try {
                IncomingEvent.Open(appContainer.recents.addIncoming(uri, flags))
            } catch (e: Exception) {
                android.util.Log.w("AllFiles", "Couldn't open incoming file $uri (action ${intent?.action})", e)
                IncomingEvent.Failed
            }
        }
    }

    private fun incomingUri(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        else -> null
    }
}
