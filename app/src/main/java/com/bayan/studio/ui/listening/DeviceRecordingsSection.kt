package com.bayan.studio.ui.listening

import com.bayan.studio.ui.storedDownloadSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bayan.studio.data.DeviceRecordingChanges
import com.bayan.studio.data.QuranPageAudioRepository
import com.bayan.studio.data.QuranStructure
import com.bayan.studio.data.StudioDefaults
import com.bayan.studio.data.StudioProject
import com.bayan.studio.data.StudioReciter
import com.bayan.studio.ui.BayanViewModel
import com.bayan.studio.ui.arabic
import kotlinx.coroutines.CancellationException

internal fun ListeningTrack.withDownloadedReader(reader: ListeningReader?): ListeningTrack {
    if (id.chapterId.chapterOrdinal() == null || reader == null || reader.sourceId != id.sourceId || reader.id != id.readerId || reader.name.isBlank()) return this
    return copy(readerName = reader.name, readerDetail = reader.detail, sourceName = reader.sourceName,
        portraitUrl = reader.portraitUrl ?: portraitUrl, personKey = reader.personKey)
}

internal fun downloadedRecordingCount(count: Int): String = when {
    count == 1 -> "تسجيل واحد"
    count == 2 -> "تسجيلان"
    count % 100 in 3..10 -> "${arabic(count)} تسجيلات"
    else -> "${arabic(count)} تسجيلًا"
}

internal fun ListeningTrack.studioDraft(defaults: StudioDefaults): StudioProject? {
    val chapter = id.chapterId.chapterOrdinal() ?: return null
    val interval = id.ayahs ?: ListeningAyahRange(1, QuranStructure.ayahCount(chapter))
    if (interval.last > QuranStructure.ayahCount(chapter)) return null
    val native = id.readerId.toIntOrNull()?.takeIf { id.sourceId == "quran.com" && it > 0 }
    if (id.sourceId == "quran.com" && native == null) return null
    val external = if (native == null) {
        StudioReciter(id.sourceId, id.readerId, readerName).takeIf { it.isValid() } ?: return null
    } else null
    val initial = StudioProject(title = displayTitle().take(80), surahId = chapter, startAyah = interval.first, endAyah = interval.last)
    return defaults.effective().applyTo(initial).copy(reciterId = native ?: initial.reciterId,
        studioReciter = external, reciterDisplayName = readerName, requireWordTiming = true)
}

internal data class DeviceRecordingState(
    val library: DeviceRecordingLibrary?,
    val failed: Boolean,
    val retry: () -> Unit,
)

