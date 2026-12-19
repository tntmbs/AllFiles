package com.allfiles.app.ui.create

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.create.NewFiles
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.create.Template
import com.allfiles.app.ui.common.BackButton
import com.allfiles.app.ui.common.KindTile
import com.allfiles.app.ui.organize.NameDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun label(t: NewType) = when (t) {
    NewType.DOCUMENT -> R.string.new_document
    NewType.SPREADSHEET -> R.string.new_spreadsheet
    NewType.PRESENTATION -> R.string.new_presentation
    NewType.TEXT -> R.string.new_text
    NewType.PDF -> R.string.new_pdf
    NewType.MARKDOWN -> R.string.new_markdown
    NewType.CSV -> R.string.new_csv
    NewType.HTML -> R.string.new_html
    NewType.CONTACT -> R.string.new_contact
    NewType.CALENDAR -> R.string.new_calendar
}

private fun label(t: Template) = when (t) {
    Template.ASSIGNMENT -> R.string.template_assignment
    Template.RESUME -> R.string.template_resume
    Template.LETTER -> R.string.template_letter
    Template.LAB_REPORT -> R.string.template_lab_report
    Template.MEETING_NOTES -> R.string.template_meeting_notes
    Template.WEEKLY_SCHEDULE -> R.string.template_weekly_schedule
    Template.SHOPPING_LIST -> R.string.template_shopping_list
    Template.BUDGET -> R.string.template_budget
    Template.GRADES -> R.string.template_grades
    Template.CLASS_PRESENTATION -> R.string.template_class_presentation
}

/** New empty files and ready-made templates, in Hebrew or English. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewFileScreen(onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val appHebrew = LocalConfiguration.current.locales[0].language in setOf("iw", "he")
    var hebrew by rememberSaveable { mutableStateOf(appHebrew) }
    var chosenType by remember { mutableStateOf<NewType?>(null) }
    var chosenTemplate by remember { mutableStateOf<Template?>(null) }
    var busy by remember { mutableStateOf(false) }
    val fail: (Int) -> Unit = { scope.launch { snackbar.showSnackbar(context.getString(it)) } }
    val saver = rememberFileSaver(onSaved = onOpen, onError = fail)

    fun make(name: String, type: NewType, bytes: () -> ByteArray) {
        busy = true
        scope.launch {
            try {
                saver.save(withContext(Dispatchers.Default) { bytes() }, name, type.ext, type.mime)
            } catch (e: Exception) {
                fail(errorText(e))
            } finally {
                busy = false
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.new_file_title)) }, navigationIcon = { BackButton(onBack) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyVerticalGrid(
                GridCells.Adaptive(150.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.new_file_language), style = MaterialTheme.typography.bodyMedium)
                        FilterChip(selected = hebrew, onClick = { hebrew = true }, label = { Text("עברית") })
                        FilterChip(selected = !hebrew, onClick = { hebrew = false }, label = { Text("English") })
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { Title(R.string.new_file_empty) }
                items(NewType.entries) { t -> Tile(t, stringResource(label(t)), "\u200E." + t.ext, !busy) { chosenType = t } }
                item(span = { GridItemSpan(maxLineSpan) }) { Title(R.string.new_file_templates) }
                items(Template.entries) { t -> Tile(t.type, stringResource(label(t)), "\u200E." + t.type.ext, !busy) { chosenTemplate = t } }
            }
        }
    }

    chosenType?.let { t ->
        NameDialog(
            title = stringResource(label(t)), initial = stringResource(label(t)), confirm = stringResource(R.string.new_file_create),
            onDismiss = { chosenType = null },
        ) { name, _ -> chosenType = null; make(name, t) { NewFiles.blank(t, hebrew) } }
    }
    chosenTemplate?.let { t ->
        NameDialog(
            title = stringResource(label(t)), initial = stringResource(label(t)), confirm = stringResource(R.string.new_file_create),
            onDismiss = { chosenTemplate = null },
        ) { name, _ -> chosenTemplate = null; make(name, t.type) { NewFiles.fromTemplate(t, hebrew) } }
    }
}

@Composable
private fun Title(res: Int) = Text(stringResource(res), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 10.dp))

@Composable
private fun Tile(type: NewType, text: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            KindTile(type.kind, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(text, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
