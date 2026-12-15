package com.bayan.studio.ui.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bayan.studio.ui.arabic

@Composable
internal fun ListeningLibrary(
    model: ListeningViewModel, onOpen: (String) -> Unit, onCreate: () -> Unit, onDownloads: () -> Unit,
) {
    val state = model.playlists
    Column(Modifier.widthIn(max = 1200.dp).fillMaxSize()) {
        ListeningPageTitle("قوائم الاستماع") {
            IconButton(onClick = onDownloads, modifier = Modifier.size(48.dp).testTag("listening-downloads-open")) {
                Icon(Icons.Outlined.DownloadForOffline, "تنزيلات المشغّل")
            }
            IconButton(onClick = onCreate, enabled = state is ListeningLoad.Ready && !model.playlistSaving,
                modifier = Modifier.size(48.dp).testTag("listening-create-playlist")) {
                Icon(Icons.Outlined.Add, "إنشاء قائمة")
            }
        }
        when (state) {
            ListeningLoad.Idle, ListeningLoad.Loading -> PlaylistLoading()
            is ListeningLoad.Error -> ListeningStatus(state.message, model::loadPlaylists)
            is ListeningLoad.Ready -> if (state.value.isEmpty()) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("لا توجد قوائم بعد", style = MaterialTheme.typography.titleLarge)
                    Text("اجمع التلاوات التي تريد الرجوع إليها في قوائمك الخاصة.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onCreate, modifier = Modifier.heightIn(min = 48.dp)) { Text("إنشاء قائمة") }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(320.dp),
                    modifier = Modifier.fillMaxSize().testTag("listening-playlists"),
                    contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.value, key = { it.id }) { playlist ->
                        PlaylistRow(playlist, model, onClick = { onOpen(playlist.id) }, quickActions = true)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ListeningPlaylistDetail(
    playlist: ListeningPlaylist, model: ListeningViewModel, onBack: () -> Unit, onBrowse: () -> Unit,
    onRename: () -> Unit, onDelete: () -> Unit, onAddReader: () -> Unit, onPlayTelevision: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var removeDownload by rememberSaveable(playlist.id) { mutableStateOf(false) }
    var removeTrackId by rememberSaveable(playlist.id) { mutableStateOf<String?>(null) }
    var removeTrackDownload by remember(playlist.id) { mutableStateOf<ListeningTrack?>(null) }
    val localTracks = model.downloads.inventory[playlist.id].orEmpty()
    val locked = model.playlistSaving || model.downloads.locksPlaylist(playlist.id)
    val canPlay = model.downloads.removingId != playlist.id

    val trackRows: LazyListScope.() -> Unit = {
        items(playlist.tracks.size, key = { playlist.tracks[it].id.toString() }) { index ->
            val track = playlist.tracks[index]
            val downloaded = track.id in localTracks
            ListeningTrackRow(track, model, onPlay = { model.playSavedPlaylist(playlist.id, index) },
                menuLabel = "إزالة من القائمة", menuEnabled = !locked, playlistId = playlist.id, playEnabled = canPlay,
                onDownload = if (!downloaded) ({ model.downloads.startTrack(playlist, track) }) else null,
                onRemoveDownload = if (downloaded) ({ removeTrackDownload = track }) else null,
                onMenuAction = { removeTrackId = track.id.toString() })
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 1200.dp).fillMaxSize().testTag("listening-playlist-page")) {
        val wide = maxWidth >= 840.dp || maxWidth >= 600.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            ListeningPageTitle("قوائم الاستماع", onBack) {
                IconButton(onClick = onAddReader, enabled = !locked,
                    modifier = Modifier.size(48.dp).testTag("listening-playlist-add-reader")) {
                    Icon(Icons.Outlined.LibraryAdd, "إضافة تلاوات قارئ")
                }
                Box {
                    IconButton(onClick = { menu = true }, enabled = !locked, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.MoreVert, "خيارات القائمة")
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("تغيير الاسم") }, onClick = { menu = false; onRename() })
                        DropdownMenuItem(text = { Text("حذف القائمة") }, onClick = { menu = false; onDelete() })
                        if (localTracks.isNotEmpty()) {
                            com.bayan.studio.ui.RemoveDownloadMenuItem(enabled = !model.downloadsBusy) { menu = false; removeDownload = true }
                        }
                    }
                }
            }
            if (wide && playlist.tracks.isNotEmpty()) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(.46f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        PlaylistOverview(playlist, model, onBrowse, onPlayTelevision)
                    }
                    VerticalDivider()
                    LazyColumn(Modifier.weight(.54f).fillMaxHeight().testTag("listening-playlist-detail"),
                        contentPadding = PaddingValues(bottom = 16.dp), content = trackRows)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().testTag("listening-playlist-detail"), contentPadding = PaddingValues(bottom = 16.dp)) {
                    item(key = "overview") { PlaylistOverview(playlist, model, onBrowse, onPlayTelevision) }
                    trackRows()
                }
            }
        }
    }
    if (removeDownload) ListeningRemoveDownloadDialog(playlist, model) { removeDownload = false }
    removeTrackDownload?.let { track ->
        ListeningRemoveDownloadDialog(playlist, model, track) { removeTrackDownload = null }
    }
    removeTrackId?.let { id -> playlist.tracks.firstOrNull { it.id.toString() == id } }?.let { track ->
        AlertDialog(
            onDismissRequest = { removeTrackId = null },
            title = { Text("إزالة التلاوة من القائمة؟") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ListeningTrackTitle(track, MaterialTheme.typography.titleMedium)
                Text("ستُزال هذه التلاوة من «${playlist.name}».")
                if (track.id in localTracks) Text("سيُحذف أيضًا تنزيل هذه التلاوة الخاص بالقائمة.")
            } },
            confirmButton = {
                TextButton(
                    onClick = { model.removeTrack(playlist.id, track.id); removeTrackId = null },
                    enabled = !locked, modifier = Modifier.heightIn(min = 48.dp).testTag("listening-confirm-remove-track"),
                ) { Text("إزالة", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removeTrackId = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("إلغاء") } },
        )
    }
}