@Composable
internal fun rememberDeviceRecordings(studio: BayanViewModel): DeviceRecordingState {
    val context = LocalContext.current.applicationContext
    val listening = studio.listening
    val pages = remember(context) { QuranPageAudioRepository(context) }
    val revision by DeviceRecordingChanges.revision.collectAsState()
    val projects = studio.projects
    val cycles = studio.televisionLibraryState.cycles
    val surahs = studio.repository?.surahs.orEmpty()
    var library by remember { mutableStateOf<DeviceRecordingLibrary?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, revision, projects, cycles, surahs, retry) {
        failed = false
        try {
            library = deviceRecordingLibrary(context, projects, cycles, surahs.associate { it.id to it.name }, pages)
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val directory = (listening.catalog as? ListeningLoad.Ready)?.value?.readers.orEmpty()
    val editions = listening.readerEditions
    val native = studio.studioReciters
    val resolved = remember(library, directory, editions, native) {
        val readers = native.map { it.listeningIdentity() } + directory + editions.values.flatMap { (it as? ListeningLoad.Ready)?.value.orEmpty() }
        val byId = readers.associateBy { it.key }
        library?.let { source ->
            DeviceRecordingLibrary(source.lists.map { group ->
                group.copy(items = group.items.map { recording ->
                    val id = recording.track.id
                    recording.copy(track = recording.track.withDownloadedReader(byId["${id.sourceId}:${id.readerId}"]))
                })
            })
        }
    }
    return DeviceRecordingState(resolved, failed) { retry++ }
}

@Composable
internal fun DeviceRecordingsSection(
    studio: BayanViewModel,
    modifier: Modifier = Modifier,
    allowStudio: Boolean = false,
    state: DeviceRecordingState = rememberDeviceRecordings(studio),
) {
    val listening = studio.listening
    val library = state.library
    val groups = library?.lists.orEmpty()
    var open by rememberSaveable { mutableStateOf(false) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val browse = { query = ""; selectedKey = null; open = true }
    if (state.failed) {
        TextButton(onClick = state.retry, modifier = modifier.heightIn(min = 48.dp)) {
            Text("تعذّرت قراءة التسجيلات. إعادة المحاولة")
        }
    }
    if (groups.isNotEmpty()) {
        Row(modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("device-recordings")
            .clickable(onClick = browse).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text("ملفات محمّلة بالفعل", style = MaterialTheme.typography.titleMedium)
                Text(downloadedRecordingCount(checkNotNull(library).recordingCount),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("القوائم", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, tint = MaterialTheme.colorScheme.primary)
        }
    } else if (!state.failed) {
        Text(if (library == null) "جارٍ التحقق من الملفات…" else "لا توجد تلاوات محفوظة على هذا الجهاز.",
            modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
    }
    if (!open) return
    LaunchedEffect(Unit) { listening.loadPlaylists() }
    val selected = groups.firstOrNull { it.key == selectedKey }
    var save by remember { mutableStateOf<ListeningPlaylistAddition?>(null) }
    val close = { open = false; selectedKey = null }
    Dialog(onDismissRequest = { if (selected != null) selectedKey = null else close() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 680.dp).fillMaxWidth(.94f).heightIn(max = 700.dp).fillMaxHeight(.86f),
            shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (selected != null) IconButton(onClick = { selectedKey = null }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "العودة إلى القوائم الجاهزة")
                    }
                    Text(selected?.name ?: "ملفات محمّلة بالفعل", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = close) { Icon(Icons.Outlined.Close, "إغلاق") }
                }
                if (selected == null) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("البحث باسم القائمة أو القارئ أو السورة") }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
                    val matches = remember(groups, query) {
                        groups.filter { group -> matchesListeningSearch(group.name + " " + group.origin.label, query) ||
                            group.items.any { matchesListeningSearch(it.track.title + " " + it.track.readerName + " " + it.track.sourceName, query) } }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("device-ready-lists")) {
                        items(matches, key = { it.key }) { group ->
                            ListItem(modifier = Modifier.testTag("device-ready-${group.key}").clickable { selectedKey = group.key },
                                headlineContent = { Text(group.name) }, supportingContent = {
                                    Text(listOfNotNull(group.origin.label, downloadedRecordingCount(group.items.size),
                                        "الجزء المحمّل".takeIf { group.partial }).joinToString(" · "))
                                }, leadingContent = {
                                    val first = group.items.first().track
                                    ListeningReciterAvatar(listening.portraitFor(first), Modifier.size(44.dp), first.readerName.hashCode())
                                })
                            HorizontalDivider()
                        }
                        if (matches.isEmpty()) item { Text("لا توجد قائمة مطابقة.", Modifier.padding(16.dp)) }
                    }
                } else {
                    val tracks = remember(selected) { selected.items.map { it.track } }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { listening.play(tracks); close() }, modifier = Modifier.testTag("device-list-play")) {
                            Icon(Icons.Outlined.PlayArrow, null); Text("استماع")
                        }
                        TextButton(onClick = { close(); studio.startTelevisionPlaylist(selected.name, tracks) },
                            modifier = Modifier.testTag("device-list-tv")) {
                            Icon(Icons.Outlined.Tv, null); Text("تلفاز القرآن")
                        }
                        if (selected.origin != DeviceRecordingOrigin.PLAYER) IconButton(
                            onClick = { save = ListeningPlaylistAddition(tracks, selected.name.take(80)) },
                            enabled = listening.playlists is ListeningLoad.Ready && !listening.playlistSaving,
                        ) { Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, "حفظ كقائمة في المشغّل") }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("device-list-recordings")) {
                        itemsIndexed(selected.items, key = { _, item -> item.track.id.toString() }) { index, item ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { listening.play(tracks, index); close() }.padding(8.dp)) {
                                    ListeningTrackTitle(item.track, MaterialTheme.typography.titleSmall)
                                    Text(listOf(item.track.readerName, item.track.sourceName, storedDownloadSize(item.bytes)).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                if (allowStudio && item.track.id.chapterId.chapterOrdinal() != null) IconButton(onClick = {
                                    item.track.studioDraft(studio.defaultSettings)?.let { draft -> close(); studio.createProject(draft) }
                                }, enabled = !studio.projectOpening, modifier = Modifier.testTag("device-open-studio-$index")) {
                                    Icon(Icons.Outlined.Edit, "استخدام ${item.track.displayTitle()} في الاستوديو")
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
    save?.let { addition ->
        ListeningNameDialog(null, addition, listening, onDismiss = { save = null }) { save = null }
    }
}

