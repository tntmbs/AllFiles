package com.allfiles.app.ui.viewers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.allfiles.app.R
import com.allfiles.app.files.Kind
import com.allfiles.app.ui.common.iconFor
import com.allfiles.app.ui.file.OpenedFile
import com.allfiles.app.ui.file.Viewer

/**
 * Shown when AllFiles can't display a file: unsupported types (with Open with + Share), unknown types
 * (also Open as text / hex), and types whose viewer comes in a later version.
 */
@Composable
fun CantOpenScreen(
    file: OpenedFile,
    onOpenWith: () -> Unit,
    onShare: () -> Unit,
    onOpenAsText: () -> Unit,
    onOpenHex: () -> Unit,
) {
    val kind = file.type.kind
    val (titleRes, bodyRes) = when {
        file.viewer == Viewer.COMING_SOON -> R.string.cant_open_soon_title to R.string.cant_open_soon_body
        kind == Kind.GOOGLE_SHORTCUT -> R.string.cant_open_title to R.string.cant_open_google
        kind == Kind.UNSUPPORTED -> R.string.cant_open_title to R.string.cant_open_unsupported
        file.facts.size == 0L -> R.string.cant_open_title to R.string.file_empty
        else -> R.string.cant_open_unknown_title to R.string.cant_open_unknown_body
    }
    // Text and hex viewers are offered for unknown files, and for types whose viewer is still to come.
    val offerRaw = kind == Kind.UNKNOWN || file.viewer == Viewer.COMING_SOON

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(iconFor(kind), contentDescription = null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(titleRes), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(bodyRes), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenWith, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.action_open_with))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onShare, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Share, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.action_share))
        }
        if (offerRaw && file.facts.size != 0L) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenAsText, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_open_as_text)) }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenHex, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_open_hex)) }
        }
    }
}
