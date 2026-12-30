package com.allfiles.app.ui.viewers.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.media.SongInfo
import com.allfiles.app.files.media.SongTags
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.viewers.office.rememberPicturePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Bigger songs aren't edited: the whole file is rewritten from memory. */
private const val MAX_SONG_BYTES = 100L * 1024 * 1024
private const val COVER_PX = 1000

/** Edits a song's title, artist, album, cover and so on (see [SongTags]). */
class SongViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private val ext = file.type.extension
    private var bytes: ByteArray? = null
    private var saved by mutableStateOf(SongInfo())
    var info by mutableStateOf<SongInfo?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var editingState by mutableStateOf(false)
    private var lastSaved: ByteArray? = null

    /** Goes up after saving, so the player opens the new file. */
    var version by mutableIntStateOf(0)
        private set

    override val canEdit: Boolean get() = ext in SongTags.EXTENSIONS && file.facts.size <= MAX_SONG_BYTES
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = info != null && info != saved

    override fun startEditing() {
        if (!canEdit || editingState) return
        editingState = true
        failed = false
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val b = getApplication<Application>().appContainer.fileAccess.readAll(file.readUri, MAX_SONG_BYTES)
                    val i = SongTags.read(b, ext)
                    // Try it now, so a file that can't be changed says so before anything is typed.
                    SongTags.write(b, ext, i, i.copy(title = i.title + "x"))
                    b to i
                }
            }.onSuccess { (b, i) -> if (editingState) { bytes = b; saved = i; info = i } }.onFailure { failed = true }
        }
    }

    fun change(new: SongInfo) { info = new }

    /** Uses a picture as the cover, made small enough for a song. */
    fun setCover(picture: ByteArray) {
        viewModelScope.launch {
            val jpg = withContext(Dispatchers.Default) {
                runCatching {
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(picture, 0, picture.size, it) }
                    var step = 1
                    while (maxOf(size.outWidth, size.outHeight) / (step * 2) >= COVER_PX) step *= 2
                    val bmp = BitmapFactory.decodeByteArray(picture, 0, picture.size, BitmapFactory.Options().apply { inSampleSize = step })
                    val k = minOf(1f, COVER_PX.toFloat() / maxOf(bmp.width, bmp.height))
                    val small = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
                    ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
                }.getOrNull()
            }
            if (jpg != null) info = info?.copy(cover = jpg)
        }
    }

    override fun discardChanges() {
        editingState = false
        info = null
        bytes = null
        lastSaved = null
        saved = SongInfo()
    }

    private fun trimmed(i: SongInfo) = i.copy(title = i.title.trim(), artist = i.artist.trim(), album = i.album.trim(), year = i.year.trim(), genre = i.genre.trim(), track = i.track.trim())

    override suspend fun serialize(): ByteArray = withContext(Dispatchers.Default) {
        SongTags.write(bytes ?: throw IllegalStateException("not loaded"), ext, saved, trimmed(info!!)).also { lastSaved = it }
    }

    /** The new file must have the same sound, bit for bit, and the details as typed. */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.Default) {
        val before = this@SongViewModel.bytes ?: return@withContext R.string.error_save_failed
        val now = trimmed(info ?: return@withContext R.string.error_save_failed)
        val ok = runCatching {
            val after = SongTags.read(bytes, ext)
            // Only what was changed: an odd value that was already in the file may be read back differently.
            fun same(f: (SongInfo) -> String) = f(now) == f(saved) || f(after) == f(now)
            SongTags.sound(before, ext) == SongTags.sound(bytes, ext) &&
                same { it.title } && same { it.artist } && same { it.album } && same { it.year } && same { it.genre } &&
                (now.cover?.contentEquals(after.cover) ?: (after.cover == null || saved.cover == null || !after.cover.contentEquals(saved.cover)))
        }.getOrDefault(false)
        if (ok) null else R.string.error_save_check_format
    }

    override fun markSaved() {
        val b = lastSaved ?: return
        bytes = b
        saved = runCatching { SongTags.read(b, ext) }.getOrElse { trimmed(info ?: SongInfo()) }
        info = saved
        version++
    }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { SongViewModel(app, file) } }
    }
}

@Composable
internal fun SongPanel(vm: SongViewModel) {
    val info = vm.info
    val pick = rememberPicturePicker { bytes, _ -> vm.setCover(bytes) }
    Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (vm.failed) { Text(stringResource(R.string.song_cant_edit)); return@Column }
        if (info == null) { CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally)); return@Column }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val cover = remember(info.cover) { info.cover?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
            if (cover != null) Image(cover, stringResource(R.string.song_cover), contentScale = ContentScale.Fit, modifier = Modifier.size(72.dp))
            TextButton(onClick = pick) { Text(stringResource(if (info.cover == null) R.string.song_add_cover else R.string.song_change_cover)) }
            if (info.cover != null) TextButton(onClick = { vm.change(info.copy(cover = null)) }) { Text(stringResource(R.string.song_remove_cover)) }
        }
        Field(R.string.song_title, info.title) { vm.change(info.copy(title = it)) }
        Field(R.string.song_artist, info.artist) { vm.change(info.copy(artist = it)) }
        Field(R.string.song_album, info.album) { vm.change(info.copy(album = it)) }
        Field(R.string.song_genre, info.genre) { vm.change(info.copy(genre = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(R.string.song_year, info.year, Modifier.weight(1f)) { vm.change(info.copy(year = it)) }
            Field(R.string.song_track, info.track, Modifier.weight(1f)) { v -> vm.change(info.copy(track = v.filter { it.isDigit() || it == '/' }.take(9))) }
        }
    }
}

@Composable
private fun Field(label: Int, value: String, modifier: Modifier = Modifier.fillMaxWidth(), onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { onChange(it.replace("\n", " ").take(300)) }, singleLine = true, label = { Text(stringResource(label)) }, modifier = modifier,
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
    )
}
