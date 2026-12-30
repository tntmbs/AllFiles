@file:OptIn(androidx.pdf.ExperimentalPdfApi::class)

package com.allfiles.app.ui.viewers.pdf

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.autofill.AutofillManager
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import android.widget.Toast
import com.allfiles.app.appContainer
import com.allfiles.app.files.pdf.PdfPages
import com.allfiles.app.files.pdf.PdfProtectedException
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.pdf.PdfWriteHandle
import androidx.pdf.ink.EditablePdfViewerFragment
import androidx.pdf.viewer.fragment.PdfViewerFragment
import com.allfiles.app.R
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * True when this phone's PDF engine can add annotations (drawing, highlighting) and fill forms.
 * androidx.pdf needs Android 11+ with the "S" SDK extension version 18 or newer (updated through Google Play
 * system updates). Older phones can still view, search and print PDFs.
 */
fun pdfEditingAvailable(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 18

/** What the PDF fragments report back to the view model. */
interface PdfCallbacks {
    fun onLoaded()
    fun onLoadError(error: Throwable)
    fun onEditsApplied(handle: PdfWriteHandle)
    fun onEditsFailed(error: Throwable)
}

/**
 * The library's "This file is protected" box is a password field, so Google's password manager took it for the
 * AllFiles sign-in: it offered the account password there and, worse, afterwards offered to REPLACE the saved
 * account password with the PDF's password. Newer Android asks password managers about password-looking fields
 * even when they are marked as not important, so besides marking the dialog we end the password manager's session
 * when the box appears (closes its pop-up) and when it closes (so no "update password" offer follows).
 */
private fun Fragment.keepPasswordManagersOutOfDialogs() {
    childFragmentManager.registerFragmentLifecycleCallbacks(
        object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                val decor = (f as? DialogFragment)?.dialog?.window?.decorView ?: return
                markNotForAutofill(decor)
                cancelAutofill(decor)
                // The request comes once the field gets focus, just after this; end it again then.
                decor.postDelayed({ cancelAutofill(decor) }, 300)
                decor.postDelayed({ cancelAutofill(decor) }, 900)
            }

            // Paused comes just before the dialog is hidden, which is when a save offer would be made.
            override fun onFragmentPaused(fm: FragmentManager, f: Fragment) {
                if (f is DialogFragment) context?.let { cancelAutofill(it) }
            }

            override fun onFragmentStopped(fm: FragmentManager, f: Fragment) {
                if (f is DialogFragment) context?.let { cancelAutofill(it) }
            }
        },
        false,
    )
}

private fun cancelAutofill(view: View) = cancelAutofill(view.context)

private fun cancelAutofill(context: Context) {
    runCatching { context.getSystemService(AutofillManager::class.java)?.cancel() }
}

private fun markNotForAutofill(view: View) {
    view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    if (view is ViewGroup) for (i in 0 until view.childCount) markNotForAutofill(view.getChildAt(i))
}

/** View-only PDF fragment (phones without annotation support). */
class PlainPdfFragment : PdfViewerFragment() {
    var callbacks: PdfCallbacks? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepPasswordManagersOutOfDialogs()
    }

    override fun onLoadDocumentSuccess(document: androidx.pdf.PdfDocument) {
        super.onLoadDocumentSuccess(document)
        // The library shows its own floating edit button once the file loads; the app has its own pen button.
        runCatching { isToolboxVisible = false }
        callbacks?.onLoaded()
    }

    // The library brings its floating button back whenever the page leaves immersive mode (after a scroll or tap).
    // It sat under the app's search button and opened drawing behind the app's back, so keep it hidden.
    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        runCatching { isToolboxVisible = false }
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        callbacks?.onLoadError(error)
    }
}

