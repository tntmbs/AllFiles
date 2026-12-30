package com.allfiles.app.ui.viewers.misc

import com.allfiles.app.files.misc.CardText
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Typeface
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.allfiles.app.R
import com.allfiles.app.appContainer
import com.allfiles.app.files.HtmlExport
import com.allfiles.app.files.TextCodec
import com.allfiles.app.files.misc.CalEvent
import com.allfiles.app.files.misc.CardDocument
import com.allfiles.app.files.misc.Contact
import com.allfiles.app.files.misc.ICalParser
import com.allfiles.app.files.misc.VCardParser
import com.allfiles.app.ui.file.DocumentHost
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.viewers.office.CenteredMessage
import com.allfiles.app.ui.viewers.office.CenteredProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_CARD_BYTES = 20L * 1024 * 1024

/** Loads contacts (.vcf) or events (.ics), prints them, and edits them (see [CardDocument]). */
class CardsViewModel(app: Application, private val file: OpenedFile, private val calendar: Boolean) : AndroidViewModel(app), DocumentHost {
    var loading by mutableStateOf(true)
        private set
    var errorRes by mutableStateOf<Int?>(null)
        private set
    var contacts by mutableStateOf<List<Contact>>(emptyList())
        private set
    var events by mutableStateOf<List<CalEvent>>(emptyList())
        private set

    /** Items with their ids (in file order; events are shown sorted by time). */
    var items by mutableStateOf<List<CardDocument.Item>>(emptyList())
        private set

    private var decoded: com.allfiles.app.files.DecodedText? = null
    private var savedText = ""
    private var doc: CardDocument? = null
    /** The whole text was changed (by the AI), not only single items. */
    private var replaced = false
    private var editingState by mutableStateOf(false)
    private var dirtyState by mutableStateOf(false)

    init {
        viewModelScope.launch {
            try {
                val d = withContext(Dispatchers.IO) {
                    TextCodec.decode(getApplication<Application>().appContainer.fileAccess.readAll(file.readUri, MAX_CARD_BYTES))
                }
                decoded = d
                savedText = d.text
                withContext(Dispatchers.Default) { load(d.text) }
            } catch (e: Throwable) {
                errorRes = R.string.error_open_failed
            } finally {
                loading = false
            }
        }
    }

    private fun load(text: String) {
        val parsed = CardDocument.parse(text, calendar)
        doc = parsed
        refresh()
    }

    private fun refresh() {
        val d = doc ?: return
        val list = d.items
        items = if (calendar) list.sortedBy { it.event?.start ?: Long.MAX_VALUE } else list
        contacts = list.mapNotNull { it.contact }
        events = list.mapNotNull { it.event }.sortedBy { it.start ?: Long.MAX_VALUE }
        dirtyState = d.changed || replaced
    }

    // ------------------------------------------------------------- editing

    override val canEdit: Boolean get() = !loading && errorRes == null && doc != null
    override val isEditing: Boolean get() = editingState
    override val isDirty: Boolean get() = dirtyState

    override fun startEditing() {
        if (canEdit) editingState = true
    }

    override fun discardChanges() {
        replaced = false
        load(savedText)
        editingState = false
    }

    fun save(item: CardDocument.Item) { doc?.update(item); refresh() }
    fun addContact(c: Contact) { doc?.add(c, null); refresh() }
    fun addEvent(e: CalEvent) { doc?.add(null, e); refresh() }
    fun delete(id: Int) { doc?.delete(id); refresh() }

    override suspend fun serialize(): ByteArray {
        val d = doc ?: throw IllegalStateException("not loaded")
        val fmt = decoded ?: throw IllegalStateException("not loaded")
        return withContext(Dispatchers.Default) { TextCodec.encode(d.write(), fmt) }
    }

