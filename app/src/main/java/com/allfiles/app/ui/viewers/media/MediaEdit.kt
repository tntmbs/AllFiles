package com.allfiles.app.ui.viewers.media

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.media.MidiChange
import com.allfiles.app.files.media.MidiEdit
import com.allfiles.app.files.media.MidiInfo
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private const val MAX_MIDI_BYTES = 10L * 1024 * 1024

// ======================================================================== MIDI

/** A MIDI file's editor: transpose, tempo and volume, applied byte by byte (see [MidiEdit]). */
class MidiViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app), DocumentHost {
    private var bytes: ByteArray? = null
    var info by mutableStateOf<MidiInfo?>(null)
        private set
    var change by mutableStateOf(MidiChange())
    private var editingState by mutableStateOf(false)
    private var lastSaved: ByteArray? = null
    private var preview: File? = null

    init {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val b = getApplication<Application>().appContainer.fileAccess.readAll(file.readUri, MAX_MIDI_BYTES)
                    bytes = b
                    MidiEdit.info(b)
                }
            }.onSuccess { info = it }
        }
    }

    override val canEdit: Boolean get() = info != null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = !change.isNone

    override fun startEditing() { if (canEdit) editingState = true }

    override fun discardChanges() {
        change = MidiChange()
        editingState = false
    }

    override suspend fun serialize(): ByteArray = withContext(Dispatchers.Default) {
        MidiEdit.apply(bytes ?: throw IllegalStateException("not loaded"), change).also { lastSaved = it }
    }

    /** The new file must still be a MIDI file with every note. */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.Default) {
        val before = info ?: return@withContext R.string.error_save_failed
        val after = runCatching { MidiEdit.info(bytes) }.getOrNull() ?: return@withContext R.string.error_save_check_format
        if (after.notes == before.notes && after.tracks == before.tracks) null else R.string.error_save_check_format
    }

    override fun markSaved() {
        val b = lastSaved ?: return
        bytes = b
        info = runCatching { MidiEdit.info(b) }.getOrNull()
        change = MidiChange()
    }

    /** Writes the edited music to a temporary file so it can be played before saving. */
    suspend fun previewFile(): Uri? = withContext(Dispatchers.IO) {
        val b = bytes ?: return@withContext null
        val out = File(getApplication<Application>().cacheDir, "midi-preview-${System.nanoTime()}.mid")
        runCatching { out.writeBytes(MidiEdit.apply(b, change)) }.getOrNull() ?: return@withContext null
        preview?.delete()
        preview = out
        Uri.fromFile(out)
    }

    override fun onCleared() { preview?.delete() }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { MidiViewModel(app, file) } }
    }
}

@Composable
internal fun MidiPanel(vm: MidiViewModel, onPreview: () -> Unit) {
    val info = vm.info ?: return
    val c = vm.change
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            stringResource(R.string.midi_info, info.tracks, info.notes, (info.bpm * c.tempo).roundToInt()),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            Text(stringResource(R.string.midi_transpose), modifier = Modifier.weight(1f))
            FilledTonalIconButton(onClick = { vm.change = c.copy(transpose = (c.transpose - 1).coerceAtLeast(-24)) }) {
                Icon(Icons.Filled.Remove, stringResource(R.string.midi_lower))
            }
            Text(
                (if (c.transpose > 0) "+" else "") + c.transpose,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(48.dp),
            )
            FilledTonalIconButton(onClick = { vm.change = c.copy(transpose = (c.transpose + 1).coerceAtMost(24)) }) {
                Icon(Icons.Filled.Add, stringResource(R.string.midi_higher))
            }
        }
        Text(stringResource(R.string.midi_tempo, (c.tempo * 100).roundToInt()), modifier = Modifier.padding(top = 8.dp))
        Slider(
            value = c.tempo.toFloat(), valueRange = 0.5f..2f, steps = 29,
            onValueChange = { vm.change = c.copy(tempo = (it * 20).roundToInt() / 20.0) },
        )
        Text(stringResource(R.string.midi_volume, (c.velocity * 100).roundToInt()))
        Slider(
            value = c.velocity.toFloat(), valueRange = 0.5f..1.5f, steps = 19,
            onValueChange = { vm.change = c.copy(velocity = (it * 20).roundToInt() / 20.0) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onPreview, enabled = !c.isNone) {
                Icon(Icons.Filled.PlayArrow, null)
                Text(" " + stringResource(R.string.midi_preview))
            }
            TextButton(onClick = { vm.change = MidiChange() }, enabled = !c.isNone) { Text(stringResource(R.string.midi_reset)) }
        }
    }
}

// ======================================================================== trim

/**
 * Cuts a part out of a video or a song and saves it as a new file (MP4 video, or M4A sound) with Media3
 * Transformer. The original file is never changed.
 */
@OptIn(UnstableApi::class)
class TrimViewModel(app: Application, private val file: OpenedFile) : AndroidViewModel(app) {
    var open by mutableStateOf(false)
    var startMs by mutableStateOf(0L)
    var endMs by mutableStateOf(0L)
    var durationMs by mutableStateOf(0L)
        private set
    var audioOnly by mutableStateOf(false)