@Composable
private fun PlaylistOverview(
    playlist: ListeningPlaylist, model: ListeningViewModel, onBrowse: () -> Unit, onPlayTelevision: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val artworkSize = (maxWidth / 3).coerceAtMost(144.dp)
            val detailsWidth = maxWidth - artworkSize - 12.dp
            val compact = detailsWidth < 320.dp
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ListeningPlaylistArtwork(playlist, model, Modifier.size(artworkSize))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(playlist.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                    val credits = remember(playlist.tracks) { playlist.readerNames() }
                    if (credits.isNotEmpty()) Text(credits, Modifier.testTag("listening-playlist-readers"),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(trackCount(playlist.tracks.size), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (playlist.tracks.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val canPlay = model.downloads.removingId != playlist.id
                            ListeningOverviewAction(Icons.Outlined.PlayArrow, "تشغيل القائمة", if (compact) "تشغيل" else "تشغيل القائمة",
                                canPlay, Modifier.testTag("listening-play-playlist"), primary = true) { model.playSavedPlaylist(playlist.id) }
                            PlaylistDownloadButton(playlist, model, showLabel = true, compact = compact)
                            ListeningOverviewAction(Icons.Outlined.Tv, "تشغيل القائمة في التلفاز", if (compact) "التلفاز" else "تلفاز القرآن",
                                canPlay, Modifier.testTag("listening-tv-playlist"), onClick = onPlayTelevision)
                        }
                        ListeningDownloadActions(playlist, model, showButton = false)
                    }
                }
            }
        }
        if (playlist.tracks.isEmpty()) {
            Text("يمكنك إضافة تلاوة إلى هذه القائمة من خيارات التلاوة.")
            TextButton(onClick = onBrowse, modifier = Modifier.heightIn(min = 48.dp)) { Text("استكشف السور والقرّاء") }
        }
    }
}

private fun ListeningTrack.playlistReaderKey(): String =
    personKey?.takeIf(String::isNotBlank) ?: listeningPersonKey(readerName).ifBlank { "${id.sourceId}:${id.readerId}" }

private fun ListeningPlaylist.readerNames(): String {
    val names = tracks.asSequence().distinctBy { it.playlistReaderKey() }.take(3).map { it.readerName }.toList()
    return names.take(2).joinToString("، ") + if (names.size > 2) " …" else ""
}