    /** Reads the new file back and checks every contact / event is there with the right name / title. */
    override suspend fun verify(bytes: ByteArray): Int? = withContext(Dispatchers.Default) {
        val fmt = decoded ?: return@withContext R.string.error_save_failed
        if (!TextCodec.canEncode(doc?.write() ?: "", fmt.charset)) return@withContext R.string.error_encoding_lossy
        val back = runCatching { CardDocument.parse(TextCodec.decode(bytes).text, calendar).items }.getOrNull()
            ?: return@withContext R.string.error_save_check_format
        val expected = doc?.items ?: return@withContext R.string.error_save_failed
        val same = back.size == expected.size && back.zip(expected).all { (a, b) ->
            if (calendar) a.event?.title == b.event?.title && a.event?.start == b.event?.start
            else a.contact?.name?.trim() == b.contact?.name?.trim()
        }
        if (same) null else R.string.error_save_check_format
    }

    override fun markSaved() {
        val d = doc ?: return
        savedText = d.write()
        replaced = false
        load(savedText)
    }

    // The AI chat reads and changes the file's own text (photos are left out); see CardText.
    override val supportsAiChat: Boolean get() = !loading && errorRes == null && doc != null
    override val supportsAi: Boolean get() = canEdit
    private var beforeAi: String? = null

    override fun aiPayload(): com.allfiles.app.ai.AiPayload? =
        doc?.let { com.allfiles.app.ai.AiPayload(com.allfiles.app.ai.AiPayload.FORMAT_TEXT, text = CardText(it.write()).text) }

    override suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean {
        val old = doc?.write() ?: return false
        val new = withContext(Dispatchers.Default) {
            result.text?.let { CardText(old).back(it) }?.takeIf { CardText.wellFormed(it, calendar) }
        } ?: return false
        if (!editingState) startEditing()
        beforeAi = old
        replaceText(new)
        return true
    }

    override fun undoAi() {
        beforeAi?.let { replaceText(it) }
        beforeAi = null
    }

    /** Shows [text] in place of the file's own; it counts as a change unless it is what was saved. */
    private fun replaceText(text: String) {
        replaced = text != savedText
        load(text)
    }

