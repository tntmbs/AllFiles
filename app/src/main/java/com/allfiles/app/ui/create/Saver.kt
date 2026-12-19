package com.allfiles.app.ui.create

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.FileTooLargeException
import com.allfiles.app.files.LowStorageException
import com.allfiles.app.files.convert.NothingToConvertException
import com.allfiles.app.files.pdf.PdfProtectedException
import com.allfiles.app.ui.file.CreateDocumentAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Saves a finished file where the user chooses. The bytes wait on disk while the system's "save" screen is open. */
class FileSaver(
    private val context: Context,
    private val pending: MutableState<String?>,
    private val launcher: ManagedActivityResultLauncher<Pair<String, String>, Uri?>,
    private val onError: (Int) -> Unit,
) {
    /** [name] without extension. Call from a coroutine; the save screen opens when the data is ready. */
    suspend fun save(bytes: ByteArray, name: String, ext: String, mime: String) {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "pending").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            File(dir, "save-${System.nanoTime()}").apply { writeBytes(bytes) }
        }
        pending.value = file.path
        try {
            launcher.launch(cleanName(name) + "." + ext to mime)
        } catch (_: Exception) {
            file.delete()
            onError(R.string.error_no_app)
        }
    }
}

fun cleanName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), " ").trim().take(100).ifEmpty { "file" }

@Composable
fun rememberFileSaver(onSaved: (Long) -> Unit, onError: (Int) -> Unit, hidden: suspend () -> Boolean = { false }): FileSaver {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pending = rememberSaveable { mutableStateOf<String?>(null) }
    val saved by rememberUpdatedState(onSaved)
    val error by rememberUpdatedState(onError)
    val launcher = rememberLauncherForActivityResult(CreateDocumentAs()) { uri ->
        val file = pending.value?.let { File(it) }
        pending.value = null
        if (uri == null) { file?.delete(); return@rememberLauncherForActivityResult }
        scope.launch {
            val c = context.appContainer
            try {
                val id = withContext(Dispatchers.IO) {
                    if (file == null || !file.exists()) throw java.io.FileNotFoundException()
                    c.fileAccess.writeNew(uri) { out -> file.inputStream().use { it.copyTo(out) } }
                    c.recents.addPicked(uri, hidden = c.settings.privateModeNow() || hidden())
                }
                saved(id)
            } catch (e: Exception) {
                // Don't leave an empty or half-written file behind.
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
                error(errorText(e))
            } finally {
                file?.delete()
            }
        }
    }
    return remember(launcher) { FileSaver(context, pending, launcher) { error(it) } }
}

/** A message for what went wrong while making a file. */
fun errorText(e: Throwable): Int = when (e) {
    is LowStorageException -> R.string.error_low_storage
    is PdfProtectedException -> R.string.convert_protected
    is NothingToConvertException -> R.string.convert_nothing
    is FileTooLargeException, is OutOfMemoryError -> R.string.convert_too_big
    is SecurityException -> R.string.error_no_permission
    is java.io.FileNotFoundException -> R.string.recent_file_not_found
    else -> R.string.convert_failed
}
