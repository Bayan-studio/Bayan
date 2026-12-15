package com.bayan.studio.ui.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bayan.studio.ui.BayanViewModel
import com.bayan.studio.ui.arabic
import com.bayan.studio.ui.DeleteDownloadButton
import com.bayan.studio.ui.DownloadProgressDetails
import com.bayan.studio.ui.downloadMegabytes
import com.bayan.studio.ui.storedDownloadSize

@Composable
internal fun ListeningDownloadsScreen(model: ListeningViewModel, studio: BayanViewModel, onBack: () -> Unit, onOpen: ((String) -> Unit)? = null) {
    val state = model.playlists
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val playlists = (state as? ListeningLoad.Ready)?.value.orEmpty().filter { it.tracks.isNotEmpty() }
        .sortedBy { model.downloads.inventory[it.id].isNullOrEmpty() }
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
        if (onOpen != null) ListeningPageTitle("تنزيلات المشغّل", onBack)
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag("listening-downloads"),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (onOpen != null) item { DeviceRecordingsSection(studio, Modifier.padding(horizontal = 16.dp)) }
            when (state) {
                ListeningLoad.Idle, ListeningLoad.Loading -> item {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                }
                is ListeningLoad.Error -> item { ListeningStatus(state.message, model::loadPlaylists) }
                is ListeningLoad.Ready -> {
                    if (playlists.isEmpty()) item {
                        ListeningStatus("أضف تلاوات إلى إحدى قوائمك المحفوظة لإتاحتها للتنزيل.")
                    } else {
                        playlists.forEach { playlist ->
                            item(key = playlist.id) {
                                val saved = model.downloads.inventory[playlist.id].orEmpty()
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 56.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(Modifier.weight(1f).heightIn(min = 56.dp).then(if (onOpen != null) Modifier.clickable { onOpen(playlist.id) } else Modifier),
                                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            ListeningPlaylistArtwork(playlist, model, Modifier.size(48.dp))
                                            Text(playlist.name, style = MaterialTheme.typography.titleMedium)
                                        }
                                        if (saved.isNotEmpty()) {
                                            DeleteDownloadButton(playlist.name, !model.downloadsBusy,
                                                "listening-download-delete-${playlist.id}") { removeId = playlist.id }
                                        }
                                    }
                                    ListeningDownloadActions(playlist, model)
                                    if (saved.isNotEmpty()) TextButton(onClick = {
                                        expanded = if (expanded == playlist.id) null else playlist.id
                                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(if (expanded == playlist.id) "إخفاء التلاوات" else "عرض التلاوات المنزّلة (${arabic(saved.size)})")
                                    }
                                    HorizontalDivider()
                                }
                            }
                            if (expanded == playlist.id) {
                                val saved = model.downloads.inventory[playlist.id].orEmpty()
                                items(playlist.tracks.filter { it.id in saved }, key = { "saved-${playlist.id}-${it.id}" }) { track ->
                                    var confirm by rememberSaveable { mutableStateOf(false) }
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 56.dp),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            ListeningTrackTitle(track, MaterialTheme.typography.titleSmall)
                                            Text("${track.readerName} · ${storedDownloadSize(saved.getValue(track.id))}",
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                        DeleteDownloadButton(track.title, !model.downloadsBusy, "delete-track-${track.id}") { confirm = true }
                                    }
                                    HorizontalDivider()
                                    if (confirm) ListeningRemoveDownloadDialog(playlist, model, track) { confirm = false }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    playlists.firstOrNull { it.id == removeId }?.let { playlist ->
        ListeningRemoveDownloadDialog(playlist, model) { removeId = null }
    }
}

@Composable
internal fun ListeningDownloadActions(
    playlist: ListeningPlaylist, model: ListeningViewModel, showButton: Boolean = true,
) {
    val downloads = model.downloads
    val stored = downloads.inventory[playlist.id].orEmpty()
    val running = downloads.progress?.takeIf { it.playlistId == playlist.id }
    val removing = downloads.removingId == playlist.id
    val error = downloads.errors[playlist.id]
    val complete = playlist.tracks.isNotEmpty() && stored.size == playlist.tracks.size
    val busy = model.downloadsBusy
    val size = storedDownloadSize(stored.values.sum())
    val colors = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val status = when {
            removing -> "جارٍ حذف التنزيل…"
            running?.pausing == true -> "جارٍ إيقاف التنزيل…"
            running?.measuring == true -> "جارٍ التحقق من حجم تسجيلات القائمة…"
            running != null -> "جارٍ التنزيل من ${running.track.sourceName}"
            complete -> "متاحة دون اتصال · ١٠٠٪ · ${downloadMegabytes(stored.values.sum())}"
            stored.isNotEmpty() -> "اكتمل ${arabic(stored.size)} من ${arabic(playlist.tracks.size)} · $size"
            else -> "غير منزّلة"
        }
        Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("listening-download-status-${playlist.id}"),
            style = typography.bodySmall, color = if (complete && !removing) colors.primary else colors.onSurfaceVariant)
        if (running != null) {
            if (!running.measuring && !running.pausing) ListeningTrackTitle(running.track, typography.titleSmall)
            val transfer by running.transfer.progress.collectAsState()
            DownloadProgressDetails(transfer, (running.completed.toFloat() / running.total).takeIf { running.total > 1 },
                singleBody = running.singleBody)
            if (running.total > 1) {
                Text("اكتمل ${arabic(running.completed)} من ${arabic(running.total)}", style = typography.bodySmall)
            }
            if (running.retainedBytes > 0) {
                Text("محفوظ سابقًا ${downloadMegabytes(running.retainedBytes)}", style = typography.bodySmall)
            }
            if (showButton) TextButton(
                onClick = downloads::pause, enabled = !running.pausing,
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-pause-download"),
            ) { Text("إيقاف التنزيل") }
        } else {
            error?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = typography.bodySmall, color = colors.error)
            }
            if (showButton && !complete && !removing) {
                TextButton(
                    onClick = { model.downloadPlaylist(playlist.id) }, enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("listening-download-playlist-${playlist.id}"),
                ) {
                    Icon(Icons.Outlined.DownloadForOffline, null, Modifier.size(20.dp))
                    Text(when {
                        stored.isNotEmpty() -> "متابعة التنزيل"
                        error != null -> "إعادة محاولة التنزيل"
                        else -> "تنزيل القائمة"
                    }, Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
internal fun ListeningRemoveDownloadDialog(playlist: ListeningPlaylist, model: ListeningViewModel,
    track: ListeningTrack? = null, onDismiss: () -> Unit) {
    val stopsPlayback = model.playingSavedPlaylistId == playlist.id && (track == null || model.playback.track?.id == track.id)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (track == null) "حذف تنزيل القائمة؟" else "حذف تنزيل التلاوة؟") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (track != null) ListeningTrackTitle(track, MaterialTheme.typography.titleMedium)
                Text(if (track == null) "ستُحذف ملفات الصوت لقائمة «${playlist.name}» من الجهاز. وتبقى القائمة محفوظة."
                    else "سيُحذف ملف الصوت من تنزيلات «${playlist.name}». وتبقى التلاوة في القائمة.")
                if (stopsPlayback) Text("سيتوقف التشغيل الحالي.")
            }
        },
        confirmButton = {
            TextButton(
                onClick = { model.removePlaylistDownload(playlist.id, track?.id); onDismiss() }, enabled = !model.downloadsBusy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-confirm-delete-download"),
            ) { Text("حذف التنزيل", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("إلغاء") } },
    )
}

internal val ListeningViewModel.downloadsBusy: Boolean
    get() = playlistSaving || downloads.progress != null || downloads.removingId != null
