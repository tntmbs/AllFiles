package com.allfiles.app.ui.scan

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.create.NewType
import com.allfiles.app.files.scan.OcrLanguage

/** The recognised text, free to fix before copying, sharing or saving. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextResultView(text: String, onChange: (String) -> Unit, busy: Boolean, context: Context, onSave: (NewType) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.scan_text_check), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = text, onValueChange = onChange,
            textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
        val ready = text.isNotBlank() && !busy
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = ready, onClick = { onSave(NewType.DOCUMENT) }) { Text(stringResource(R.string.scan_save_word)) }
            OutlinedButton(enabled = ready, onClick = { onSave(NewType.TEXT) }) { Text(stringResource(R.string.scan_save_text)) }
            OutlinedButton(enabled = ready, onClick = {
                runCatching { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text)) }
            }) { Text(stringResource(R.string.scan_copy)) }
            OutlinedButton(enabled = ready, onClick = {
                runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }
            }) { Text(stringResource(R.string.action_share)) }
        }
    }
}

/** The recognised table; every cell can be fixed before saving. */
@Composable
fun TableResultView(table: ScanResult.Table, onChange: (ScanResult.Table) -> Unit, busy: Boolean, onSave: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.scan_table_check), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // A Hebrew table starts on the right, an English one on the left, whatever the app's language is.
        CompositionLocalProvider(LocalLayoutDirection provides if (table.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().horizontalScroll(rememberScrollState())) {
                itemsIndexed(table.rows) { r, row ->
                    Row {
                        row.forEachIndexed { c, v ->
                            BasicTextField(
                                value = v,
                                onValueChange = { new -> onChange(table.copy(rows = table.rows.mapIndexed { i, old -> if (i != r) old else old.mapIndexed { k, x -> if (k == c) new else x } })) },
                                textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, textDirection = TextDirection.Content),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier.width(120.dp).border(0.5.dp, MaterialTheme.colorScheme.outlineVariant).padding(8.dp),
                            )
                        }
                    }
                }
            }
        }
        Row {
            Button(enabled = !busy, onClick = onSave) { Text(stringResource(R.string.scan_save_sheet)) }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(enabled = !busy, onClick = { onChange(ScanResult.Table(table.rows.map { it.reversed() }, !table.rtl)) }) { Text(stringResource(R.string.scan_table_flip)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LanguageChips(selected: OcrLanguage, enabled: Boolean = true, onSelect: (OcrLanguage) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((l, label) in listOf(OcrLanguage.BOTH to R.string.scan_lang_both, OcrLanguage.HEBREW to R.string.scan_lang_hebrew, OcrLanguage.ENGLISH to R.string.scan_lang_english)) {
            FilterChip(selected = l == selected, enabled = enabled, onClick = { onSelect(l) }, label = { Text(stringResource(label)) },
                // Readable over the camera picture too.
                colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface))
        }
    }
}
