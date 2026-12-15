package com.bayan.studio.ui.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bayan.studio.ui.arabic

@Composable
internal fun Modifier.listeningFocusOutline(shape: Shape): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier)
}

@Composable
internal fun ListeningTrackTitle(
    track: ListeningTrack, style: TextStyle, centered: Boolean = false,
    maxLines: Int = 2, color: Color = Color.Unspecified,
) {
    val alignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
    val textAlign = if (centered) TextAlign.Center else TextAlign.Start
    Column(horizontalAlignment = alignment) {
        Text(track.surahTitle, style = style, color = color, textAlign = textAlign, maxLines = maxLines,
            overflow = TextOverflow.Ellipsis)
        track.ayahLabel?.let { range ->
            Text(range, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign)
        }
    }
}

@Composable
internal fun ListeningMiniPlayer(model: ListeningViewModel, onOpen: () -> Unit) {
    val state = model.playback
    val track = state.track ?: return
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("listening-mini-player"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = "فتح المشغّل", onClick = onOpen)
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    ListeningReciterAvatar(model.portraitFor(track), Modifier.size(40.dp), variant = track.id.hashCode())
                    Column(Modifier.weight(1f)) {
                        ListeningTrackTitle(track, MaterialTheme.typography.titleSmall, maxLines = 1)
                        val subtitle = if (state.phase == ListeningPhase.PAUSED) track.readerName else state.shortStatus() ?: track.readerName
                        Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val (icon, label) = state.action()
                IconButton(onClick = model::playPause, modifier = Modifier.size(48.dp).testTag("listening-mini-play-pause")) {
                    Icon(icon, label, modifier = Modifier.size(28.dp))
                }
            }
            if (state.phase == ListeningPhase.LOADING) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (state.durationMs > 0) LinearProgressIndicator(
                progress = { state.positionMs.toFloat() / state.durationMs },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun ListeningTrackRow(
    track: ListeningTrack, model: ListeningViewModel, onPlay: () -> Unit, menuLabel: String,
    menuEnabled: Boolean = true, playlistId: String? = null, playEnabled: Boolean = true,
    onDownload: (() -> Unit)? = null, onRemoveDownload: (() -> Unit)? = null,
    chapterNumber: Int? = null, onMenuAction: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val activePhase by remember(model, track.id, playlistId) {
        derivedStateOf {
            model.playback.takeIf {
                it.track?.id == track.id && (playlistId == null || model.playingSavedPlaylistId == playlistId)
            }?.phase
        }
    }
    val playing = activePhase == ListeningPhase.PLAYING
    val togglePlayback = playing || activePhase == ListeningPhase.PAUSED
    val rangeTag = track.id.ayahs?.let { "-${it.first}-${it.last}" }.orEmpty()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 64.dp).listeningFocusOutline(MaterialTheme.shapes.small)
                .clickable(enabled = playEnabled, onClickLabel = if (playing) "إيقاف مؤقت" else "تشغيل",
                    onClick = if (togglePlayback) model::playPause else onPlay)
                .testTag("listening-track-${track.id.readerId}-${track.id.chapterId}$rangeTag"),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (playing) {
                Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Equalizer, "قيد التشغيل", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            } else if (chapterNumber != null) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    Text(arabic(chapterNumber), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else ListeningReciterAvatar(model.portraitFor(track), Modifier.size(44.dp), variant = track.id.hashCode())
            Column(Modifier.weight(1f)) {
                ListeningTrackTitle(track, MaterialTheme.typography.titleMedium)
                if (chapterNumber == null) Text(if (playlistId != null) "${track.readerName} · ${track.sourceName}" else track.readerName,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onRemoveDownload != null) Text("متاحة دون اتصال", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        Box {
            IconButton(onClick = { menu = true }, enabled = menuEnabled,
                modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape)) {
                Icon(Icons.Outlined.MoreVert, "خيارات ${track.displayTitle()}")
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                onDownload?.let { download ->
                    DropdownMenuItem(text = { Text(if (track.id.ayahs == null && track.id.chapterId.chapterOrdinal() != null)
                        "تنزيل السورة" else "تنزيل التلاوة") }, leadingIcon = { Icon(Icons.Outlined.DownloadForOffline, null) },
                        enabled = !model.downloadsBusy, modifier = Modifier.testTag("listening-download-track"),
                        onClick = { menu = false; download() })
                }
                onRemoveDownload?.let { remove ->
                    com.bayan.studio.ui.RemoveDownloadMenuItem(enabled = !model.downloadsBusy) { menu = false; remove() }
                }
                DropdownMenuItem(text = { Text(menuLabel) }, onClick = { menu = false; onMenuAction() })
            }
        }
    }
}

internal fun ListeningPlayback.action(): Pair<ImageVector, String> = when {
    showsPause -> Icons.Filled.Pause to "إيقاف مؤقت"
    phase == ListeningPhase.ERROR -> Icons.Outlined.Refresh to "إعادة المحاولة"
    phase == ListeningPhase.ENDED -> Icons.Outlined.Replay to "إعادة التشغيل"
    else -> Icons.Filled.PlayArrow to "تشغيل"
}

internal fun ListeningPlayback.shortStatus(): String? = when (phase) {
    ListeningPhase.LOADING -> "جارٍ تحميل التلاوة…"
    ListeningPhase.ERROR -> "تعذّر التشغيل"
    ListeningPhase.ENDED -> "انتهت التلاوة"
    ListeningPhase.PAUSED -> "متوقّف مؤقتًا"
    ListeningPhase.PLAYING -> null
}
