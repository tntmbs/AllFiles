package com.allfiles.app.ui.viewers.misc

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.misc.CalEvent
import com.allfiles.app.files.misc.Contact
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val textStyle @Composable get() = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)

/** Edits every field of a contact. Name is required. Lists (phones, e-mails...) can grow and shrink. */
@Composable
fun ContactEditor(initial: Contact, onDismiss: () -> Unit, onSave: (Contact) -> Unit) {
    var name by remember { mutableStateOf(initial.name.takeIf { it != "?" } ?: "") }
    var org by remember { mutableStateOf(initial.organization ?: "") }
    var title by remember { mutableStateOf(initial.title ?: "") }
    val phones = remember { mutableStateListOf<Pair<String, String>>().apply { addAll(initial.phones) } }
    val emails = remember { mutableStateListOf<String>().apply { addAll(initial.emails) } }
    val addresses = remember { mutableStateListOf<String>().apply { addAll(initial.addresses) } }
    val urls = remember { mutableStateListOf<String>().apply { addAll(initial.urls) } }
    var birthday by remember { mutableStateOf(initial.birthday ?: "") }
    var note by remember { mutableStateOf(initial.note ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial.name.isBlank()) R.string.vcf_new_contact else R.string.vcf_edit_contact)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(name, { name = it }, R.string.vcf_name)
                Field(org, { org = it }, R.string.vcf_company)
                Field(title, { title = it }, R.string.vcf_job_title)
                Section(R.string.vcf_phones)
                phones.forEachIndexed { i, (type, number) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PhoneType(type) { phones[i] = it to phones[i].second }
                        OutlinedTextField(
                            value = number, onValueChange = { phones[i] = phones[i].first to it },
                            singleLine = true, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                        )
                        RemoveButton { phones.removeAt(i) }
                    }
                }
                AddButton(R.string.vcf_add_phone) { phones.add("cell" to "") }
                ListSection(R.string.vcf_emails, R.string.vcf_add_email, emails, KeyboardType.Email)
                ListSection(R.string.vcf_addresses, R.string.vcf_add_address, addresses, KeyboardType.Text)
                ListSection(R.string.vcf_websites, R.string.vcf_add_website, urls, KeyboardType.Uri)
                Field(birthday, { birthday = it }, R.string.vcf_birthday, hint = R.string.vcf_birthday_hint)
                Field(note, { note = it }, R.string.vcf_note, singleLine = false)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                onSave(
                    initial.copy(
                        name = name.trim(),
                        organization = org.trim().ifBlank { null },
                        title = title.trim().ifBlank { null },
                        phones = phones.filter { it.second.isNotBlank() }.map { it.first to it.second.trim() },
                        emails = emails.map { it.trim() }.filter { it.isNotEmpty() },
                        addresses = addresses.map { it.trim() }.filter { it.isNotEmpty() },
                        urls = urls.map { it.trim() }.filter { it.isNotEmpty() },
                        birthday = birthday.trim().ifBlank { null },
                        note = note.trim().ifBlank { null },
                    ).let { c ->
                        // Keep lists that didn't change exactly as they were (so the file keeps its original lines).
                        c.copy(
                            phones = if (c.phones == initial.phones.filter { it.second.isNotBlank() }) initial.phones else c.phones,
                            emails = if (c.emails == initial.emails.filter { it.isNotBlank() }) initial.emails else c.emails,
                            addresses = if (c.addresses == initial.addresses) initial.addresses else c.addresses,
                            urls = if (c.urls == initial.urls) initial.urls else c.urls,
                            name = if (c.name == initial.name.trim()) initial.name else c.name,
                        )
                    },
                )
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private val PHONE_TYPES = listOf("cell" to R.string.vcf_type_mobile, "home" to R.string.vcf_type_home, "work" to R.string.vcf_type_work, "" to R.string.vcf_type_other)

@Composable
private fun PhoneType(type: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val key = type.lowercase().split(',').firstOrNull { t -> PHONE_TYPES.any { it.first == t } } ?: ""
    val label = PHONE_TYPES.firstOrNull { it.first == key }?.second ?: R.string.vcf_type_other
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { open = true }, modifier = Modifier.width(84.dp)) { Text(stringResource(label), maxLines = 1) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            PHONE_TYPES.forEach { (t, l) -> DropdownMenuItem(text = { Text(stringResource(l)) }, onClick = { open = false; onChange(t) }) }
        }
    }
}

@Composable
private fun ListSection(title: Int, addLabel: Int, list: MutableList<String>, keyboard: KeyboardType) {
    Section(title)
    list.forEachIndexed { i, v ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = v, onValueChange = { list[i] = it }, modifier = Modifier.weight(1f),
                singleLine = keyboard != KeyboardType.Text,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                textStyle = if (keyboard == KeyboardType.Text) textStyle else MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
            )
            RemoveButton { list.removeAt(i) }
        }
    }
    AddButton(addLabel) { list.add("") }
}