/** PDF fragment with drawing, highlighting and form filling. */
class EditPdfFragment : EditablePdfViewerFragment() {
    var callbacks: PdfCallbacks? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keepPasswordManagersOutOfDialogs()
    }

    override fun onLoadDocumentSuccess(document: androidx.pdf.PdfDocument) {
        super.onLoadDocumentSuccess(document)
        // The library shows its own floating edit button once the file loads; the app has its own pen button.
        runCatching { isToolboxVisible = false }
        callbacks?.onLoaded()
    }

    // The library brings its floating button back whenever the page leaves immersive mode (after a scroll or tap).
    // It sat under the app's search button and opened drawing behind the app's back, so keep it hidden.
    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        runCatching { isToolboxVisible = false }
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        callbacks?.onLoadError(error)
    }

    override fun onApplyEditsSuccess(handle: PdfWriteHandle) {
        super.onApplyEditsSuccess(handle)
        callbacks?.onEditsApplied(handle)
    }

    override fun onApplyEditsFailed(error: Throwable) {
        super.onApplyEditsFailed(error)
        callbacks?.onEditsFailed(error)
    }
}

class PdfDocViewModel(app: Application, val file: OpenedFile) : AndroidViewModel(app), DocumentHost, PdfCallbacks {
    val editSupported = runCatching { pdfEditingAvailable() }.getOrDefault(false)

    var loaded by mutableStateOf(false)
        private set
    /** True when the androidx.pdf viewer failed on this phone (or the user chose it): show the built-in renderer. */
    var useFallback by mutableStateOf(false)
        private set
    /** True when the viewer is taking long; offers the simple viewer (it may also just be waiting for a password). */
    var slow by mutableStateOf(false)

    /** Changing this creates a fresh fragment (used to throw away drafts and to show the saved file). */
    var fragmentKey by mutableIntStateOf(0)
        private set

