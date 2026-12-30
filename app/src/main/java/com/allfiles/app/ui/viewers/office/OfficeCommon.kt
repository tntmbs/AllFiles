package com.allfiles.app.ui.viewers.office

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.allfiles.app.R
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocRun

/** Turns formatted runs into a Compose string. */
fun runsToAnnotated(runs: List<DocRun>): AnnotatedString = buildAnnotatedString {
    for (r in runs) {
        val start = length
        append(r.text)
        addStyle(r.look.span(), start, length)
        if (r.link != null && !r.link.startsWith("#")) addLink(androidx.compose.ui.text.LinkAnnotation.Url(r.link), start, length)
    }
}

@Composable
fun headingStyle(level: Int): TextStyle {
    val t = MaterialTheme.typography
    val base = when (level) {
        1 -> t.headlineMedium
        2 -> t.headlineSmall
        3 -> t.titleLarge
        4 -> t.titleMedium
        5, 6 -> t.titleSmall
        else -> t.bodyLarge
    }
    return base.copy(textDirection = TextDirection.Content)
}

fun com.allfiles.app.files.office.ParaAlign.textAlign(): TextAlign = when (this) {
    com.allfiles.app.files.office.ParaAlign.START -> TextAlign.Start
    com.allfiles.app.files.office.ParaAlign.CENTER -> TextAlign.Center
    com.allfiles.app.files.office.ParaAlign.END -> TextAlign.End
    com.allfiles.app.files.office.ParaAlign.JUSTIFY -> TextAlign.Justify
}

@Composable
fun ParaBlock(p: DocBlock.Para, modifier: Modifier = Modifier) {
    val prefix = p.listPrefix
    val indent = if (prefix != null) (16 * (p.listLevel + 1)).dp else 0.dp
    Row(modifier.fillMaxWidth().padding(start = indent, top = if (p.heading > 0) 8.dp else 2.dp, bottom = 2.dp)) {
        if (prefix != null) Text("$prefix ", style = headingStyle(p.heading))
        Text(runsToAnnotated(p.runs), style = headingStyle(p.heading).copy(textAlign = p.align.textAlign()), modifier = Modifier.weight(1f))
    }
}

@Composable
fun TableBlock(rows: List<List<String>>, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
        Column {
            for (row in rows) {
                Row {
                    for (cell in row) {
                        Box(
                            Modifier.widthIn(min = 72.dp, max = 220.dp).heightIn(min = 32.dp)
                                .border(0.5.dp, MaterialTheme.colorScheme.outline).padding(6.dp),
                        ) {
                            Text(cell, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PictureBlock(bytes: ByteArray, modifier: Modifier = Modifier) {
    AsyncImage(
        model = bytes,
        contentDescription = null,
        contentScale = ContentScale.FillWidth,
        modifier = modifier.fillMaxWidth().heightIn(max = 480.dp).padding(vertical = 6.dp),
    )
}

@Composable
fun BlockView(block: DocBlock, modifier: Modifier = Modifier) {
    when (block) {
        is DocBlock.Para -> ParaBlock(block, modifier)
        is DocBlock.Table -> TableBlock(block.rows, modifier)
        is DocBlock.Picture -> PictureBlock(block.bytes, modifier)
    }
}

@Composable
fun CenteredProgress() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun CenteredMessage(res: Int) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(stringResource(res), textAlign = TextAlign.Center)
    }
}

/** Maps a loading failure to a message. */
fun officeErrorRes(e: Throwable): Int = when {
    e is OutOfMemoryError || e is com.allfiles.app.files.FileTooLargeException -> R.string.error_office_too_large
    e.javaClass.simpleName.contains("Encrypted") -> R.string.error_office_encrypted
    e.javaClass.simpleName == "OldWordFileFormatException" || e.javaClass.simpleName == "OldFileFormatException" -> R.string.error_office_old_format
    else -> R.string.error_office_open_failed
}
