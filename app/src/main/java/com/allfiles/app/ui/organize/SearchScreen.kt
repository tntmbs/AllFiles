package com.allfiles.app.ui.organize

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.data.IndexedFile
import com.allfiles.app.data.TextHit
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.formatDate
import com.allfiles.app.ui.common.formatSize
import com.allfiles.app.ui.common.kindFromName
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Search inside files: finds words in the content of every file in the library folders (and in names). Runs only
 * on the phone; locked files and the secret folder are never searched. Nothing typed here is saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(onBack: () -> Unit, onOpen: (Long) -> Unit, onManageFolders: () -> Unit) {
    val context = LocalContext.current
    val c = context.appContainer
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<TextHit>>(emptyList()) }
    var names by remember { mutableStateOf<List<IndexedFile>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    val roots by c.library.observeRoots().collectAsState(initial = null)
    val progress by c.library.progress.collectAsState()
    val focus = remember { FocusRequester() }
    val addFolder = rememberAddFolder()

    // Search as the user types (after a short pause).
    LaunchedEffect(query, progress.read) {
        if (query.isBlank()) { hits = emptyList(); names = emptyList(); searched = false; return@LaunchedEffect }
        delay(250)
        val text = c.library.searchText(query)
        val textIds = text.map { it.id }.toSet()
        hits = text
        names = c.library.searchNames(query).filter { it.id !in textIds }
        searched = true
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.search_title)) },
                navigationIcon = { BackButton(onBack) },
                actions = { IconButton(onClick = onManageFolders) { Icon(Icons.Filled.Folder, contentDescription = stringResource(R.string.library_folders_title)) } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(200) }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, stringResource(R.string.action_clear_search)) } },
                placeholder = { Text(stringResource(R.string.search_hint)) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { }),
                modifier = Modifier.fillMaxWidth().padding(12.dp).focusRequester(focus),
            )
            if (progress.running) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 12.dp))
                Text(
                    stringResource(R.string.library_scanning_words, progress.files, progress.read),
                    style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (roots?.isEmpty() == true) {
                NoFoldersCard(stringResource(R.string.search_no_folders), onAdd = addFolder)
                return@Column
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                if (query.isBlank()) {
                    item { Text(stringResource(R.string.search_tips), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) }
                }
                if (searched && hits.isEmpty() && names.isEmpty()) {
                    item { Text(stringResource(R.string.search_nothing), modifier = Modifier.padding(16.dp)) }
                }
                if (hits.isNotEmpty()) {
                    item { Section(stringResource(R.string.search_in_content, hits.size)) }
                    items(hits, key = { "t" + it.id }) { h ->
                        FileRow(
                            name = h.name, kind = kindFromName(h.kind),
                            details = formatSize(context, h.size) + "  ·  " + formatDate(context, h.modified) + "  ·  " + h.folder.ifBlank { context.getString(R.string.library_top_folder) },
                            extra = h.snippet?.let { highlight(it) },
                            onClick = { scope.launch { onOpen(openLibraryFile(context, h.uri)) } },
                        )
                    }
                }
                if (names.isNotEmpty()) {
                    item { Section(stringResource(R.string.search_in_names, names.size)) }
                    items(names, key = { "n" + it.id }) { f -> LibraryFileRow(f) { scope.launch { onOpen(openLibraryFile(context, f.uri)) } } }
                }
            }
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
}

/** The snippet marks found words with [brackets]; this just keeps the text plain (FileRow shows plain text). */
private fun highlight(snippet: String): String = snippet.replace("[", "«").replace("]", "»")
