package com.allfiles.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.allfiles.app.MainActivity
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.ui.auth.AuthScreen
import com.allfiles.app.ui.file.FileScreen
import com.allfiles.app.ui.file.OpenMode
import com.allfiles.app.ui.home.HomeScreen
import com.allfiles.app.ui.settings.LicensesScreen
import com.allfiles.app.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

object Routes {
    const val HOME = "home"
    const val AUTH = "auth"
    const val SETTINGS = "settings"
    const val LICENSES = "licenses"
    const val FILE = "file/{id}?mode={mode}"
    const val CATEGORY = "category/{name}"
    const val SEARCH = "search"
    const val CLEANER = "cleaner"
    const val TRASH = "trash"
    const val VAULT = "vault"
    const val LIBRARY = "library"
    const val NEW_FILE = "new"
    const val CONVERT = "convert?id={id}"
    const val SCAN = "scan"
    const val LIVE_SCAN = "scan/live"
    fun convert(recentId: Long = 0) = "convert?id=$recentId"
    fun category(c: com.allfiles.app.files.FileCategory) = "category/${c.name}"
    fun file(id: Long, mode: OpenMode = OpenMode.AUTO) = "file/$id?mode=${mode.name}"
}

@Composable
fun AppNavHost(incoming: MutableStateFlow<MainActivity.IncomingEvent?>) {
    val context = LocalContext.current
    val container = context.appContainer
    val skipped by container.settings.skippedSignIn.collectAsState(initial = null)
    val account by container.auth.account.collectAsState()

    // Wait until we know whether to show the sign-in screen first (a few milliseconds).
    val skip = skipped ?: run { Box(Modifier.fillMaxSize()); return }
    // Decided once: the start screen must not change while the app runs.
    val start = remember { if (container.auth.available && account == null && !skip) Routes.AUTH else Routes.HOME }

    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val event by incoming.collectAsState()

    LaunchedEffect(event) {
        when (val e = event) {
            is MainActivity.IncomingEvent.Open -> {
                incoming.value = null
                nav.navigate(Routes.file(e.recentId)) { launchSingleTop = true }
            }
            MainActivity.IncomingEvent.OpenUpdate -> {
                incoming.value = null
                nav.navigate(Routes.SETTINGS) { launchSingleTop = true }
            }
            MainActivity.IncomingEvent.Failed -> {
                incoming.value = null
                snackbar.showSnackbar(context.getString(R.string.error_open_failed))
            }
            null -> {}
        }
    }

    NavHost(navController = nav, startDestination = start) {
        composable(Routes.AUTH) {
            AuthScreen(onDone = {
                // Opened from a file or Settings: go back there. Opened at start-up: go on to Home.
                if (nav.previousBackStackEntry != null) nav.popBackStack()
                else nav.navigate(Routes.HOME) { popUpTo(Routes.AUTH) { inclusive = true } }
            })
        }
        composable(Routes.HOME) {
            HomeScreen(
                snackbar = snackbar,
                onOpenRecent = { id -> nav.navigate(Routes.file(id)) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                onOpenCategory = { nav.navigate(Routes.category(it)) },
                onOpenSearch = { nav.navigate(Routes.SEARCH) },
                onOpenCleaner = { nav.navigate(Routes.CLEANER) },
                onOpenTrash = { nav.navigate(Routes.TRASH) },
                onOpenVault = { nav.navigate(Routes.VAULT) },
                onNewFile = { nav.navigate(Routes.NEW_FILE) },
                onScan = { nav.navigate(Routes.SCAN) },
                onConvert = { nav.navigate(Routes.convert()) },
            )
        }
        composable(Routes.CATEGORY, arguments = listOf(navArgument("name") { type = NavType.StringType })) { entry ->
            val cat = runCatching { com.allfiles.app.files.FileCategory.valueOf(entry.arguments?.getString("name") ?: "") }
                .getOrDefault(com.allfiles.app.files.FileCategory.PDF)
            com.allfiles.app.ui.organize.CategoryScreen(
                category = cat, onBack = { nav.popBackStack() },
                onOpen = { nav.navigate(Routes.file(it)) }, onManageFolders = { nav.navigate(Routes.LIBRARY) },
            )
        }
        composable(Routes.SEARCH) {
            com.allfiles.app.ui.organize.SearchScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) }, onManageFolders = { nav.navigate(Routes.LIBRARY) })
        }
        composable(Routes.CLEANER) {
            com.allfiles.app.ui.organize.CleanerScreen(
                onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) },
                onManageFolders = { nav.navigate(Routes.LIBRARY) }, onOpenTrash = { nav.navigate(Routes.TRASH) },
            )
        }
        composable(Routes.TRASH) { com.allfiles.app.ui.organize.TrashScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.VAULT) { com.allfiles.app.ui.organize.VaultScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) }) }
        composable(Routes.LIBRARY) { com.allfiles.app.ui.organize.LibraryFoldersScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.NEW_FILE) {
            // The new file opens in place of this screen, so Back goes home.
            com.allfiles.app.ui.create.NewFileScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate(Routes.file(id)) { popUpTo(Routes.NEW_FILE) { inclusive = true } } })
        }
        composable(Routes.CONVERT, arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = 0L })) { entry ->
            com.allfiles.app.ui.create.ConvertScreen(entry.arguments?.getLong("id") ?: 0L, onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) })
        }
        composable(Routes.SCAN) {
            com.allfiles.app.ui.scan.ScanScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) }, onLive = { nav.navigate(Routes.LIVE_SCAN) })
        }
        composable(Routes.LIVE_SCAN) {
            com.allfiles.app.ui.scan.LiveScanScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(Routes.file(it)) })
        }
        composable(
            Routes.FILE,
            arguments = listOf(
                navArgument("id") { type = NavType.LongType },
                navArgument("mode") { type = NavType.StringType; defaultValue = OpenMode.AUTO.name },
            ),
        ) { entry ->
            val id = entry.arguments?.getLong("id") ?: 0L
            val mode = runCatching { OpenMode.valueOf(entry.arguments?.getString("mode") ?: "") }.getOrDefault(OpenMode.AUTO)
            com.allfiles.app.ui.organize.FileLockGate(id, onBack = { nav.popBackStack() }) {
                FileScreen(
                    recentId = id,
                    mode = mode,
                    onBack = { nav.popBackStack() },
                    onOpenAs = { newMode -> nav.navigate(Routes.file(id, newMode)) },
                    onOpenFile = { other -> nav.navigate(Routes.file(other)) },
                    onSignIn = { nav.navigate(Routes.AUTH) },
                    onConvert = { nav.navigate(Routes.convert(id)) },
                )
            }
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { nav.popBackStack() },
                onOpenLicenses = { nav.navigate(Routes.LICENSES) },
                onSignIn = { nav.navigate(Routes.AUTH) },
                onOpenLibrary = { nav.navigate(Routes.LIBRARY) },
            )
        }
        composable(Routes.LICENSES) {
            LicensesScreen(onBack = { nav.popBackStack() })
        }
    }

    val backStack by nav.currentBackStackEntryAsState()
    NotificationPermissionPrompt(onHome = backStack?.destination?.route == Routes.HOME)
}

/**
 * Android 13+ needs permission to show notifications. We ask once, on the home screen, after the user
 * signed in / skipped sign-in (or opened a first file), with a short explanation first.
 */
@Composable
private fun NotificationPermissionPrompt(onHome: Boolean) {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val settings = context.appContainer.settings
    val asked by settings.permissionAsked.collectAsState(initial = true)
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (!onHome || asked || granted) return
    AlertDialog(
        onDismissRequest = { scope.launch { settings.setPermissionAsked() } },
        title = { Text(stringResource(R.string.notif_permission_title)) },
        text = { Text(stringResource(R.string.notif_permission_body)) },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { settings.setPermissionAsked() }
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }) { Text(stringResource(R.string.action_continue)) }
        },
        dismissButton = {
            TextButton(onClick = { scope.launch { settings.setPermissionAsked() } }) { Text(stringResource(R.string.action_not_now)) }
        },
    )
}