    override val canPrintHtml: Boolean get() = !loading && errorRes == null
    override fun printHtml(): String {
        val ctx = getApplication<Application>()
        val body = StringBuilder()
        if (calendar) {
            for (e in events) {
                body.append("<div class=c><h3 dir=auto>").append(HtmlExport.escape(e.title)).append("</h3>")
                body.append("<p>").append(HtmlExport.escape(eventTime(ctx, e))).append("</p>")
                e.location?.let { body.append("<p dir=auto>").append(HtmlExport.escape(it)).append("</p>") }
                e.description?.let { body.append("<p dir=auto>").append(HtmlExport.escape(it).replace("\n", "<br>")).append("</p>") }
                body.append("</div>")
            }
        } else {
            for (c in contacts) {
                body.append("<div class=c><h3 dir=auto>").append(HtmlExport.escape(c.name)).append("</h3>")
                contactLines(c).forEach { body.append("<p dir=auto>").append(HtmlExport.escape(it)).append("</p>") }
                body.append("</div>")
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=utf-8><style>body{font-family:sans-serif}.c{border-bottom:1px solid #ccc;padding:8px 0;page-break-inside:avoid}p{margin:2px 0}</style></head><body>$body</body></html>"
    }

    companion object {
        fun factory(app: Application, file: OpenedFile, calendar: Boolean) = viewModelFactory { initializer { CardsViewModel(app, file, calendar) } }
    }
}

private fun contactLines(c: Contact): List<String> = buildList {
    listOfNotNull(c.title, c.organization).filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotBlank() }?.let(::add)
    c.phones.forEach { (type, number) -> add(if (type.isBlank()) number else "$number ($type)") }
    addAll(c.emails)
    addAll(c.addresses)
    c.birthday?.let(::add)
    addAll(c.urls)
    c.note?.let(::add)
}

fun eventTime(ctx: android.content.Context, e: CalEvent): String {
    val start = e.start ?: return ""
    val end = e.end ?: start
    val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_WEEKDAY or
        (if (e.allDay) 0 else DateUtils.FORMAT_SHOW_TIME)
    // All-day events end at the next midnight: show the last day instead.
    val shownEnd = if (e.allDay && end > start) end - 1 else end
    return DateUtils.formatDateRange(ctx, start, shownEnd, flags)
}

@Composable
fun ContactsViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: CardsViewModel = viewModel(key = "vcf-${file.recent.id}", factory = CardsViewModel.factory(app, file, calendar = false))
    DisposableEffect(vm) { onHost(vm); onDispose { onHost(null) } }
    var editing by remember { mutableStateOf<CardDocument.Item?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<CardDocument.Item?>(null) }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
            if (vm.isEditing) {
                item {
                    Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.PersonAdd, null)
                        Text(" " + stringResource(R.string.vcf_new_contact))
                    }
                }
            }
            if (vm.items.isEmpty()) item { Text(stringResource(R.string.vcf_empty), modifier = Modifier.padding(16.dp)) }
            items(vm.items, key = { it.id }) { item ->
                val c = item.contact ?: return@items
                Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content), fontWeight = FontWeight.SemiBold)
                        contactLines(c).forEach { Text(it, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)) }
                        if (vm.isEditing) {
                            EditDeleteRow(onEdit = { editing = item }, onDelete = { confirmDelete = item })
                        } else {
                            OutlinedButton(onClick = { if (!addContact(context, c)) onMessage(R.string.error_no_app) }) {
                                Icon(Icons.Filled.PersonAdd, null)
                                Text(" " + stringResource(R.string.vcf_add))
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { item ->
        ContactEditor(item.contact!!, onDismiss = { editing = null }) { vm.save(CardDocument.Item(item.id, it, null)); editing = null }
    }
    if (adding) ContactEditor(Contact(name = ""), onDismiss = { adding = false }) { vm.addContact(it); adding = false }
    confirmDelete?.let { item ->
        ConfirmDeleteDialog(item.contact?.name ?: "", onDismiss = { confirmDelete = null }) { vm.delete(item.id); confirmDelete = null }
    }
}

@Composable
private fun EditDeleteRow(onEdit: () -> Unit, onDelete: () -> Unit) {
    Row {
        OutlinedButton(onClick = onEdit) {
            Icon(Icons.Filled.Edit, null)
            Text(" " + stringResource(R.string.action_edit))
        }
        androidx.compose.foundation.layout.Spacer(Modifier.padding(4.dp))
        TextButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error)
            Text(" " + stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(name: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.card_delete_title)) },
        text = { Text(name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Opens the phone's Contacts app with the contact filled in; the user checks it and taps Save there. */
private fun addContact(context: android.content.Context, c: Contact): Boolean {
    val intent = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
        .putExtra(ContactsContract.Intents.Insert.NAME, c.name)
    c.organization?.let { intent.putExtra(ContactsContract.Intents.Insert.COMPANY, it) }
    c.title?.let { intent.putExtra(ContactsContract.Intents.Insert.JOB_TITLE, it) }
    c.note?.let { intent.putExtra(ContactsContract.Intents.Insert.NOTES, it) }
    c.addresses.firstOrNull()?.let { intent.putExtra(ContactsContract.Intents.Insert.POSTAL, it) }
    // Every phone and e-mail, not only the first, through the "data" list.
    val data = ArrayList<ContentValues>()
    c.phones.forEach { (_, number) ->
        data.add(ContentValues().apply {
            put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            put(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
        })
    }
    c.emails.forEach { mail ->
        data.add(ContentValues().apply {
            put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
            put(ContactsContract.CommonDataKinds.Email.ADDRESS, mail)
        })
    }
    intent.putParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, data)
    return try { context.startActivity(intent); true } catch (e: ActivityNotFoundException) { false }
}

@Composable
fun CalendarViewer(file: OpenedFile, onHost: (DocumentHost?) -> Unit, onMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as Application
    val vm: CardsViewModel = viewModel(key = "ics-${file.recent.id}", factory = CardsViewModel.factory(app, file, calendar = true))
    DisposableEffect(vm) { onHost(vm); onDispose { onHost(null) } }
    var editing by remember { mutableStateOf<CardDocument.Item?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<CardDocument.Item?>(null) }
    when {
        vm.loading -> CenteredProgress()
        vm.errorRes != null -> CenteredMessage(vm.errorRes!!)
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
            if (vm.isEditing) {
                item {
                    Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.EventAvailable, null)
                        Text(" " + stringResource(R.string.ics_new_event))
                    }
                }
            }
            if (vm.items.isEmpty()) item { Text(stringResource(R.string.ics_empty), modifier = Modifier.padding(16.dp)) }
            items(vm.items, key = { it.id }) { item ->
                val e = item.event ?: return@items
                Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(e.title, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content), fontWeight = FontWeight.SemiBold)
                        Text(eventTime(context, e), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        if (e.rrule != null) Text(stringResource(R.string.ics_repeats), style = MaterialTheme.typography.bodySmall)
                        e.location?.let { Text(it, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content)) }
                        e.description?.let { Text(it, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content), maxLines = 8) }
                        if (vm.isEditing) {
                            EditDeleteRow(onEdit = { editing = item }, onDelete = { confirmDelete = item })
                        } else {
                            OutlinedButton(onClick = { if (!addEvent(context, e)) onMessage(R.string.error_no_app) }) {
                                Icon(Icons.Filled.EventAvailable, null)
                                Text(" " + stringResource(R.string.ics_add))
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { item ->
        EventEditor(item.event!!, onDismiss = { editing = null }) { vm.save(CardDocument.Item(item.id, null, it)); editing = null }
    }
    if (adding) {
        val start = remember { nextHour() }
        EventEditor(CalEvent(title = "", start = start, end = start + 3_600_000, allDay = false), onDismiss = { adding = false }) { vm.addEvent(it); adding = false }
    }
    confirmDelete?.let { item ->
        ConfirmDeleteDialog(item.event?.title ?: "", onDismiss = { confirmDelete = null }) { vm.delete(item.id); confirmDelete = null }
    }
}

private fun nextHour(): Long {
    val now = java.time.ZonedDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0)
    return now.toInstant().toEpochMilli()
}

/** Opens the phone's Calendar app with the event filled in; the user checks it and saves it there. */
private fun addEvent(context: android.content.Context, e: CalEvent): Boolean {
    val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, e.title)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.allDay)
    e.start?.let { intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it) }
    e.end?.let { intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
    e.location?.let { intent.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
    e.description?.let { intent.putExtra(CalendarContract.Events.DESCRIPTION, it) }
    e.rrule?.let { intent.putExtra(CalendarContract.Events.RRULE, it) }
    return try { context.startActivity(intent); true } catch (ex: ActivityNotFoundException) { false }
}

/** Shows a .ttf / .otf font with sample text in English, Hebrew and digits at several sizes. */
@Composable
fun FontViewer(file: OpenedFile) {
    val context = LocalContext.current
    var family by remember { mutableStateOf<FontFamily?>(null) }
    var failed by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    val defaultSample = stringResource(R.string.font_sample)
    androidx.compose.runtime.LaunchedEffect(file.readUri) {
        try {
            family = withContext(Dispatchers.IO) {
                val f = File(context.cacheDir, "font-preview.${file.type.extension.ifEmpty { "ttf" }}")
                context.appContainer.fileAccess.copyToFile(file.readUri, f, 50L * 1024 * 1024)
                val tf = Typeface.createFromFile(f)
                if (tf == Typeface.DEFAULT) throw IllegalArgumentException("not a font")
                FontFamily(tf)
            }
        } catch (e: Throwable) {
            failed = true
        }
    }
    val fam = family
    when {
        failed -> CenteredMessage(R.string.error_font_open)
        fam == null -> CenteredProgress()
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                OutlinedTextField(
                    value = sample, onValueChange = { sample = it },
                    label = { Text(stringResource(R.string.font_type_here)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val text = sample.ifBlank { defaultSample }
            items(listOf(12, 16, 20, 28, 36, 48)) { size ->
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text("$size", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(text, fontFamily = fam, fontSize = size.sp, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content, fontSize = size.sp, lineHeight = (size * 1.3).sp))
                }
            }
            item {
                Text("ABCDEFGHIJKLMNOPQRSTUVWXYZ\nabcdefghijklmnopqrstuvwxyz\nאבגדהוזחטיכלמנסעפצקרשת\n0123456789 !?@#&()", fontFamily = fam, fontSize = 20.sp, modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}
