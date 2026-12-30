package com.allfiles.app.ui.viewers.media

import android.content.ComponentName
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.lifecycle.viewmodel.compose.viewModel
import com.allfiles.app.ui.file.CreateDocumentAs
import com.allfiles.app.ui.file.DocumentHost
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.allfiles.app.R
import com.allfiles.app.files.Kind
import com.allfiles.app.media.PlaybackService
import com.allfiles.app.ui.file.OpenedFile

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/**
 * Video and audio player (Media3). The player lives in [PlaybackService]: audio keeps playing when you
 * leave the screen; video pauses when you leave it.
 */
@OptIn(UnstableApi::class)
@Composable
fun MediaViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as android.app.Application
    val scope = rememberCoroutineScope()
    val isMidi = file.type.kind == Kind.MIDI
    val midi: MidiViewModel? = if (isMidi) viewModel(key = "midi-${file.recent.id}", factory = MidiViewModel.factory(app, file)) else null
    val trim: TrimViewModel? = if (!isMidi) viewModel(key = "trim-${file.recent.id}", factory = TrimViewModel.factory(app, file)) else null
    val song: SongViewModel? = if (file.type.kind == Kind.AUDIO) viewModel(key = "song-${file.recent.id}", factory = SongViewModel.factory(app, file)) else null
    DisposableEffect(midi, song) {
        (midi ?: song)?.let(onHost)
        onDispose { if (midi != null || song != null) onHost(null) }
    }
    val saveTrimmed = rememberLauncherForActivityResult(CreateDocumentAs()) { target ->
        if (target != null) trim?.export(target, onMessage)
    }
    var previewing by remember { mutableStateOf(false) }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var speed by remember { mutableFloatStateOf(1f) }
    val isVideo = file.type.kind == Kind.VIDEO

    DisposableEffect(file.readUri) {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                error = R.string.error_media_play
            }
        }
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: run { error = R.string.error_media_play; return@addListener }
            c.addListener(listener)
            val current = c.currentMediaItem?.localConfiguration?.uri
            if (current != file.readUri) {
                val item = MediaItem.Builder()
                    .setUri(file.readUri)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(file.facts.name).build())
                    .build()
                c.setMediaItem(item)
                c.prepare()
                c.play()
            }
            speed = c.playbackParameters.speed
            controller = c
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            val c = controller
            if (c != null) {
                c.removeListener(listener)
                // Video needs the screen: stop it. Audio continues in the background.
                if (isVideo) { c.stop(); c.clearMediaItems() }
                c.release()
            } else {
                MediaController.releaseFuture(future)
            }
            controller = null
        }
    }

    // The song file was replaced: play the new one.
    LaunchedEffect(song?.version) {
        if ((song?.version ?: 0) > 0) controller?.run {
            error = null
            val at = currentPosition
            setMediaItem(MediaItem.Builder().setUri(file.readUri).setMediaMetadata(MediaMetadata.Builder().setTitle(file.facts.name).build()).build(), at)
            playWhenReady = false
            prepare()
        }
    }

    LaunchedEffect(midi?.isEditing, midi?.info) {
        if (previewing) {
            previewing = false
            controller?.run {
                setMediaItem(MediaItem.Builder().setUri(file.readUri).setMediaMetadata(MediaMetadata.Builder().setTitle(file.facts.name).build()).build())
                prepare()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val c = controller
            when {
                error != null -> Text(stringResource(error!!), textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
                c == null -> CircularProgressIndicator()
                else -> {
                    if (!isVideo) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(bottom = 160.dp)) {
                            Icon(Icons.Filled.MusicNote, null, Modifier.size(96.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(12.dp))
                            Text(
                                file.facts.name,
                                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp),
                            )
                            if (file.type.kind == Kind.MIDI) {
                                Text(stringResource(R.string.media_midi_note), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp))
                            }
                        }
                    }
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = c
                                useController = true
                                controllerShowTimeoutMs = if (isVideo) 3000 else 0
                                controllerHideOnTouch = isVideo
                                setShowNextButton(false)
                                setShowPreviousButton(false)
                                if (!isVideo) showController()
                            }
                        },
                        update = { it.player = c },
                        onRelease = { it.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        if (midi != null && midi.isEditing) {
            MidiPanel(midi, onPreview = {
                scope.launch {
                    val uri = midi.previewFile() ?: return@launch
                    controller?.run {
                        setMediaItem(MediaItem.Builder().setUri(uri).setMediaMetadata(MediaMetadata.Builder().setTitle(file.facts.name).build()).build())
                        prepare()
                        play()
                        previewing = true
                    }
                }
            })
        }
        if (song != null && song.isEditing) SongPanel(song)
        else if (trim != null && trim.open) {
            TrimPanel(trim, position = { controller?.currentPosition ?: 0L }, onSave = { saveTrimmed.launch(trim.copyName()) })
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            if (trim != null && !trim.open && song?.isEditing != true) {
                TextButton(onClick = { val d = controller?.duration ?: 0L; if (d > 0) trim.start(d) else onMessage(R.string.trim_not_ready) }, enabled = controller != null && error == null) {
                    Icon(Icons.Filled.ContentCut, null)
                    Text(" " + stringResource(R.string.trim_button))
                }
                Spacer(Modifier.weight(1f))
            }
            var open by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { open = true }, enabled = controller != null) {
                    Icon(Icons.Filled.Speed, null)
                    Text(" " + stringResource(R.string.media_speed, speedLabel(speed)))
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    SPEEDS.forEach { s ->
                        DropdownMenuItem(text = { Text(speedLabel(s)) }, onClick = {
                            open = false
                            speed = s
                            controller?.setPlaybackSpeed(s)
                        })
                    }
                }
            }
        }
    }
}

internal fun speedLabel(s: Float) = (if (s == s.toInt().toFloat()) s.toInt().toString() else s.toString()) + "×"