@Composable
internal fun ListeningPlaylistArtwork(playlist: ListeningPlaylist, model: ListeningViewModel, modifier: Modifier = Modifier) {
    val people = remember(playlist.tracks, model.catalog) {
        playlist.tracks.groupBy { it.playlistReaderKey() }.entries.take(2).map { (key, recordings) ->
            val editions = recordings.distinctBy { Triple(it.id.sourceId, it.id.readerId, it.portraitUrl) }
            key to editions.firstNotNullOfOrNull(model::portraitFor)
        }
    }
    BoxWithConstraints(modifier.testTag("listening-playlist-art-${playlist.id}")) {
        if (people.isEmpty()) ListeningArtwork(Modifier.fillMaxSize(), variant = playlist.id.hashCode())
        else if (people.size == 1) ListeningReciterAvatar(people.first().second, Modifier.fillMaxSize(), people.first().first.hashCode())
        else people.forEachIndexed { index, (key, portrait) ->
            val position = if (index == 0) Alignment.TopStart else Alignment.BottomEnd
            ListeningReciterAvatar(portrait, Modifier.align(position).size(minOf(maxWidth, maxHeight) * .68f)
                .background(MaterialTheme.colorScheme.surface, CircleShape).padding(2.dp), key.hashCode())
        }
    }
}

@Composable
private fun PlaylistDownloadButton(playlist: ListeningPlaylist, model: ListeningViewModel, showLabel: Boolean, compact: Boolean = true) {
    val downloads = model.downloads
    val stored = downloads.inventory[playlist.id].orEmpty()
    val running = downloads.progress?.takeIf { it.playlistId == playlist.id }
    val complete = playlist.tracks.isNotEmpty() && stored.size == playlist.tracks.size
    val label = when {
        running != null -> "إيقاف التنزيل"
        complete -> "متاحة دون اتصال"
        stored.isNotEmpty() -> "متابعة التنزيل"
        downloads.errors[playlist.id] != null -> "إعادة محاولة التنزيل"
        else -> "تنزيل القائمة"
    }
    val icon = when {
        running != null -> Icons.Outlined.Pause
        complete -> Icons.Outlined.Check
        else -> Icons.Outlined.DownloadForOffline
    }
    val caption = when {
        !showLabel -> null
        !compact -> label
        running != null -> "إيقاف"
        complete -> "منزّلة"
        else -> "تنزيل"
    }
    val tag = if (running != null) "listening-pause-download" else "listening-download-playlist-${playlist.id}"
    ListeningOverviewAction(icon, if (showLabel) label else "$label · ${playlist.name}", caption,
        enabled = if (running != null) !running.pausing else !complete && !model.downloadsBusy,
        modifier = Modifier.testTag(tag)) {
        if (running != null) downloads.pause() else model.downloadPlaylist(playlist.id)
    }
}

