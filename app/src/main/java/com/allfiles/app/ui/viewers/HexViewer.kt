package com.allfiles.app.ui.viewers

import android.app.Application
import android.content.ContentResolver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.files.HexBuffer
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Reads any file in pages for the hex viewer, without loading the whole file. Content URIs that cannot
 * seek (pipes) are first copied to the cache folder.
 */
class HexViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val access = app.appContainer.fileAccess
    private var channel: FileChannel? = null
    private var closeable: AutoCloseable? = null
    private val mutex = Mutex()
    private val pages = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 64
    }

    var size by mutableStateOf(-1L)
        private set
    var failed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { openChannel() }
            } catch (e: Exception) {
                failed = true
            }
        }
    }

    private fun openChannel() {
        val uri = file.readUri
        if (uri.scheme == ContentResolver.SCHEME_FILE) {
            val raf = RandomAccessFile(File(uri.path!!), "r")
            closeable = raf
            channel = raf.channel
        } else {
            val pfd = getApplication<Application>().contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("no descriptor")
            val stream = java.io.FileInputStream(pfd.fileDescriptor)
            val ch = stream.channel
            val seekable = try { ch.position(0); ch.size() >= 0 } catch (_: Exception) { false }
            if (seekable) {
                closeable = AutoCloseable { stream.close(); pfd.close() }
                channel = ch
            } else {
                stream.close(); pfd.close()
                val copy = File(getApplication<Application>().cacheDir, "hex/" + file.recent.id)
                access.copyToFile(uri, copy)
                val raf = RandomAccessFile(copy, "r")
                closeable = raf
                channel = raf.channel
            }
        }
        size = channel!!.size()
    }

    // ------------------------------------------------------------- editing

    /** The whole file while editing (files up to [MAX_EDIT_BYTES]); null when viewing. */
    var buffer by mutableStateOf<HexBuffer?>(null)
        private set

    /** Bumped on every change so the rows redraw. */
    var version by mutableStateOf(0)
        private set
    private var savedVersion = 0
    private var loadingEdit by mutableStateOf(false)

    override val canEdit: Boolean get() = size in 0..MAX_EDIT_BYTES && !failed && !loadingEdit
    override val isEditing: Boolean get() = buffer != null
    override val isDirty: Boolean get() = buffer != null && version != savedVersion

    override fun startEditing() {
        if (!canEdit || buffer != null) return
        loadingEdit = true
        viewModelScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { access.readAll(file.readUri, MAX_EDIT_BYTES) }
                buffer = HexBuffer(bytes)
                version = 0
                savedVersion = 0
            } catch (e: Exception) {
                failed = true
            } finally {
                loadingEdit = false
            }
        }
    }

    override fun discardChanges() {
        buffer = null
        version = 0
        savedVersion = 0
    }

    override suspend fun serialize(): ByteArray = buffer?.toByteArray() ?: throw IllegalStateException("not editing")

    override fun markSaved() {
        savedVersion = version
        pages.clear()
        buffer?.let { size = it.size.toLong() }
    }

    private fun changed() {
        version++
    }

    fun overwrite(at: Int, bytes: ByteArray) { buffer?.overwrite(at, bytes); changed() }
    fun insert(at: Int, bytes: ByteArray) { buffer?.insert(at, bytes); changed() }
    fun delete(at: Int, count: Int) { buffer?.delete(at, count); changed() }
    fun undo() { if (buffer?.undo() == true) changed() }
    fun redo() { if (buffer?.redo() == true) changed() }

    /** Size shown: the edited size while editing. */
    val shownSize: Long get() = buffer?.let { version.let { _ -> it.size.toLong() } } ?: size

    /** Returns [length] bytes from [offset] (fewer at the end of the file). */
    suspend fun read(offset: Long, length: Int): ByteArray {
        buffer?.let { return it.slice(offset.toInt(), length) }
        return readFile(offset, length)
    }

    private suspend fun readFile(offset: Long, length: Int): ByteArray = mutex.withLock {
        withContext(Dispatchers.IO) {
            val page = offset / PAGE
            val first = loadPage(page)
            val inPage = (offset - page * PAGE).toInt()
            if (inPage + length <= first.size) first.copyOfRange(inPage, inPage + length)
            else {
                val second = if (first.size == PAGE) loadPage(page + 1) else ByteArray(0)
                val joined = first + second
                joined.copyOfRange(inPage.coerceAtMost(joined.size), (inPage + length).coerceAtMost(joined.size))
            }
        }
    }

    private fun loadPage(page: Long): ByteArray {
        pages[page]?.let { return it }
        val ch = channel ?: return ByteArray(0)
        val buf = ByteBuffer.allocate(PAGE)
        var pos = page * PAGE
        while (buf.hasRemaining()) {
            val n = ch.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        val bytes = buf.array().copyOf(buf.position())
        pages[page] = bytes
        return bytes
    }

    override fun onCleared() {
        runCatching { closeable?.close() }
    }

    companion object {
        const val PAGE = 16 * 1024

        /** Larger files open read-only in the hex viewer (the whole file is kept in memory while editing). */
        const val MAX_EDIT_BYTES = 32L * 1024 * 1024

        fun factory(app: Application, file: OpenedFile) = viewModelFactory {
            initializer { HexViewModel(app, file) }
        }
    }
}

private val HEX = "0123456789ABCDEF".toCharArray()

private fun formatRow(offset: Long, bytes: ByteArray, perRow: Int): String {
    val sb = StringBuilder(10 + perRow * 4)
    val off = java.lang.Long.toHexString(offset).uppercase().padStart(8, '0')
    sb.append(off).append("  ")
    for (i in 0 until perRow) {
        if (i < bytes.size) {
            val v = bytes[i].toInt() and 0xFF
            sb.append(HEX[v shr 4]).append(HEX[v and 0xF]).append(' ')
        } else {
            sb.append("   ")
        }
    }
    sb.append(' ')
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        sb.append(if (v in 0x20..0x7E) v.toChar() else '.')
    }
    return sb.toString()
}

@Composable
fun HexViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit = {}) {
    val app = LocalContext.current.applicationContext as Application
    val vm: HexViewModel = viewModel(key = "hex-${file.recent.id}", factory = HexViewModel.factory(app, file))
    DisposableEffect(vm) {
        onHost(vm)
        onDispose { onHost(null) }
    }
    if (vm.isEditing) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { HexEditor(vm) }
        return
    }

    // Offsets and hex bytes are always shown left-to-right, also in Hebrew.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        when {
            vm.failed -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.error_open_failed), textAlign = TextAlign.Center)
            }
            vm.size < 0 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            vm.size == 0L -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.file_empty)) }
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val perRow = if (maxWidth < 600.dp) 8 else 16
                val rowCount = ((vm.size + perRow - 1) / perRow).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                Column {
                    Text(
                        stringResource(if (vm.size > HexViewModel.MAX_EDIT_BYTES) R.string.hex_size_read_only else R.string.hex_size, vm.size),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    SelectionContainer {
                        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                            items(rowCount) { row ->
                                val offset = row.toLong() * perRow
                                val text by produceState(initialValue = "", offset, perRow) {
                                    value = formatRow(offset, vm.read(offset, perRow), perRow)
                                }
                                Text(
                                    text,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
