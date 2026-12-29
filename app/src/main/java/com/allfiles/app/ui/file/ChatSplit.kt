package com.allfiles.app.ui.file

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import com.allfiles.app.R

/** How much of the height the chat may take on a phone. */
private const val MIN_CHAT = 0.25f
private const val MAX_CHAT = 0.8f

/**
 * The file and its AI chat on one screen, so both can be used together. Wide screens and phones held sideways:
 * the chat is beside the file. Phones: the file is on top and the chat below, with a line between them to drag.
 * The file keeps its place in the layout when the chat opens or closes, so the viewer isn't started again.
 */
@Composable
fun ChatSplit(showChat: Boolean, modifier: Modifier = Modifier, chat: @Composable (Modifier) -> Unit, file: @Composable () -> Unit) {
    var share by rememberSaveable { mutableFloatStateOf(0.5f) }
    var chatFocused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.imeBottom()
    BoxWithConstraints(modifier) {
        val beside = maxWidth >= 720.dp || (maxHeight < 480.dp && maxWidth >= 520.dp)
        val height = constraints.maxHeight.toFloat()
        val below = showChat && !beside
        // With the keyboard open there is little room: most of it goes to the side the user types in.
        val now = when {
            keyboard <= 0 -> share
            chatFocused -> maxOf(share, 0.7f)
            else -> MIN_CHAT
        }
        Column(if (showChat) Modifier.fillMaxSize().imePadding() else Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().weight(if (below) 1f - now else 1f)) {
                Box(Modifier.weight(1f).fillMaxHeight()) { file() }
                if (showChat && beside) {
                    VerticalDivider()
                    chat(Modifier.width(minOf(400.dp, this@BoxWithConstraints.maxWidth / 2)).fillMaxHeight())
                }
            }
            if (below) {
                val label = stringResource(R.string.ai_chat_resize)
                fun set(v: Float) { share = v.coerceIn(MIN_CHAT, MAX_CHAT) }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(24.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .draggable(rememberDraggableState { d -> if (height > 0) set(share - d / height) }, Orientation.Vertical)
                        .semantics {
                            contentDescription = label
                            progressBarRangeInfo = ProgressBarRangeInfo(share, MIN_CHAT..MAX_CHAT)
                            setProgress { set(it); true }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(width = 40.dp, height = 4.dp).background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
                }
                Box(Modifier.fillMaxWidth().weight(now).onFocusChanged { chatFocused = it.hasFocus }) { chat(Modifier.fillMaxSize()) }
            }
        }
    }
}

/** The keyboard's height right now (0 when closed). */
@Composable
private fun WindowInsets.Companion.imeBottom(): Int =
    WindowInsets.ime.getBottom(LocalDensity.current)