@Composable
internal fun ListeningOverviewAction(
    icon: ImageVector, label: String, caption: String?, enabled: Boolean,
    modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit,
) {
    if (caption == null) {
        IconButton(onClick, modifier.size(48.dp).listeningFocusOutline(CircleShape), enabled = enabled) { Icon(icon, label) }
    } else {
        val colors = MaterialTheme.colorScheme
        TextButton(onClick, modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).listeningFocusOutline(MaterialTheme.shapes.small)
            .semantics { contentDescription = label }, enabled = enabled, shape = MaterialTheme.shapes.small,
            colors = ButtonDefaults.textButtonColors(
                containerColor = if (primary) colors.primary else colors.secondaryContainer,
                contentColor = if (primary) colors.onPrimary else colors.onSecondaryContainer,
            ), contentPadding = PaddingValues(4.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, null, Modifier.size(20.dp))
                Text(caption, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

internal data class ListeningPlaylistAddition(val tracks: List<ListeningTrack>, val suggestedName: String? = null)

internal fun ListeningReader.playlistName() = listOfNotNull("تلاوات $name", detail, sourceName).joinToString(" · ").take(80)

@Composable
internal fun ListeningReaderAddition(
    track: ListeningTrack, model: ListeningViewModel, onDismiss: () -> Unit, onReady: (ListeningPlaylistAddition) -> Unit,
) {
    // A saved track keeps its exact edition even when its provider's directory has not been opened.
    val reader = remember(track) {
        ListeningReader(track.id.sourceId, track.sourceName, track.id.readerId, track.readerName,
            track.readerDetail, track.readerName, portraitUrl = track.portraitUrl,
            personKey = track.personKey ?: listeningPersonKey(track.readerName))
    }
    LaunchedEffect(reader.key) {
        model.loadCatalogSource("quran.com")
        model.loadReader(reader)
    }
    val result = model.recordingsForReader(reader)
    if (result is ListeningLoad.Ready && result.value.isNotEmpty()) {
        LaunchedEffect(reader.key, result.value) { onReady(ListeningPlaylistAddition(result.value, reader.playlistName())) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("إضافة قائمة القارئ كاملة") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reader.name, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(reader.detail, reader.sourceName).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                when (result) {
                    is ListeningLoad.Error -> ListeningStatus(result.message) {
                        model.retryCatalogSource("quran.com")
                        model.loadReader(reader)
                    }
                    is ListeningLoad.Ready -> Text("لا تتوفر تسجيلات سور لهذا الإصدار.")
                    else -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("جارٍ تحميل تسجيلات القارئ…")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

@Composable
internal fun ListeningAddReaderToPlaylistDialog(
    playlist: ListeningPlaylist, reader: ListeningReader, model: ListeningViewModel,
    onChooseAnother: () -> Unit, onDismiss: () -> Unit,
) {
    LaunchedEffect(reader.key) { model.loadReader(reader) }
    val state = model.recordingsForReader(reader)
    val recordings = (state as? ListeningLoad.Ready)?.value.orEmpty()
    val existing = remember(playlist.tracks) { playlist.tracks.mapTo(hashSetOf()) { it.id } }
    val newTracks = recordings.count { it.id !in existing }
    AlertDialog(
        onDismissRequest = { if (!model.playlistSaving) onDismiss() },
        title = { Text("إضافة كل تسجيلات القارئ") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reader.name, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(reader.detail, reader.sourceName).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (state) {
                    ListeningLoad.Idle, ListeningLoad.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("جارٍ تحميل تسجيلات القارئ…")
                    }
                    is ListeningLoad.Error -> ListeningStatus(state.message, onRetry = {
                        model.retryCatalogSource("quran.com")
                        model.loadReader(reader)
                    })
                    is ListeningLoad.Ready -> Text(when {
                        recordings.isEmpty() -> "لا تتوفر تسجيلات سور لهذا الإصدار."
                        newTracks == 0 -> "كل تسجيلات هذا الإصدار موجودة في «${playlist.name}»."
                        else -> "تلاوات جديدة في «${playlist.name}» (${arabic(newTracks)})"
                    })
                }
                PlaylistWriteStatus(model)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { model.addTracks(playlist.id, recordings, onDismiss) },
                enabled = newTracks > 0 && !model.playlistSaving && !model.downloads.locksPlaylist(playlist.id),
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-playlist-confirm-add-reader"),
            ) { Text("إضافة التلاوات") }
        },
        dismissButton = {
            TextButton(onClick = onChooseAnother, enabled = !model.playlistSaving, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("تغيير القارئ")
            }
        },
    )
}

@Composable
internal fun ListeningAddDialog(
    addition: ListeningPlaylistAddition, model: ListeningViewModel, onDismiss: () -> Unit, onCreate: () -> Unit,
) {
    val state = model.playlists
    val firstTrack = addition.tracks.first()
    val isBatch = addition.suggestedName != null
    val newReaderList = addition.suggestedName?.takeIf { state is ListeningLoad.Ready && model.nameError(it, null) == null }
    val requestedIds = remember(addition.tracks) { addition.tracks.map { it.id }.toSet() }
    AlertDialog(
        onDismissRequest = { if (!model.playlistSaving) onDismiss() },
        title = { Text("إضافة إلى قائمة") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isBatch) Text("${firstTrack.readerName} · ${trackCount(addition.tracks.size)}")
                else {
                    ListeningTrackTitle(firstTrack, MaterialTheme.typography.titleMedium)
                    Text(firstTrack.readerName, style = MaterialTheme.typography.bodySmall)
                }
                if (isBatch) Text(listOfNotNull(firstTrack.readerDetail, firstTrack.sourceName).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (state) {
                    ListeningLoad.Idle, ListeningLoad.Loading -> PlaylistLoading()
                    is ListeningLoad.Error -> ListeningStatus(state.message, model::loadPlaylists)
                    is ListeningLoad.Ready -> if (state.value.isEmpty()) {
                        Text(if (isBatch) "أنشئ قائمة لحفظ تسجيلات القارئ." else "أنشئ قائمة لحفظ هذه التلاوة.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(state.value, key = { it.id }) { playlist ->
                            val alreadyAdded = requestedIds.all { id -> playlist.tracks.any { it.id == id } }
                            val downloading = model.downloads.locksPlaylist(playlist.id)
                            PlaylistRow(
                                playlist, model, enabled = !alreadyAdded && !model.playlistSaving && !downloading,
                                added = alreadyAdded, subtitle = "جارٍ تحديث التنزيل".takeIf { downloading },
                                onClick = { model.addTracks(playlist.id, addition.tracks, onDismiss) },
                            )
                        }
                    }
                }
                if (newReaderList != null) {
                    TextButton(onClick = {
                        model.savePlaylist(newReaderList, null, addition.tracks) { onDismiss() }
                    }, enabled = !model.playlistSaving,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("listening-save-complete-edition")) {
                        Text("حفظ قائمة «$newReaderList»")
                    }
                }
                PlaylistWriteStatus(model)
            }
        },
        confirmButton = {
            TextButton(onClick = onCreate, enabled = state is ListeningLoad.Ready && !model.playlistSaving) { Text("قائمة جديدة") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !model.playlistSaving) { Text("إغلاق") } },
    )
}

@Composable
internal fun ListeningNameDialog(
    existing: ListeningPlaylist?, addition: ListeningPlaylistAddition?, model: ListeningViewModel,
    onDismiss: () -> Unit, onSaved: (String) -> Unit,
) {
    var name by rememberSaveable(existing?.id, addition?.suggestedName) {
        mutableStateOf((existing?.name ?: addition?.suggestedName).orEmpty().take(80))
    }
    val error = model.nameError(name, existing?.id)
    AlertDialog(
        onDismissRequest = { if (!model.playlistSaving) onDismiss() },
        title = { Text(if (existing == null) "قائمة جديدة" else "تغيير اسم القائمة") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { if (it.length <= 80) name = it }, label = { Text("اسم القائمة") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("listening-playlist-name"), enabled = !model.playlistSaving,
                    isError = error != null, supportingText = error?.let { { Text(it) } })
                PlaylistWriteStatus(model)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { model.savePlaylist(name, existing?.id, addition?.tracks.orEmpty(), onSaved) },
                enabled = name.isNotBlank() && name.trim() != existing?.name && error == null && !model.playlistSaving,
                modifier = Modifier.testTag("listening-save-playlist"),
            ) { Text("حفظ") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !model.playlistSaving) { Text("إلغاء") } },
    )
}

@Composable
internal fun ListeningDeleteDialog(playlist: ListeningPlaylist, model: ListeningViewModel, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!model.playlistSaving) onDismiss() },
        title = { Text("حذف القائمة؟") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (model.downloads.inventory[playlist.id].isNullOrEmpty())
                    "ستُحذف قائمة «${playlist.name}» من هذا الجهاز."
                else "ستُحذف قائمة «${playlist.name}» وتنزيلاتها من الجهاز.")
                if (model.playingSavedPlaylistId == playlist.id) {
                    Text("سيتوقف تشغيل هذه القائمة.")
                }
                PlaylistWriteStatus(model)
            }
        },
        confirmButton = {
            TextButton(onClick = { model.deletePlaylist(playlist.id, onDeleted) },
                enabled = !model.playlistSaving && !model.downloads.locksPlaylist(playlist.id)) {
                Text("حذف", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !model.playlistSaving) { Text("إلغاء") } },
    )
}

