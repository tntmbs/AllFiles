package com.allfiles.app.ui.viewers

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.allfiles.app.R

/**
 * Undo and redo for an editor whose whole state can be captured cheaply. Call [before] right before every change;
 * changes with the same tag shortly after each other (typing in one place) count as one step.
 */
class EditSteps<S>(
    private val limit: () -> Int = { 100 },
    private val now: () -> Long = System::currentTimeMillis,
    private val capture: () -> S,
    private val restore: (S) -> Unit,
) {
    private val undos = ArrayDeque<S>()
    private val redos = ArrayDeque<S>()
    private var lastTag: Any? = null
    private var lastAt = 0L

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    fun before(tag: Any? = null) {
        val t = now()
        val same = tag != null && tag == lastTag && t - lastAt < 1500 && redos.isEmpty()
        lastTag = tag
        lastAt = t
        if (same) return
        undos.addLast(capture())
        while (undos.size > limit()) undos.removeFirst()
        redos.clear()
        update()
    }

    fun undo() = move(undos, redos)
    fun redo() = move(redos, undos)

    /** The state before the last change; hand it to [undoTo] to go back there later. */
    val last: S? get() = undos.lastOrNull()

    /** Undoes everything since [state] was kept (what was typed later can be brought back with redo). */
    fun undoTo(state: S?) {
        while (state != null && undos.any { it === state }) undo()
    }

    /** Doesn't join the next change with the one before it. */
    fun split() { lastTag = null }

    private fun move(from: ArrayDeque<S>, to: ArrayDeque<S>) {
        val state = from.removeLastOrNull() ?: return
        to.addLast(capture())
        restore(state)
        lastTag = null
        update()
    }

    fun clear() {
        undos.clear()
        redos.clear()
        lastTag = null
        update()
    }

    private fun update() {
        canUndo = undos.isNotEmpty()
        canRedo = redos.isNotEmpty()
    }
}

/** The two arrows of an editor's toolbar. */
@Composable
fun UndoRedoButtons(canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit) {
    IconButton(onClick = onUndo, enabled = canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.action_undo)) }
    IconButton(onClick = onRedo, enabled = canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.action_redo)) }
}
