package com.allfiles.app.ui.viewers.misc

import com.allfiles.app.ui.viewers.UndoRedoButtons
import androidx.compose.foundation.clickable
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.misc.EpubBook
import com.allfiles.app.files.misc.EpubEdit
import com.allfiles.app.ui.viewers.office.ViewOnlyNote

/**
 * Edits an e-book: its title, author and language, and each chapter either as text (paragraphs and headings
 * that hold plain text) or as HTML (the chapter's whole source).
 */
@Composable
internal fun EpubEditor(vm: EpubViewModel, book: EpubBook) {
    val chapters = book.chapters
    var htmlMode by rememberSaveable { mutableStateOf(false) }
    val index = vm.chapter.coerceIn(0, chapters.size - 1)
    val path = chapters[index].path
    val source = vm.chapterSource(path)

    // Which blocks are shown: the ones that had text when this chapter (or HTML mode) was last opened, so a
    // paragraph the user empties stays on screen.
    val shown = remember(path, htmlMode, book, vm.shape) {
        EpubEdit.textBlocks(source, includeBlank = true).mapIndexedNotNull { i, b -> if (b.text.isBlank()) null else i }
    }
    val blocks = EpubEdit.textBlocks(source, includeBlank = true)
    val originalWellFormed = remember(path, book) { EpubEdit.wellFormed(book.files[path]?.toString(Charsets.UTF_8) ?: "") }

    var list by remember { mutableStateOf(false) }
    var newChapter by remember { mutableStateOf(false) }
    var newText by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(vm.message) {
        vm.message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show(); vm.message = null }
    }
    if (list) ChaptersDialog(vm, book, onDismiss = { list = false }, onAdd = { list = false; newChapter = true })
    if (newChapter) WriteDialog(R.string.epub_new_chapter, true, onDismiss = { newChapter = false }) { title, text -> vm.addChapter(title, text); newChapter = false }
    if (newText) WriteDialog(R.string.epub_add_paragraphs, false, onDismiss = { newText = false }) { _, text -> vm.addParagraphs(text); newText = false }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            UndoRedoButtons(vm.steps.canUndo, vm.steps.canRedo, { vm.steps.undo() }, { vm.steps.redo() })
            TextButton(onClick = { list = true }) { Text(stringResource(R.string.epub_chapters)) }
            TextButton(onClick = { newChapter = true }) { Text(stringResource(R.string.epub_new_chapter)) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
            item {
                Text(stringResource(R.string.epub_details), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
                MetaField(R.string.epub_title, vm.meta.title) { vm.changeMeta(vm.meta.copy(title = it)) }
                MetaField(R.string.epub_author, vm.meta.author) { vm.changeMeta(vm.meta.copy(author = it)) }
                MetaField(R.string.epub_language, vm.meta.language, KeyboardCapitalization.None) { vm.changeMeta(vm.meta.copy(language = it)) }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text(
                    stringResource(R.string.epub_chapter_title, chapters[index].label),
                    style = MaterialTheme.typography.titleSmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    FilterChip(selected = !htmlMode, onClick = { htmlMode = false }, label = { Text(stringResource(R.string.epub_edit_text)) })
                    Text(" ")
                    FilterChip(selected = htmlMode, onClick = { htmlMode = true }, label = { Text(stringResource(R.string.epub_edit_html)) })
                }
                ViewOnlyNote(if (htmlMode) R.string.epub_html_note else R.string.epub_text_note)
            }
            if (htmlMode) {
                item {
                    OutlinedTextField(
                        value = source,
                        onValueChange = { vm.setChapterSource(path, it) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                        isError = originalWellFormed && !remember(source) { EpubEdit.wellFormed(source) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 300.dp).padding(top = 8.dp),
                    )
                }
            } else {
                if (shown.isEmpty()) {
                    item { Text(stringResource(R.string.epub_no_text_blocks), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
                }
                itemsIndexed(shown, key = { _, i -> "$path#$i" }) { _, i ->
                    val b = blocks.getOrNull(i) ?: return@itemsIndexed
                    val heading = b.tag.length == 2 && b.tag[0] == 'h'
                    OutlinedTextField(
                        value = b.text,
                        onValueChange = { vm.setChapterSource(path, EpubEdit.replaceBlocks(vm.chapterSource(path), mapOf(i to it))) },
                        textStyle = (if (heading) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold) else MaterialTheme.typography.bodyLarge)
                            .copy(textDirection = TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
                item { TextButton(onClick = { newText = true }) { Text(stringResource(R.string.epub_add_paragraphs)) } }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.chapter-- }, enabled = index > 0) {
                Icon(Icons.AutoMirrored.Filled.NavigateBefore, stringResource(R.string.epub_previous))
            }
            Text(
                stringResource(R.string.epub_chapter_of, index + 1, chapters.size) + if (vm.chapterEdits.containsKey(path)) " •" else "",
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.chapter++ }, enabled = index < chapters.size - 1) {
                Icon(Icons.AutoMirrored.Filled.NavigateNext, stringResource(R.string.epub_next))
            }
        }
    }
}

@Composable
private fun MetaField(label: Int, value: String, caps: KeyboardCapitalization = KeyboardCapitalization.Sentences, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = caps),
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

/** The book's chapters in reading order: tap one to open it, move it up or down, or remove it. */
@Composable
private fun ChaptersDialog(vm: EpubViewModel, book: EpubBook, onDismiss: () -> Unit, onAdd: () -> Unit) {
    var removing by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.epub_chapters)) },
        text = {
            LazyColumn {
                itemsIndexed(book.chapters) { i, c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            c.label, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            fontWeight = if (i == vm.chapter) FontWeight.Bold else null,
                            style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                            modifier = Modifier.weight(1f).clickable { vm.chapter = i; onDismiss() }.padding(vertical = 10.dp),
                        )
                        IconButton(onClick = { vm.moveChapter(i, i - 1) }, enabled = i > 0) { Icon(Icons.Filled.ArrowUpward, stringResource(R.string.epub_move_up)) }
                        IconButton(onClick = { vm.moveChapter(i, i + 1) }, enabled = i < book.chapters.size - 1) { Icon(Icons.Filled.ArrowDownward, stringResource(R.string.epub_move_down)) }
                        IconButton(onClick = { removing = i }, enabled = book.chapters.size > 1) { Icon(Icons.Filled.Delete, stringResource(R.string.action_delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        dismissButton = { TextButton(onClick = onAdd) { Text(stringResource(R.string.epub_new_chapter)) } },
    )
    removing?.let { i ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.action_delete)) },
            text = { Text(stringResource(R.string.epub_remove_chapter, book.chapters.getOrNull(i)?.label ?: "")) },
            confirmButton = { TextButton(onClick = { vm.removeChapter(i); removing = null }) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** A name (for a chapter) and text; each line becomes a paragraph. */
@Composable
private fun WriteDialog(title: Int, named: Boolean, onDismiss: () -> Unit, onDone: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                if (named) MetaField(R.string.epub_title, name) { name = it }
                OutlinedTextField(
                    text, { text = it }, minLines = 4, maxLines = 12, label = { Text(stringResource(R.string.epub_paragraphs_hint)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content), modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
        },
        confirmButton = { TextButton(enabled = if (named) name.isNotBlank() else text.isNotBlank(), onClick = { onDone(name, text) }) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