@Composable
private fun PlaylistLoading() {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("جارٍ فتح القوائم…", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PlaylistWriteStatus(model: ListeningViewModel) {
    if (model.playlistSaving) LinearProgressIndicator(Modifier.fillMaxWidth())
    model.playlistWriteError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun PlaylistRow(
    playlist: ListeningPlaylist, model: ListeningViewModel, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, added: Boolean = false, subtitle: String? = null, quickActions: Boolean = false,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).heightIn(min = 68.dp).listeningFocusOutline(MaterialTheme.shapes.small)
                .clickable(enabled = enabled, onClick = onClick).testTag("listening-playlist-${playlist.id}").padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            ListeningPlaylistArtwork(playlist, model, Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val readers = remember(playlist.tracks) { playlist.readerNames() }
                if (readers.isNotEmpty()) Text(readers, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle ?: if (added) "مضافة بالفعل" else trackCount(playlist.tracks.size), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (added) Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary)
        }
        if (quickActions && playlist.tracks.isNotEmpty()) {
            ListeningOverviewAction(Icons.Outlined.PlayArrow, "تشغيل قائمة ${playlist.name}", caption = null,
                enabled = model.downloads.removingId != playlist.id) { model.playSavedPlaylist(playlist.id) }
            PlaylistDownloadButton(playlist, model, showLabel = false)
        }
    }
}

private fun trackCount(count: Int) = when (count) {
    0 -> "لا توجد تلاوات"
    1 -> "تلاوة واحدة"
    2 -> "تلاوتان"
    in 3..10 -> "${arabic(count)} تلاوات"
    else -> "${arabic(count)} تلاوة"
}