    var editFragment: EditPdfFragment? = null
    var plainFragment: PdfViewerFragment? = null

    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)
    private var pendingWrite: CompletableDeferred<PdfWriteHandle>? = null

    /** Which editor is in use: drawing / forms (androidx.pdf) or pages, text and pictures (PdfBox). */
    var mode by mutableStateOf(PdfEditMode.DRAW)
        private set
    var pages by mutableStateOf<PdfPagesState?>(null)
        private set
    var pagesLoading by mutableStateOf(false)
        private set
    /** Why the page editor couldn't open this file (a string resource), or null. */
    var pagesError by mutableStateOf<Int?>(null)
        private set

    /** Drawing needs androidx.pdf's editor on this phone. */
    val canDraw: Boolean get() = !useFallback && editSupported && editFragment != null

    private fun openPages() {
        if (pages != null || pagesLoading) return
        pagesLoading = true
        pagesError = null
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val bytes = withContext(Dispatchers.IO) { app.appContainer.fileAccess.readAll(file.readUri, MAX_PDF_EDIT_BYTES) }
                pages = PdfPagesState.open(app, viewModelScope, bytes)
            } catch (e: PdfProtectedException) {
                pagesError = R.string.pdf_protected
            } catch (e: Throwable) {
                Log.w("AllFiles-PDF", "Couldn't open the PDF for page editing", e)
                pagesError = R.string.pdf_pages_open_error
            } finally {
                pagesLoading = false
            }
        }
    }

    private fun closePages() {
        pages?.close()
        pages = null
        pagesError = null
    }

    /** Switches editor. Returns false when there are unsaved changes (save or discard them first). */
    fun selectMode(m: PdfEditMode): Boolean {
        if (m == mode) return true
        if (isDirty) return false
        if (m == PdfEditMode.DRAW && !canDraw) return false
        mode = m
        if (m == PdfEditMode.PAGES) {
            runCatching { editFragment?.isEditModeEnabled = false }
            openPages()
        } else {
            closePages()
            runCatching { editFragment?.isEditModeEnabled = true }
        }
        return true
    }

    override fun onLoaded() {
        loaded = true
    }

    override fun onLoadError(error: Throwable) {
        Log.w("AllFiles-PDF", "androidx.pdf couldn't open the file; using the built-in viewer", error)
        switchToFallback()
    }

    fun switchToFallback() {
        if (useFallback) return
        editingState = false
        dirtyState = false
        editFragment?.callbacks = null
        (plainFragment as? PlainPdfFragment)?.callbacks = null
        editFragment = null
        plainFragment = null
        useFallback = true
    }

    override fun onEditsApplied(handle: PdfWriteHandle) {
        pendingWrite?.complete(handle) ?: runCatching { handle.close() }
    }

    override fun onEditsFailed(error: Throwable) {
        pendingWrite?.completeExceptionally(error)
    }

    fun searchFragment(): PdfViewerFragment? = editFragment ?: plainFragment

    /** Polls the fragment for unsaved drawings / form values while editing. */
    suspend fun watchDirty() {
        while (true) {
            val f = editFragment
            dirtyState = editingState && mode == PdfEditMode.DRAW && f != null && runCatching { f.hasUnsavedChanges }.getOrDefault(false)
            delay(500)
        }
    }

    // The AI chat reads the PDF's text (it can't change it). Read once per version of the file.
    override val supportsAiChat: Boolean get() = loaded || useFallback
    private var aiText: Pair<Int, String?>? = null
    override suspend fun aiRead(): com.allfiles.app.ai.AiPayload? {
        val version = fragmentKey
        val text = aiText?.takeIf { it.first == version }?.second ?: withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)
            PdfPages.text(app.appContainer.fileAccess.readAll(file.readUri, MAX_PDF_EDIT_BYTES))
        }.also { aiText = version to it }
        return text?.let { com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TEXT, text = it) }
    }

    override val canPrintHtml: Boolean get() = false
    // Page editing works on every phone (also with the simple viewer); drawing only where androidx.pdf allows it.
    override val canEdit: Boolean get() = loaded || useFallback
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean
        get() = editingState && if (mode == PdfEditMode.PAGES) pages?.dirty == true else dirtyState

    override fun startEditing() {
        if (!canEdit) return
        editingState = true
        if (canDraw) {
            mode = PdfEditMode.DRAW
            runCatching { editFragment?.isEditModeEnabled = true }.onFailure { mode = PdfEditMode.PAGES; openPages() }
        } else {
            mode = PdfEditMode.PAGES
            openPages()
        }
    }

    override fun discardChanges() {
        editingState = false
        dirtyState = false
        closePages()
        loaded = false
        fragmentKey++ // a new fragment reloads the file without the drafts
    }

    override suspend fun verify(bytes: ByteArray): Int? {
        if (mode != PdfEditMode.PAGES) return null
        val want = pages?.pageCount ?: return null
        val ok = withContext(Dispatchers.Default) { runCatching { PdfPages.pageCount(bytes) == want }.getOrDefault(false) }
        return if (ok) null else R.string.error_save_check_format
    }

    override suspend fun serialize(): ByteArray {
        if (mode == PdfEditMode.PAGES) return pages?.takeIf { !it.busy }?.bytes ?: throw IllegalStateException()
        val f = editFragment ?: throw IllegalStateException()
        val deferred = CompletableDeferred<PdfWriteHandle>()
        pendingWrite = deferred
        try {
            f.applyDraftEdits()
            val handle = deferred.await()
            val temp = File(getApplication<Application>().cacheDir, "pdf-save-${System.nanoTime()}.pdf")
            try {
                handle.use { h ->
                    ParcelFileDescriptor.open(
                        temp,
                        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
                    ).use { pfd -> h.writeTo(pfd) }
                }
                return withContext(Dispatchers.IO) { temp.readBytes() }
            } finally {
                temp.delete()
            }
        } finally {
            pendingWrite = null
        }
    }

    override fun markSaved() {
        editingState = false
        dirtyState = false
        closePages()
        loaded = false
        fragmentKey++ // show the saved file
    }

    override fun onCleared() {
        pages?.close()
        editFragment?.callbacks = null
        (plainFragment as? PlainPdfFragment)?.callbacks = null
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { PdfDocViewModel(app, file) } }
    }
}

