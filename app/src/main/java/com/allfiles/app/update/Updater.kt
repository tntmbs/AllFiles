package com.allfiles.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.IntentCompat
import com.allfiles.app.BuildConfig
import com.allfiles.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * version.json, attached to every GitHub release (made by .github/workflows/release.yml):
 * { "versionCode": 2, "versionName": "0.2.0", "apkName": "AllFiles-0.2.0.apk", "sha256": "…", "notes": "…", "notesHe": "…" }
 */
@Serializable
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkName: String,
    val sha256: String,
    val minSdk: Int = 28,
    val notes: String? = null,
    val notesHe: String? = null,
)

object Versions {
    /** True when [remote] is newer than the installed [current] build. */
    fun isNewer(remote: Int, current: Int) = remote > current

    /** Compares "1.2.10" with "1.2.9" number by number (used only for display ordering and tests). */
    fun compareNames(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrNull(i) ?: 0).compareTo(pb.getOrNull(i) ?: 0)
            if (c != 0) return c
        }
        return 0
    }

    /** Only plain file names, so a bad version.json can't point the download somewhere else. */
    fun safeApkName(name: String) = Regex("[A-Za-z0-9._-]{1,100}\\.apk").matches(name)

    fun sha256Hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateState
    data class Ready(val info: UpdateInfo, val apk: File) : UpdateState
    data class Failed(val messageRes: Int) : UpdateState
}

/** In-app updates from the GitHub releases of BuildConfig.UPDATE_REPO. */
class Updater(private val context: Context) {
    private val repo = BuildConfig.UPDATE_REPO
    val configured: Boolean get() = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    private fun releaseUrl(file: String) = "https://github.com/$repo/releases/latest/download/$file"

    /** Fetches version.json. Returns the info if it is newer than this build, else null. */
    suspend fun fetch(): UpdateInfo? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(releaseUrl("version.json")).header("Accept", "application/json").build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 404) return@withContext null // no release yet
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val info = json.decodeFromString(UpdateInfo.serializer(), resp.body.string())
            if (!Versions.safeApkName(info.apkName) || info.sha256.length != 64) throw IOException("bad version.json")
            info.takeIf { Versions.isNewer(it.versionCode, BuildConfig.VERSION_CODE) && Build.VERSION.SDK_INT >= it.minSdk }
        }
    }

    suspend fun check() {
        if (!configured) { _state.value = UpdateState.Failed(R.string.update_not_configured); return }
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Checking
        _state.value = try {
            fetch()?.let { info -> downloaded(info)?.let { UpdateState.Ready(info, it) } ?: UpdateState.Available(info) } ?: UpdateState.UpToDate
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateState.Failed(R.string.update_check_failed)
        }
    }

    /** An APK for [info] that was already downloaded (e.g. in the background) and still passes the check. */
    suspend fun downloaded(info: UpdateInfo): File? = withContext(Dispatchers.IO) {
        val f = File(File(context.cacheDir, "updates"), info.apkName)
        if (!f.isFile) return@withContext null
        val digest = MessageDigest.getInstance("SHA-256")
        runCatching { f.inputStream().use { input -> val buf = ByteArray(64 * 1024); while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) } } }
            .getOrElse { return@withContext null }
        f.takeIf { Versions.sha256Hex(digest.digest()).equals(info.sha256, ignoreCase = true) }
    }

    /** Shows that a background download is about to start (it may wait for the internet). */
    fun markStarting(info: UpdateInfo) { _state.value = UpdateState.Downloading(info, 0f) }

    /** Downloads the APK into the app's private cache and checks its SHA-256 against version.json. */
    suspend fun download(info: UpdateInfo) {
        _state.value = UpdateState.Downloading(info, 0f)
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // old downloads
        val target = File(dir, info.apkName)
        try {
            withContext(Dispatchers.IO) {
                val req = Request.Builder().url("https://github.com/$repo/releases/download/v${info.versionName}/${info.apkName}").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    val body = resp.body
                    val total = body.contentLength()
                    val digest = MessageDigest.getInstance("SHA-256")
                    var done = 0L
                    var lastShown = 0f
                    body.byteStream().use { input ->
                        target.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                done += n
                                if (done > 300L * 1024 * 1024) throw IOException("too big")
                                if (total > 0) {
                                    val p = done.toFloat() / total
                                    if (p - lastShown >= 0.01f) { lastShown = p; _state.value = UpdateState.Downloading(info, p) }
                                }
                            }
                        }
                    }
                    if (!Versions.sha256Hex(digest.digest()).equals(info.sha256, ignoreCase = true)) {
                        throw SecurityException("checksum")
                    }
                }
            }
            _state.value = UpdateState.Ready(info, target)
        } catch (e: CancellationException) {
            target.delete()
            _state.value = UpdateState.Available(info)
            throw e
        } catch (e: SecurityException) {
            target.delete()
            _state.value = UpdateState.Failed(R.string.update_bad_checksum)
        } catch (e: Exception) {
            target.delete()
            _state.value = UpdateState.Failed(R.string.update_download_failed)
        }
    }

    /** Android asks the user once to allow AllFiles to install apps. */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /**
     * Hands the APK to Android's installer. Android shows its own confirmation, and refuses the update if it
     * isn't signed with the same key as the installed app.
     */
    fun install(apk: File): Boolean = try {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java), flags)
            session.commit(pi.intentSender)
        }
        true
    } catch (e: Exception) {
        _state.value = UpdateState.Failed(R.string.update_install_failed)
        false
    }
}

/** Gets the installer's answer; when Android needs the user to confirm, opens its confirmation screen. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirm) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // the app restarts as the new version
            else -> android.widget.Toast.makeText(context, R.string.update_install_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