    /** 0..1 while exporting, else null. */
    var progress by mutableStateOf<Float?>(null)
        private set
    private var transformer: Transformer? = null
    private var temp: File? = null

    fun start(duration: Long) {
        if (duration <= 0) return
        durationMs = duration
        if (endMs <= 0 || endMs > duration) { startMs = 0; endMs = duration }
        open = true
    }

    val isVideo: Boolean get() = file.type.kind == com.allfiles.app.files.Kind.VIDEO
    val makesAudioFile: Boolean get() = !isVideo || audioOnly

    fun copyName(): Pair<String, String> {
        val base = file.facts.name.substringBeforeLast('.').ifEmpty { "media" }
        return if (makesAudioFile) "$base-trimmed.m4a" to "audio/mp4" else "$base-trimmed.mp4" to "video/mp4"
    }

    /** Exports the chosen part into [target]; [onDone] gets the message to show. */
    fun export(target: Uri, onDone: (Int) -> Unit) {
        if (progress != null) return
        val ctx = getApplication<Application>()
        val out = File(ctx.cacheDir, "trim-${System.nanoTime()}.${if (makesAudioFile) "m4a" else "mp4"}")
        temp = out
        val item = MediaItem.Builder()
            .setUri(file.readUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build(),
            )
            .build()
        val edited = EditedMediaItem.Builder(item).setRemoveVideo(makesAudioFile && isVideo).build()
        progress = 0f
        val t = try {
            Transformer.Builder(ctx)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        viewModelScope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching {
                                    ctx.contentResolver.openOutputStream(target, "wt")!!.use { o -> out.inputStream().use { it.copyTo(o) } }
                                }.isSuccess
                            }
                            finish()
                            if (ok) { open = false; onDone(R.string.trim_saved) } else onDone(R.string.error_save_failed)
                        }
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        finish()
                        onDone(R.string.trim_failed)
                    }
                })
                .build()
        } catch (e: Throwable) {
            finish(); onDone(R.string.trim_failed); return
        }
        transformer = t
        try {
            t.start(edited, out.path)
        } catch (e: Throwable) {
            finish(); onDone(R.string.trim_failed); return
        }
        viewModelScope.launch {
            val holder = ProgressHolder()
            while (isActive && transformer === t) {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress = holder.progress / 100f
                delay(300)
            }
        }
    }

    fun cancel() {
        runCatching { transformer?.cancel() }
        finish()
    }

    private fun finish() {
        transformer = null
        progress = null
        temp?.delete()
        temp = null
    }

    override fun onCleared() { cancel() }

    companion object {
        fun factory(app: Application, file: OpenedFile) = viewModelFactory { initializer { TrimViewModel(app, file) } }
    }
}

fun timeLabel(ms: Long): String {
    val s = ms / 1000.0
    val m = (s / 60).toInt()
    return String.format(Locale.ROOT, "%d:%04.1f", m, s - m * 60)
}

@Composable
internal fun TrimPanel(vm: TrimViewModel, position: () -> Long, onSave: () -> Unit) {
    val d = vm.durationMs.toFloat().coerceAtLeast(1f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.trim_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.trim_range, timeLabel(vm.startMs), timeLabel(vm.endMs), timeLabel(vm.endMs - vm.startMs)),
            style = MaterialTheme.typography.bodySmall,
        )
        RangeSlider(
            value = vm.startMs.toFloat()..vm.endMs.toFloat(),
            valueRange = 0f..d,
            onValueChange = { r ->
                vm.startMs = r.start.toLong()
                vm.endMs = r.endInclusive.toLong().coerceAtLeast(vm.startMs + 100).coerceAtMost(vm.durationMs)
            },
            enabled = vm.progress == null,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.startMs = position().coerceIn(0, (vm.endMs - 100).coerceAtLeast(0)) }, enabled = vm.progress == null) {
                Text(stringResource(R.string.trim_start_here))
            }
            OutlinedButton(onClick = { vm.endMs = position().coerceIn(vm.startMs + 100, vm.durationMs) }, enabled = vm.progress == null) {
                Text(stringResource(R.string.trim_end_here))
            }
        }
        if (vm.isVideo) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = vm.progress == null) { vm.audioOnly = !vm.audioOnly }) {
                Checkbox(checked = vm.audioOnly, onCheckedChange = { vm.audioOnly = it }, enabled = vm.progress == null)
                Text(stringResource(R.string.trim_audio_only))
            }
        }
        Text(
            stringResource(if (vm.makesAudioFile) R.string.trim_note_audio else R.string.trim_note_video),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSave, enabled = vm.progress == null && vm.endMs > vm.startMs) { Text(stringResource(R.string.trim_save)) }
            TextButton(onClick = { vm.open = false }, enabled = vm.progress == null) { Text(stringResource(R.string.action_close)) }
        }
    }
    vm.progress?.let { p ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.trim_working)) },
            text = { LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = vm::cancel) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
