package com.bayan.studio.ui.listening

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.ReciterImages

@Composable
internal fun ListeningSourcesDialog(model: ListeningViewModel, onDismiss: () -> Unit, onArchive: (ListeningReader) -> Unit) {
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(model) { model.loadFullCatalog() }
    val catalog = (model.catalog as? ListeningLoad.Ready)?.value
    val readersBySource = remember(catalog) { catalog?.readers.orEmpty().groupBy { it.sourceId } }
    var openError by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("مصادر التلاوة") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.heightIn(max = 400.dp).testTag("listening-sources-list")) {
                    items(model.listeningProviders, key = { it.id }) { provider ->
                        val readers = readersBySource[provider.id].orEmpty()
                        val status = when (model.catalogChecks[provider.id]) {
                            null -> if (provider.id in model.catalogSourceIds) ListeningSourceStatus.UNCHECKED else ListeningSourceStatus.UNAVAILABLE
                            ListeningCatalogCheck.LOADING -> ListeningSourceStatus.LOADING
                            ListeningCatalogCheck.FAILED -> if (readers.isEmpty()) ListeningSourceStatus.UNAVAILABLE else ListeningSourceStatus.CACHED
                            ListeningCatalogCheck.READY -> if (readers.isEmpty()) ListeningSourceStatus.EMPTY else provider.status
                        }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("listening-source-${provider.id}")
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ListeningSourceMark(provider)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(provider.name, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content))
                                ListeningSourceBadge(status)
                                readers.filter { it.isArchive }.forEach { archive ->
                                        TextButton(onClick = { onArchive(archive) }, modifier = Modifier.testTag("listening-open-archive-${provider.id}")) {
                                            Text(archive.name)
                                        }
                                    }
                            }
                            IconButton(onClick = {
                                openError = runCatching { uriHandler.openUri(provider.website) }.isFailure
                            }) {
                                Icon(Icons.Outlined.Language, "فتح موقع ${provider.name}")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                if (openError) Text("تعذّر فتح موقع المصدر.", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("تم") } },
        dismissButton = {
            if (model.catalogUnavailableSourceIds.isNotEmpty()) {
                TextButton(onClick = model::retryUnavailableSources, enabled = model.catalogPendingSourceIds.isEmpty()) {
                    Text("إعادة المحاولة")
                }
            }
        },
    )
}

@Composable
private fun ListeningSourceBadge(status: ListeningSourceStatus) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (status) {
        ListeningSourceStatus.UNAVAILABLE, ListeningSourceStatus.LOADING, ListeningSourceStatus.UNCHECKED,
        ListeningSourceStatus.EMPTY, ListeningSourceStatus.CACHED ->
            colors.surfaceVariant to colors.onSurfaceVariant
        ListeningSourceStatus.AUDIO_ONLY, ListeningSourceStatus.VERSE_AUDIO,
        ListeningSourceStatus.SELECTED_RECORDINGS -> colors.secondaryContainer to colors.onSecondaryContainer
        ListeningSourceStatus.AVAILABLE -> colors.primaryContainer to colors.onPrimaryContainer
    }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Text(status.title, Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun ListeningSourceMark(provider: ListeningProvider) {
    val image = rememberListeningImage(provider.logoUrl)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.size(40.dp),
        shape = MaterialTheme.shapes.small,
        color = if (image == null) colors.secondaryContainer else Color.White,
        contentColor = colors.onSecondaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (image == null) Text(provider.initials, style = MaterialTheme.typography.labelMedium)
            else Image(image, contentDescription = null, Modifier.size(32.dp), contentScale = ContentScale.Fit)
        }
    }
}

@Composable
private fun rememberListeningImage(url: String?): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    val bitmap by key(url) {
        produceState(ReciterImages.cached(url)?.asImageBitmap(), context, url) {
            if (url != null) value = ReciterImages.load(context, url)?.asImageBitmap()
        }
    }
    return bitmap
}

@Composable
internal fun ListeningReciterAvatar(portraitUrl: String?, modifier: Modifier = Modifier, variant: Int = 0) {
    val image = rememberListeningImage(portraitUrl)
    if (image == null) ListeningArtwork(modifier.clip(CircleShape), variant)
    else Image(image, null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
}