@Composable
private fun Section(title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun AddButton(label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Icon(Icons.Filled.Add, null)
        Text(stringResource(label))
    }
}

@Composable
private fun RemoveButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_delete)) }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: Int, singleLine: Boolean = true, hint: Int? = null) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = singleLine,
        label = { Text(stringResource(label)) },
        supportingText = hint?.let { { Text(stringResource(it)) } },
        textStyle = textStyle,
        modifier = Modifier.fillMaxWidth().then(if (singleLine) Modifier else Modifier.heightIn(min = 96.dp)),
    )
}

/** Edits an event: title, all-day, start and end, place and description. A repeat rule is kept as it was. */
@Composable
fun EventEditor(initial: CalEvent, onDismiss: () -> Unit, onSave: (CalEvent) -> Unit) {
    val zone = ZoneId.systemDefault()
    var title by remember { mutableStateOf(initial.title.takeIf { it != "—" } ?: "") }
    var allDay by remember { mutableStateOf(initial.allDay) }
    var start by remember { mutableStateOf(Instant.ofEpochMilli(initial.start ?: System.currentTimeMillis()).atZone(zone)) }
    var end by remember {
        mutableStateOf(
            Instant.ofEpochMilli(initial.end ?: (initial.start ?: System.currentTimeMillis()) + 3_600_000).atZone(zone)
                // All-day events end at the next midnight: show the last day.
                .let { if (initial.allDay && initial.end != null && initial.end > (initial.start ?: 0)) it.minusDays(1) else it },
        )
    }
    var location by remember { mutableStateOf(initial.location ?: "") }
    var description by remember { mutableStateOf(initial.description ?: "") }
    val endOk = if (allDay) !end.toLocalDate().isBefore(start.toLocalDate()) else !end.isBefore(start)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial.title.isBlank()) R.string.ics_new_event else R.string.ics_edit_event)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Field(title, { title = it }, R.string.ics_title)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ics_all_day), modifier = Modifier.weight(1f))
                    Switch(checked = allDay, onCheckedChange = { allDay = it })
                }
                Section(R.string.ics_starts)
                DateTimeRow(start, allDay) { new ->
                    val shift = java.time.Duration.between(start, new)
                    start = new
                    end = end.plus(shift) // moving the start keeps the length
                }
                Section(R.string.ics_ends)
                DateTimeRow(end, allDay) { end = it }
                if (!endOk) Text(stringResource(R.string.ics_end_before_start), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (initial.rrule != null) Text(stringResource(R.string.ics_repeat_kept), style = MaterialTheme.typography.bodySmall)
                Field(location, { location = it }, R.string.ics_location)
                Field(description, { description = it }, R.string.ics_description, singleLine = false)
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && endOk, onClick = {
                val s: Long
                val e: Long
                if (allDay) {
                    s = start.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
                    e = end.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                } else {
                    s = start.withSecond(0).withNano(0).toInstant().toEpochMilli()
                    e = end.withSecond(0).withNano(0).toInstant().toEpochMilli()
                }
                // Unchanged times keep their exact original values (so the file isn't rewritten needlessly).
                val sameTime = allDay == initial.allDay &&
                    (if (allDay) s == (initial.start ?: -1) && e == (initial.end ?: -1)
                    else s / 60_000 == (initial.start ?: -1) / 60_000 && e / 60_000 == (initial.end ?: -1) / 60_000)
                onSave(
                    initial.copy(
                        title = if (title.trim() == initial.title.trim()) initial.title else title.trim(),
                        allDay = allDay,
                        start = if (sameTime) initial.start else s,
                        end = if (sameTime) initial.end else e,
                        location = location.trim().ifBlank { null }.let { if (it == initial.location?.trim()) initial.location else it },
                        description = description.trim().ifBlank { null }.let { if (it == initial.description?.trim()) initial.description else it },
                    ),
                )
            }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun DateTimeRow(value: ZonedDateTime, allDay: Boolean, onChange: (ZonedDateTime) -> Unit) {
    val context = LocalContext.current
    val dateText = remember(value) { DateFormat.getMediumDateFormat(context).format(java.util.Date(value.toInstant().toEpochMilli())) }
    val timeText = remember(value) { DateFormat.getTimeFormat(context).format(java.util.Date(value.toInstant().toEpochMilli())) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            DatePickerDialog(context, { _, y, m, d ->
                onChange(value.with(LocalDate.of(y, m + 1, d)))
            }, value.year, value.monthValue - 1, value.dayOfMonth).show()
        }) { Text(dateText) }
        if (!allDay) {
            OutlinedButton(onClick = {
                TimePickerDialog(context, { _, h, min ->
                    onChange(value.with(LocalTime.of(h, min)))
                }, value.hour, value.minute, DateFormat.is24HourFormat(context)).show()
            }) { Text(timeText) }
        }
    }
}