@Composable
fun PdfViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val vm: PdfDocViewModel = viewModel(key = "pdf-${file.recent.id}", factory = PdfDocViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    LaunchedEffect(vm) { vm.watchDirty() }

    // If the viewer hasn't shown the file after a while it may be stuck on this phone, or it may be waiting for a
    // password. Don't switch on our own (that would hide the password box): offer the simple viewer instead.
    LaunchedEffect(vm, vm.fragmentKey) {
        vm.slow = false
        delay(8_000)
        if (!vm.loaded && !vm.useFallback) {
            Log.w("AllFiles-PDF", "androidx.pdf is slow to load; offering the built-in viewer")
            vm.slow = true
        }
    }
    val pagesMode = vm.isEditing && vm.mode == PdfEditMode.PAGES
    if (vm.useFallback) {
        if (pagesMode) Column(Modifier.fillMaxSize()) { EditBar(vm); PagesArea(vm, Modifier.weight(1f).fillMaxWidth()) }
        else key(vm.fragmentKey) { SimplePdfViewer(file.readUri) }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (vm.isEditing) EditBar(vm)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(vm.fragmentKey) {
                if (vm.editSupported) {
                    AndroidFragment<EditPdfFragment>(Modifier.fillMaxSize()) { f ->
                        f.callbacks = vm
                        vm.editFragment = f
                        runCatching {
                            f.isToolboxVisible = false
                            if (f.documentUri == null) f.documentUri = file.readUri
                        }
                    }
                } else {
                    AndroidFragment<PlainPdfFragment>(Modifier.fillMaxSize()) { f ->
                        f.callbacks = vm
                        vm.plainFragment = f
                        runCatching {
                            f.isToolboxVisible = false
                            if (f.documentUri == null) f.documentUri = file.readUri
                        }
                    }
                }
            }
            if (vm.slow && !vm.loaded) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.large,
                    shadowElevation = 4.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp),
                ) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.pdf_slow_note),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.switchToFallback() }) { Text(stringResource(R.string.pdf_open_simple)) }
                    }
                }
            }
            if (vm.loaded && !vm.isEditing) {
                SmallFloatingActionButton(
                    onClick = { runCatching { vm.searchFragment()?.isTextSearchActive = true } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) { Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.action_find)) }
            }
            // The page editor covers the viewer (which stays loaded, so switching back to drawing is quick).
            if (pagesMode) PagesArea(vm, Modifier.fillMaxSize())
        }
    }
}

enum class PdfEditMode { DRAW, PAGES }

/** The note above the editor, with the choice between drawing and page editing. */
@Composable
private fun EditBar(vm: PdfDocViewModel) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (vm.canDraw) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(PdfEditMode.DRAW to R.string.pdf_mode_draw, PdfEditMode.PAGES to R.string.pdf_mode_pages).forEach { (m, label) ->
                        FilterChip(
                            selected = vm.mode == m,
                            onClick = { if (!vm.selectMode(m)) Toast.makeText(context, R.string.pdf_save_first, Toast.LENGTH_LONG).show() },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
            }
            Text(
                stringResource(if (vm.mode == PdfEditMode.PAGES) R.string.pdf_pages_note else R.string.af_pdf_edit_note),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PagesArea(vm: PdfDocViewModel, modifier: Modifier) {
    val state = vm.pages
    when {
        state != null -> PdfPagesEditor(state, modifier)
        vm.pagesError != null -> Box(modifier.background(MaterialTheme.colorScheme.surface).padding(32.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(vm.pagesError!!), style = MaterialTheme.typography.bodyLarge)
        }
        else -> Box(modifier.background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}
