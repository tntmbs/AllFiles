package com.allfiles.app.ui.common

import android.content.Context
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.allfiles.app.R
import com.allfiles.app.files.Kind

fun iconFor(kind: Kind): ImageVector = when (kind) {
    Kind.PLAIN_TEXT, Kind.MARKDOWN, Kind.RTF -> Icons.AutoMirrored.Filled.TextSnippet
    Kind.CODE, Kind.DATA, Kind.HTML -> Icons.Filled.Code
    Kind.CSV, Kind.TSV, Kind.XLSX, Kind.XLS, Kind.ODS -> Icons.Filled.TableChart
    Kind.DOCX, Kind.DOC, Kind.ODT -> Icons.Filled.Description
    Kind.PPTX, Kind.PPT, Kind.ODP -> Icons.Filled.Slideshow
    Kind.PDF -> Icons.Filled.PictureAsPdf
    Kind.IMAGE -> Icons.Filled.Image
    Kind.VIDEO -> Icons.Filled.VideoFile
    Kind.AUDIO -> Icons.Filled.AudioFile
    Kind.MIDI -> Icons.Filled.MusicNote
    Kind.ARCHIVE -> Icons.Filled.Archive
    Kind.ACCESS_DB, Kind.SQLITE_DB -> Icons.Filled.Storage
    Kind.EPUB -> Icons.AutoMirrored.Filled.MenuBook
    Kind.VCARD -> Icons.Filled.Contacts
    Kind.ICALENDAR -> Icons.Filled.CalendarMonth
    Kind.FONT -> Icons.Filled.FontDownload
    Kind.GOOGLE_SHORTCUT, Kind.UNSUPPORTED -> Icons.Filled.Block
    Kind.UNKNOWN -> Icons.AutoMirrored.Filled.InsertDriveFile
}

/** A bright colour per file type, used for icon tiles so files are easy to tell apart at a glance. */
fun colorFor(kind: Kind): Color = when (kind) {
    Kind.PDF -> Color(0xFFE5393B)
    Kind.DOCX, Kind.DOC, Kind.ODT, Kind.RTF -> Color(0xFF2F6FED)
    Kind.CSV, Kind.TSV, Kind.XLSX, Kind.XLS, Kind.ODS -> Color(0xFF1E9E5A)
    Kind.PPTX, Kind.PPT, Kind.ODP -> Color(0xFFF2711C)
    Kind.IMAGE -> Color(0xFF9C4DF4)
    Kind.VIDEO -> Color(0xFFD6336C)
    Kind.AUDIO, Kind.MIDI -> Color(0xFFEC4899)
    Kind.ARCHIVE -> Color(0xFFD99A00)
    Kind.CODE, Kind.DATA, Kind.HTML -> Color(0xFF0F9D9A)
    Kind.ACCESS_DB, Kind.SQLITE_DB -> Color(0xFF6D5AE6)
    Kind.EPUB -> Color(0xFF8D6E63)
    Kind.VCARD, Kind.ICALENDAR -> Color(0xFF0EA5E9)
    Kind.FONT -> Color(0xFF475569)
    Kind.PLAIN_TEXT, Kind.MARKDOWN -> Color(0xFF64748B)
    Kind.GOOGLE_SHORTCUT, Kind.UNSUPPORTED, Kind.UNKNOWN -> Color(0xFF78716C)
}

/** A rounded tile in the file type's colour with a white icon. */
@Composable
fun KindTile(kind: Kind, size: Dp = 48.dp, modifier: Modifier = Modifier) {
    val c = colorFor(kind)
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size / 3.2f))
            .background(Brush.linearGradient(listOf(c, c.copy(alpha = 0.78f)))),
        contentAlignment = Alignment.Center,
    ) {
        Icon(iconFor(kind), contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.52f))
    }
}

fun kindFromName(name: String): Kind = runCatching { Kind.valueOf(name) }.getOrDefault(Kind.UNKNOWN)

fun formatSize(context: Context, size: Long): String =
    if (size < 0) context.getString(R.string.size_unknown) else Formatter.formatShortFileSize(context, size)

fun formatDate(context: Context, time: Long): String =
    if (time <= 0) context.getString(R.string.date_unknown)
    else DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)

/** Back arrow that mirrors automatically in right-to-left (Hebrew). */
@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
    }
}

/** Human-readable name of a file kind, for File info. */
fun kindLabel(context: Context, kind: Kind): String = context.getString(
    when (kind) {
        Kind.PLAIN_TEXT -> R.string.kind_text
        Kind.MARKDOWN -> R.string.kind_markdown
        Kind.HTML -> R.string.kind_html
        Kind.CODE -> R.string.kind_code
        Kind.DATA -> R.string.kind_data
        Kind.CSV, Kind.TSV -> R.string.kind_table
        Kind.DOCX, Kind.DOC, Kind.ODT, Kind.RTF -> R.string.kind_document
        Kind.XLSX, Kind.XLS, Kind.ODS -> R.string.kind_spreadsheet
        Kind.PPTX, Kind.PPT, Kind.ODP -> R.string.kind_presentation
        Kind.PDF -> R.string.kind_pdf
        Kind.IMAGE -> R.string.kind_image
        Kind.VIDEO -> R.string.kind_video
        Kind.AUDIO, Kind.MIDI -> R.string.kind_audio
        Kind.ARCHIVE -> R.string.kind_archive
        Kind.ACCESS_DB, Kind.SQLITE_DB -> R.string.kind_database
        Kind.EPUB -> R.string.kind_ebook
        Kind.VCARD -> R.string.kind_contact
        Kind.ICALENDAR -> R.string.kind_calendar
        Kind.FONT -> R.string.kind_font
        Kind.GOOGLE_SHORTCUT -> R.string.kind_google_shortcut
        Kind.UNSUPPORTED -> R.string.kind_unsupported
        Kind.UNKNOWN -> R.string.kind_unknown
    },
)

/** A list row (headline + optional leading icon and supporting text) using the current Material 3 ListItem. */
@Composable
fun AppListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    leadingContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    ListItem(
        modifier = modifier,
        leadingContent = leadingContent,
        supportingContent = supportingContent,
        trailingContent = trailingContent,
        colors = ListItemDefaults.colors(leadingIconColor = MaterialTheme.colorScheme.primary),
        content = headlineContent,
    )
}
