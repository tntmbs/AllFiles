package com.allfiles.app.ui.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.allfiles.app.BuildConfig
import com.allfiles.app.R
import com.allfiles.app.ui.common.AppListItem
import com.allfiles.app.appContainer
import com.allfiles.app.data.ThemeMode
import com.allfiles.app.ui.common.BackButton
import kotlinx.coroutines.launch

/** "" = follow the phone, "iw" = Hebrew, "en" = English. */
private fun currentLanguageTag(): String {
    val locales = AppCompatDelegate.getApplicationLocales()
    if (locales.isEmpty) return ""
    val lang = locales[0]?.language ?: return ""
    return if (lang == "he" || lang == "iw") "iw" else "en"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onOpenLicenses: () -> Unit, onSignIn: () -> Unit = {}, onOpenLibrary: () -> Unit = {}) {
    val context = LocalContext.current
    val settings = context.appContainer.settings
    val scope = rememberCoroutineScope()
    val theme by settings.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
    var languageDialog by remember { mutableStateOf(false) }
    var themeDialog by remember { mutableStateOf(false) }
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    fun message(res: Int) { scope.launch { snackbar.showSnackbar(context.getString(res)) } }

    val languageLabel = when (currentLanguageTag()) {
        "iw" -> stringResource(R.string.language_hebrew)
        "en" -> stringResource(R.string.language_english)
        else -> stringResource(R.string.language_system)
    }
    val themeLabel = when (theme) {
        ThemeMode.SYSTEM -> stringResource(R.string.theme_system)
        ThemeMode.LIGHT -> stringResource(R.string.theme_light)
        ThemeMode.DARK -> stringResource(R.string.theme_dark)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_title)) }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionTitle(stringResource(R.string.settings_section_general))
            AppListItem(
                modifier = Modifier.clickable { languageDialog = true },
                leadingContent = { Icon(Icons.Filled.Language, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.settings_language)) },
                supportingContent = { Text(languageLabel) },
            )
            AppListItem(
                modifier = Modifier.clickable { themeDialog = true },
                leadingContent = { Icon(Icons.Filled.DarkMode, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.settings_theme)) },
                supportingContent = { Text(themeLabel) },
            )
            AppListItem(
                modifier = Modifier.clickable(onClick = onOpenLibrary),
                leadingContent = { Icon(Icons.Filled.Folder, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.library_folders_title)) },
                supportingContent = { Text(stringResource(R.string.library_folders_desc)) },
            )
            val voiceAutoSend by settings.voiceAutoSend.collectAsStateWithLifecycle(initialValue = true)
            SwitchRow(Icons.Filled.KeyboardVoice, R.string.settings_voice_auto_send, R.string.settings_voice_auto_send_desc, voiceAutoSend) {
                scope.launch { settings.setVoiceAutoSend(it) }
            }
            HorizontalDivider()
            AccountSection(onSignIn = onSignIn, onMessage = ::message)
            NotificationsSection()
            SectionTitle(stringResource(R.string.settings_section_about))
            AppListItem(
                leadingContent = { Icon(Icons.Filled.Info, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.settings_version)) },
                supportingContent = { Text("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})") },
            )
            UpdatesSection()
            AppListItem(
                modifier = Modifier.clickable(onClick = onOpenLicenses),
                leadingContent = { Icon(Icons.Filled.Policy, contentDescription = null) },
                headlineContent = { Text(stringResource(R.string.settings_licenses)) },
            )
        }
    }

    if (languageDialog) {
        ChoiceDialog(
            title = stringResource(R.string.settings_language),
            options = listOf(
                "" to stringResource(R.string.language_system),
                "iw" to stringResource(R.string.language_hebrew),
                "en" to stringResource(R.string.language_english),
            ),
            selected = currentLanguageTag(),
            onSelect = { tag ->
                languageDialog = false
                val list = if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag)
                // Recreates the activity in the new language; AppCompat stores the choice (also on Android 12 and below).
                AppCompatDelegate.setApplicationLocales(list)
                // Announcements come in the app's language: switch the topic.
                context.appContainer.appScope.launch { com.allfiles.app.notify.Announcements.sync(context.applicationContext) }
            },
            onDismiss = { languageDialog = false },
        )
    }
    if (themeDialog) {
        ChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = listOf(
                ThemeMode.SYSTEM to stringResource(R.string.theme_system),
                ThemeMode.LIGHT to stringResource(R.string.theme_light),
                ThemeMode.DARK to stringResource(R.string.theme_dark),
            ),
            selected = theme,
            onSelect = { mode -> themeDialog = false; scope.launch { settings.setThemeMode(mode) } },
            onDismiss = { themeDialog = false },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    AppListItem(
                        modifier = Modifier.selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) }),
                        leadingContent = { RadioButton(selected = value == selected, onClick = null) },
                        headlineContent = { Text(label) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** One open-source library used by the app. */
private data class Library(val name: String, val license: String, val url: String)

private val LIBRARIES = listOf(
    Library("AndroidX (AppCompat, Core, Activity, Lifecycle, Navigation, Room, DataStore, WorkManager, SplashScreen, Print, DocumentFile)", "Apache License 2.0", "https://developer.android.com/jetpack/androidx"),
    Library("Jetpack Compose & Material 3", "Apache License 2.0", "https://developer.android.com/jetpack/compose"),
    Library("Material Components for Android", "Apache License 2.0", "https://github.com/material-components/material-components-android"),
    Library("Kotlin & kotlinx.coroutines", "Apache License 2.0", "https://kotlinlang.org"),
    Library("Coil (image loading)", "Apache License 2.0", "https://github.com/coil-kt/coil"),
    Library("commonmark-java (Markdown)", "BSD 2-Clause License", "https://github.com/commonmark/commonmark-java"),
    Library("AndroidX PDF (viewer and editor)", "Apache License 2.0", "https://developer.android.com/jetpack/androidx/releases/pdf"),
    Library("Apache POI (Word, Excel, PowerPoint)", "Apache License 2.0", "https://poi.apache.org"),
    Library("poi-on-android (POI packaging for Android)", "Apache License 2.0", "https://github.com/centic9/poi-on-android"),
    Library("Apache XMLBeans, Commons IO, Commons Compress, Commons Codec, Commons Lang, Commons Collections, Commons Math, Commons Logging", "Apache License 2.0", "https://commons.apache.org"),
    Library("Aalto XML", "Apache License 2.0", "https://github.com/FasterXML/aalto-xml"),
    Library("SparseBitSet", "Apache License 2.0", "https://github.com/brettwooldridge/SparseBitSet"),
    Library("Log4j API", "Apache License 2.0", "https://logging.apache.org/log4j"),
    Library("curvesapi", "BSD 3-Clause License", "https://github.com/virtuald/curvesapi"),
    Library("Media3 / ExoPlayer (audio and video)", "Apache License 2.0", "https://github.com/androidx/media"),
    Library("JSyn (MIDI synthesizer)", "Apache License 2.0", "https://github.com/philburk/jsyn"),
    Library("android-libarchive", "Apache License 2.0", "https://github.com/zhanghai/AndroidLibArchive"),
    Library("libarchive (ZIP, RAR, 7z, TAR...)", "BSD 2-Clause License", "https://libarchive.org"),
    Library("Jackcess (Access databases)", "Apache License 2.0", "https://jackcess.sourceforge.io"),
    Library("AndroidX ExifInterface", "Apache License 2.0", "https://developer.android.com/jetpack/androidx/releases/exifinterface"),
    Library("Firebase Authentication & Cloud Messaging", "Apache License 2.0", "https://github.com/firebase/firebase-android-sdk"),
    Library("AndroidX Credential Manager & Google Identity", "Apache License 2.0", "https://developer.android.com/identity/sign-in/credential-manager"),
    Library("ML Kit document scanner and text recognition", "ML Kit Terms of Service", "https://developers.google.com/ml-kit/terms"),
    Library("Tesseract OCR and its Hebrew and English models", "Apache License 2.0", "https://github.com/tesseract-ocr/tesseract"),
    Library("Tesseract4Android", "Apache License 2.0", "https://github.com/adaptech-cz/Tesseract4Android"),
    Library("Leptonica", "BSD 2-Clause License", "http://www.leptonica.org"),
    Library("PdfBox-Android", "Apache License 2.0", "https://github.com/TomRoush/PdfBox-Android"),
    Library("OkHttp", "Apache License 2.0", "https://square.github.io/okhttp"),
    Library("kotlinx.serialization", "Apache License 2.0", "https://github.com/Kotlin/kotlinx.serialization"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_licenses)) }, navigationIcon = { BackButton(onBack) }) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Text(
                    stringResource(R.string.licenses_intro),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(LIBRARIES) { lib ->
                AppListItem(
                    headlineContent = { Text(lib.name) },
                    supportingContent = { Text(lib.license + "\n" + lib.url) },
                )
                HorizontalDivider()
            }
        }
    }
}

