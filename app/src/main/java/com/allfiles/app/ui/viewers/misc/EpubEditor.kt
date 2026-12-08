package com.allfiles.app.ui.viewers.misc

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
    val shown = remember(path, htmlMode, book) {
        EpubEdit.textBlocks(source, includeBlank = true).mapIndexedNotNull { i, b -> if (b.text.isBlank()) null else i }
    }
    val blocks = EpubEdit.textBlocks(source, includeBlank = true)
    val originalWellFormed = remember(path, book) { EpubEdit.wellFormed(book.files[path]?.toString(Charsets.UTF_8) ?: "") }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
            item {
                Text(stringResource(R.string.epub_details), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
                MetaField(R.string.epub_title, vm.meta.title) { vm.meta = vm.meta.copy(title = it) }
                MetaField(R.string.epub_author, vm.meta.author) { vm.meta = vm.meta.copy(author = it) }
                MetaField(R.string.epub_language, vm.meta.language, KeyboardCapitalization.None) { vm.meta = vm.meta.copy(language = it) }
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
