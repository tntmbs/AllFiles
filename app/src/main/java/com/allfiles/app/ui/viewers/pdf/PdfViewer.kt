@file:OptIn(androidx.pdf.ExperimentalPdfApi::class)

package com.allfiles.app.ui.viewers.pdf

import android.app.Application
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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

/** View-only PDF fragment (phones without annotation support). */
class PlainPdfFragment : PdfViewerFragment() {
    var callbacks: PdfCallbacks? = null

    override fun onLoadDocumentSuccess(document: androidx.pdf.PdfDocument) {
        super.onLoadDocumentSuccess(document)
        callbacks?.onLoaded()
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        callbacks?.onLoadError(error)
    }
}

/** PDF fragment with drawing, highlighting and form filling. */
class EditPdfFragment : EditablePdfViewerFragment() {
    var callbacks: PdfCallbacks? = null

    override fun onLoadDocumentSuccess(document: androidx.pdf.PdfDocument) {
        super.onLoadDocumentSuccess(document)
        callbacks?.onLoaded()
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
    /** True when the androidx.pdf viewer failed (or is too slow) on this phone: show the built-in renderer instead. */
    var useFallback by mutableStateOf(false)
        private set

    /** Changing this creates a fresh fragment (used to throw away drafts and to show the saved file). */
    var fragmentKey by mutableIntStateOf(0)
        private set

    var editFragment: EditPdfFragment? = null
    var plainFragment: PdfViewerFragment? = null

    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)
    private var pendingWrite: CompletableDeferred<PdfWriteHandle>? = null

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
            dirtyState = editingState && f != null && runCatching { f.hasUnsavedChanges }.getOrDefault(false)
            delay(500)
        }
    }

    override val canPrintHtml: Boolean get() = false
    override val canEdit: Boolean get() = !useFallback && editSupported && loaded && editFragment != null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        val f = editFragment ?: return
        runCatching { f.isEditModeEnabled = true }.onSuccess { editingState = true }
    }

    override fun discardChanges() {
        editingState = false
        dirtyState = false
        loaded = false
        fragmentKey++ // a new fragment reloads the file without the drafts
    }

    override suspend fun serialize(): ByteArray {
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
        loaded = false
        fragmentKey++ // show the saved file
    }

    override fun onCleared() {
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

    // If the androidx.pdf viewer hasn't shown the file after a while, it is probably stuck on this phone.
    LaunchedEffect(vm, vm.fragmentKey) {
        delay(8_000)
        if (!vm.loaded && !vm.useFallback) {
            Log.w("AllFiles-PDF", "androidx.pdf didn't load in time; using the built-in viewer")
            vm.switchToFallback()
        }
    }
    if (vm.useFallback) {
        SimplePdfViewer(file.readUri)
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (vm.isEditing) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.af_pdf_edit_note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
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
            if (vm.loaded && !vm.isEditing) {
                SmallFloatingActionButton(
                    onClick = { runCatching { vm.searchFragment()?.isTextSearchActive = true } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) { Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.action_find)) }
            }
        }
    }
}
