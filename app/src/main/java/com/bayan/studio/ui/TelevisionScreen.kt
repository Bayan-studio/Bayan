package com.bayan.studio.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.BrightnessHigh
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.QuranStructure
import com.bayan.studio.ui.listening.DeviceRecordingsSection
import com.bayan.studio.ui.listening.downloadsBusy
import com.bayan.studio.ui.listening.ListeningLoad
import com.bayan.studio.ui.listening.ListeningReciterAvatar
import com.bayan.studio.data.TelevisionQueue
import com.bayan.studio.data.TelevisionSessionState
import com.bayan.studio.data.DownloadedTelevisionCycle
import com.bayan.studio.data.TelevisionCycleStatus
import com.bayan.studio.data.TelevisionCycleNameLimit
import com.bayan.studio.data.TelevisionLibraryState
import com.bayan.studio.data.presentation
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException

@Composable
fun TelevisionSetupScreen(vm: BayanViewModel, repo: QuranRepository,
    onStart: (TelevisionQueue, String) -> Unit, onBack: () -> Unit, onDownload: ((TelevisionQueue, String) -> Unit)? = null) {
    var name by rememberSaveable { mutableStateOf("") }
    val defaults = vm.defaultSettings.effective()
    var reciterId by rememberSaveable { mutableStateOf(defaults.reciterId) }
    var edition by rememberSaveable { mutableStateOf(defaults.studioReciter) }
    var first by rememberSaveable { mutableIntStateOf(1) }
    var last by rememberSaveable { mutableIntStateOf(114) }
    var reverse by rememberSaveable { mutableStateOf(false) }
    var repeat by rememberSaveable { mutableStateOf(true) }
    var choosing by rememberSaveable { mutableIntStateOf(0) }
    val ranges = remember(first, last) {
        buildMap {
            for (chapter in first..last) put(chapter, 1..QuranStructure.ayahCount(chapter))
            if (1 !in this && (first..last).any { it != 9 }) put(1, 1..1)
        }
    }
    var verifyAgain by remember { mutableIntStateOf(0) }
    var checking by remember(reciterId, edition, ranges, verifyAgain) { mutableStateOf(reciterId != null || edition != null) }
    var editionError by remember(reciterId, edition, ranges, verifyAgain) { mutableStateOf<String?>(null) }
    var recordedChapters by remember(reciterId, edition, ranges, verifyAgain) { mutableStateOf<List<Int>?>(null) }
    LaunchedEffect(reciterId, edition, first, last, vm.studioReciters, verifyAgain) {
        if (reciterId == null && edition == null) return@LaunchedEffect
        checking = true
        editionError = null
        try {
            recordedChapters = vm.televisionRecordingChapters(reciterId, edition, first, last)
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { editionError = error.localizedMessage ?: "تعذّر التحقق من تلاوة النطاق." }
        finally { checking = false }
    }
    val defaultsError = editionError ?: vm.televisionDefaultsError().takeIf { recordedChapters == null }
    val library = vm.televisionLibraryState
    val readyToCreate = (edition != null || reciterId != null && !vm.recitersLoading) && !checking && !library.busy && defaultsError == null
    fun queue() = TelevisionQueue(reciterId ?: 0, first, last, reverse, repeat, studioReciter = edition,
        recordedChapters = recordedChapters)
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Cream).safeDrawingPadding().testTag("television-setup")) {
        ReferenceHeader("دورة تلاوة جديدة", onBack = onBack)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
            .padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            OutlinedTextField(
                value = name, onValueChange = { if (it.length <= TelevisionCycleNameLimit) name = it },
                label = { Text("اسم الدورة (اختياري)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("television-cycle-name"),
            )
            StudioProjectReciterButton(vm, reciterId, edition, ranges, title = "قارئ التلفاز", requireWordTiming = false) { id, source ->
                reciterId = id
                edition = source
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("نطاق السور كاملة", style = MaterialTheme.typography.titleMedium)
                TelevisionChapterChoice("بداية النطاق", first, repo, "television-start-chapter") { choosing = 1 }
                TelevisionChapterChoice("نهاية النطاق", last, repo, "television-end-chapter") { choosing = 2 }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("ترتيب التشغيل", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(!reverse, { reverse = false }, { Text("تصاعدي") },
                        modifier = Modifier.heightIn(min = 48.dp).weight(1f).testTag("television-forward"))
                    FilterChip(reverse, { reverse = true }, { Text("تنازلي") },
                        modifier = Modifier.heightIn(min = 48.dp).weight(1f).testTag("television-reverse"))
                }
                val from = repo.surahs.first { it.id == if (reverse) last else first }.name
                val to = repo.surahs.first { it.id == if (reverse) first else last }.name
                Text("من $from إلى $to · ${arabic(last - first + 1)} سورة", style = MaterialTheme.typography.bodySmall,
                    color = Muted, modifier = Modifier.testTag("television-range-summary"))
                recordedChapters?.takeIf { it.size < last - first + 1 }?.let { available ->
                    Text("سيُشغّل التلفاز السور المتاحة فقط: ${arabic(available.size)} من ${arabic(last - first + 1)}.",
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("television-published-coverage"))
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("تكرار النطاق كاملًا", style = MaterialTheme.typography.bodyLarge)
                        Text("بعد آخر سورة يعود إلى بداية الترتيب المختار.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Switch(repeat, { repeat = it }, modifier = Modifier.testTag("television-repeat")
                        .semantics { contentDescription = "تكرار نطاق السور كاملًا" })
                }
            }
            if (library.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(library.status ?: "حفظ الدورة…", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (checking) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("التحقق من السور المتاحة لهذا الإصدار…", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { onStart(queue(), name) },
                enabled = readyToCreate,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("start-television")) {
                Icon(Icons.Outlined.PlayArrow, null)
                Spacer(Modifier.width(8.dp))
                Text(if (reciterId == null && edition == null) "اختر القارئ لبدء التلفاز" else "حفظ وتشغيل")
            }
            (defaultsError ?: library.error)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (editionError != null) TextButton(onClick = { verifyAgain++ }) { Text("إعادة التحقق من القارئ") }
            if (onDownload != null) {
                OutlinedButton(onClick = { onDownload(queue(), name) },
                    enabled = readyToCreate && !vm.listening.downloadsBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("download-television-cycle")) {
                    Text("حفظ وتنزيل الدورة")
                }
                Text(if (recordedChapters == null) "تُحفظ تلاوة الإصدار المختار وتوقيتها مع الدورة للاستماع دون اتصال."
                    else "يُحفظ صوت السور المتاحة في قائمة تنزيل على الجهاز.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
    if (choosing != 0) SurahChooser(repo.surahs, onDismiss = { choosing = 0 }, onSelect = {
        if (choosing == 1) { first = it.id; if (last < first) last = first }
        else { last = it.id; if (first > last) first = last }
        choosing = 0
    })
}

@Composable
fun TelevisionLibraryScreen(vm: BayanViewModel, repo: QuranRepository, state: TelevisionLibraryState,
    onCreate: () -> Unit, onOpenCycle: (DownloadedTelevisionCycle) -> Unit, onResume: (String) -> Unit,
    onCancel: () -> Unit, onRemove: (String) -> Unit, onRemoveDownload: (String, Int?) -> Unit, onBack: () -> Unit) {
    var removingId by rememberSaveable { mutableStateOf<String?>(null) }
    var removeConfiguration by rememberSaveable { mutableStateOf(false) }
    var removeChapter by rememberSaveable { mutableStateOf<Int?>(null) }
    var showChapters by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingPlaylist by rememberSaveable { mutableStateOf(false) }
    val playlists = (vm.listening.playlists as? ListeningLoad.Ready)?.value.orEmpty().filter { it.tracks.isNotEmpty() }
    LaunchedEffect(vm) { vm.listening.loadPlaylists() }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(Cream).safeDrawingPadding().testTag("television-library")) {
        ReferenceHeader("تلفاز القرآن", onBack = onBack)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            item {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.shapes.medium)
                    .padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("دورات التلاوة", style = MaterialTheme.typography.titleLarge)
                    Text("اختر نطاقًا من السور واحفظه للعودة إليه. يمكنك تنزيل الدورة للاستماع دون اتصال.", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Button(onClick = onCreate, enabled = !state.busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("create-television-cycle")) {
                        Text("إنشاء دورة جديدة")
                    }
                    if (playlists.isNotEmpty()) OutlinedButton(onClick = { choosingPlaylist = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("television-choose-playlist")) {
                        Text("تشغيل قائمة في التلفاز")
                    }
                }
            }
            if (state.busy) item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(state.status ?: "تنزيل دورة التلاوة…", style = MaterialTheme.typography.titleMedium)
                    val meter = vm.televisionLibrary?.transfer
                    if (state.downloadingId != null && meter != null) {
                        val progress by meter.progress.collectAsState()
                        DownloadProgressDetails(progress, state.progress)
                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (state.downloadingId != null) {
                        Text("أبقِ التطبيق مفتوحًا حتى يكتمل التنزيل.", style = MaterialTheme.typography.bodySmall, color = Muted)
                        TextButton(onClick = onCancel,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("cancel-television-download")) { Text("إيقاف التنزيل مؤقتًا") }
                    }
                }
            }
            if (!state.busy && state.status != null) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.status, style = MaterialTheme.typography.bodyMedium)
                    if (state.progress == 1f) vm.televisionLibrary?.transfer?.let { meter ->
                        val progress by meter.progress.collectAsState()
                        if (progress.downloadedBytes > 0) DownloadProgressDetails(progress)
                    }
                }
            }
            state.error?.let { error -> item { Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) } }
            item { DeviceRecordingsSection(vm) }
            item { Text("الدورات المحفوظة", style = MaterialTheme.typography.titleMedium) }
            if (state.cycles.isEmpty()) item {
                Text("لا توجد دورات محفوظة.", style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            items(state.cycles, key = { it.id }) { cycle ->
                var menu by remember { mutableStateOf(false) }
                val queue = cycle.configuration
                val recorded = queue.recordedChapters
                val recordedDownloads = vm.listening.downloads.inventory[cycle.id].orEmpty()
                val downloaded = recorded?.count { chapter -> recordedDownloads.keys.any {
                    it.chapterId == chapter.toString() && it.readerId == (queue.studioReciter?.editionId ?: queue.reciterId.toString()) &&
                        it.sourceId == (queue.studioReciter?.sourceId ?: "quran.com") && it.ayahs == null
                } } ?: 0
                val downloading = vm.listening.downloads.progress?.takeIf { it.playlistId == cycle.id }
                val firstName = repo.surahs.first { it.id == queue.firstChapter }.name
                val lastId = if (queue.reverse) queue.startChapter else queue.endChapter
                val lastName = repo.surahs.first { it.id == lastId }.name
                val rangeName = if (queue.startChapter == queue.endChapter) firstName else "$firstName إلى $lastName"
                val playing = vm.televisionActive && vm.televisionState.downloadedCycleId == cycle.id
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().testTag("television-cycle-${cycle.id}")) {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(cycle.name.ifBlank { rangeName }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Box {
                                IconButton(onClick = { menu = true }, enabled = !state.busy,
                                    modifier = Modifier.size(48.dp).testTag("television-cycle-menu-${cycle.id}")) {
                                    Icon(Icons.Outlined.MoreVert, "خيارات دورة ${cycle.name.ifBlank { rangeName }}")
                                }
                                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                    if (cycle.completedPages > 0) DropdownMenuItem(text = { Text("السور المنزّلة") },
                                        onClick = { menu = false; showChapters = cycle.id })
                                    if (cycle.bytes > 0L || cycle.status != TelevisionCycleStatus.Saved) {
                                        RemoveDownloadMenuItem(enabled = !playing) {
                                            menu = false; removeConfiguration = false; removingId = cycle.id
                                        }
                                    }
                                    DropdownMenuItem(text = { Text("حذف الدورة") }, enabled = !playing, onClick = {
                                        menu = false; removeConfiguration = true; removingId = cycle.id
                                    })
                                }
                            }
                        }
                        if (cycle.name.isNotBlank()) Text(rangeName, style = MaterialTheme.typography.bodySmall, color = Muted)
                        val sourceReciter = vm.studioReciters.firstOrNull { queue.studioReciter == null && it.id == queue.reciterId }?.presentation()
                        val reciter = queue.studioReciter?.name ?: sourceReciter?.name ?: cycle.reciterName.ifBlank { "القارئ ${arabic(queue.reciterId)}" }
                        Text(reciter, style = MaterialTheme.typography.bodyMedium)
                        (queue.studioReciter?.sourceId ?: sourceReciter?.detail)?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                        Text("${if (queue.reverse) "ترتيب تنازلي" else "ترتيب تصاعدي"} · ${if (queue.repeat) "تكرار الدورة" else "مرة واحدة"}",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (cycle.pages.isNotEmpty()) Text(
                            "${arabic(cycle.completedPages)} من ${arabic(cycle.pages.size)} مقطع صفحة · \u2066${televisionDownloadSize(cycle.bytes)}\u2069",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (recorded != null) {
                            Text("السور المنزّلة: ${arabic(downloaded)} من ${arabic(recorded.size)}",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            if (downloading != null) {
                                val progress by downloading.transfer.progress.collectAsState()
                                DownloadProgressDetails(progress)
                                TextButton(onClick = vm.listening.downloads::pause) { Text("إيقاف التنزيل مؤقتًا") }
                            }
                            vm.listening.downloads.errors[cycle.id]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        } else if (cycle.ready) Text("مكتملة · متاحة دون اتصال", style = MaterialTheme.typography.bodySmall, color = Green)
                        else Text(when (cycle.status) {
                            TelevisionCycleStatus.Saved -> "محفوظة · غير منزّلة"
                            TelevisionCycleStatus.Planning -> "تجهيز قائمة الصفحات"
                            TelevisionCycleStatus.Downloading -> "التنزيل قيد التنفيذ"
                            TelevisionCycleStatus.Paused -> "تنزيل غير مكتمل · يمكن استكماله"
                            TelevisionCycleStatus.Failed -> cycle.error ?: "تعذّر إكمال التنزيل"
                            TelevisionCycleStatus.Ready -> "بعض الملفات غير متاحة؛ استكمل التنزيل"
                        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { onOpenCycle(cycle) }, enabled = !state.busy,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("open-television-cycle-${cycle.id}")) { Text("تشغيل") }
                            if (!cycle.ready && (recorded == null || downloaded < recorded.size)) OutlinedButton(
                                onClick = { if (recorded == null) onResume(cycle.id) else vm.downloadRecordingCycle(cycle) },
                                enabled = !state.busy && (recorded == null || !vm.listening.downloadsBusy),
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                Text(if (cycle.status == TelevisionCycleStatus.Saved) "تنزيل" else "استكمال")
                            }
                        }
                        if (playing) Text("أوقف الدورة قبل حذف تنزيلها.",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
        }
    }
    val selected = state.cycles.firstOrNull { it.id == removingId }
    if (choosingPlaylist) AlertDialog(onDismissRequest = { choosingPlaylist = false }, title = { Text("اختيار قائمة تشغيل") }, text = {
        LazyColumn {
            items(playlists, key = { it.id }) { playlist ->
                Surface(onClick = { choosingPlaylist = false; vm.startTelevisionPlaylist(playlist.name, playlist.tracks) },
                    modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.heightIn(min = 60.dp).padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ListeningReciterAvatar(vm.listening.portraitFor(playlist.tracks.first()), Modifier.size(44.dp))
                        Column(Modifier.weight(1f)) {
                            Text(playlist.name, style = MaterialTheme.typography.titleMedium)
                            Text("${arabic(playlist.tracks.size)} تلاوة", style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(Icons.Outlined.PlayArrow, null)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { choosingPlaylist = false }) { Text("إغلاق") } })
    val listed = state.cycles.firstOrNull { it.id == showChapters }
    if (selected == null && listed != null) {
        val chapters = listed.pages.filter { it.downloaded }.groupBy { it.surahId }
        val playing = vm.televisionActive && vm.televisionState.downloadedCycleId == listed.id
        AlertDialog(onDismissRequest = { showChapters = null }, title = { Text("السور المنزّلة") }, text = {
            if (chapters.isEmpty()) Text("لا توجد سور منزّلة في هذه الدورة.")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(chapters.entries.toList(), key = { it.key }) { (chapter, pages) ->
                    val name = repo.surahs.first { it.id == chapter }.name
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleSmall)
                            Text(televisionDownloadSize(pages.sumOf { it.bytes }), style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        DeleteDownloadButton(name, !state.busy && !playing, "television-chapter-delete-$chapter") {
                            removeConfiguration = false; removeChapter = chapter; removingId = listed.id
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { showChapters = null }, Modifier.heightIn(min = 48.dp)) { Text("إغلاق") } })
    }
    selected?.let { cycle ->
        val chapterName = removeChapter?.let { chapter -> repo.surahs.first { it.id == chapter }.name }
        val dismiss = { removingId = null; removeChapter = null }
        val playing = vm.televisionActive && vm.televisionState.downloadedCycleId == cycle.id
        AlertDialog(onDismissRequest = dismiss, title = { Text(when {
            removeConfiguration -> "حذف دورة التلاوة؟"
            chapterName != null -> "حذف تنزيل السورة؟"
            else -> "حذف تنزيل الدورة؟"
        }) }, text = { Text(when {
            removeConfiguration && cycle.bytes > 0 -> "ستُحذف الدورة وملفاتها من الجهاز."
            removeConfiguration -> "ستُحذف الدورة من قائمتك المحفوظة."
            chapterName != null -> "سيُحذف تنزيل «$chapterName» من هذه الدورة. وتبقى الدورة محفوظة."
            else -> "ستُحذف ملفات الدورة من الجهاز. وتبقى الدورة محفوظة."
        }) }, confirmButton = {
            TextButton(onClick = {
                if (removeConfiguration) onRemove(cycle.id) else onRemoveDownload(cycle.id, removeChapter)
                dismiss()
            }, enabled = !state.busy && !playing, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (removeConfiguration) "حذف الدورة" else "حذف التنزيل", color = MaterialTheme.colorScheme.error)
            }
        }, dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("إلغاء") } })
    }
}

private fun televisionDownloadSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
}

@Composable
private fun TelevisionChapterChoice(label: String, chapter: Int, repo: QuranRepository, tag: String, onClick: () -> Unit) {
    val surah = repo.surahs.first { it.id == chapter }
    OutlinedButton(onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(label, style = MaterialTheme.typography.labelSmall)
            Text("${arabic(chapter)} · ${surah.name}", style = MaterialTheme.typography.bodyLarge)
        }
        Icon(Icons.Outlined.ExpandMore, null)
    }
}

@Composable
internal fun TelevisionWindowEffect(enabled: Boolean, portrait: Boolean, keepScreenOn: Boolean) {
    if (!enabled) return
    val view = LocalView.current
    val activity = view.context as? Activity ?: return
    val window = activity.window
    val screenFlag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
    DisposableEffect(view, activity) {
        val previousOrientation = activity.requestedOrientation
        val wasScreenKeptOn = (window.attributes.flags and screenFlag) != 0
        val insets = WindowCompat.getInsetsController(window, view)
        val previousBehavior = insets.systemBarsBehavior
        insets.apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (activity.requestedOrientation != previousOrientation) activity.requestedOrientation = previousOrientation
            insets.systemBarsBehavior = previousBehavior
            insets.show(WindowInsetsCompat.Type.systemBars())
            if (wasScreenKeptOn) window.addFlags(screenFlag) else window.clearFlags(screenFlag)
        }
    }
    SideEffect {
        val orientation = if (portrait) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (activity.requestedOrientation != orientation) activity.requestedOrientation = orientation
        val screenKeptOn = (window.attributes.flags and screenFlag) != 0
        if (screenKeptOn != keepScreenOn) {
            if (keepScreenOn) window.addFlags(screenFlag) else window.clearFlags(screenFlag)
        }
    }
}

/** Shares the studio renderer and player; entering/leaving this surface never owns their lifecycle. */
@Composable
fun TelevisionScreen(state: TelevisionSessionState, onEye: () -> Unit, onRetry: () -> Unit,
    onStop: () -> Unit, portrait: Boolean, keepScreenOn: Boolean, onRotate: () -> Unit,
    onToggleKeepScreenOn: () -> Unit, playing: Boolean, onTogglePlayback: () -> Unit, preview: @Composable (Modifier) -> Unit,
    queueLabel: String? = null, onPrevious: (() -> Unit)? = null, onNext: (() -> Unit)? = null, audioReady: Boolean = false) {
    var controlsVisible by rememberSaveable { mutableStateOf(false) }
    var controlInteraction by rememberSaveable { mutableIntStateOf(0) }
    var remote by remember { mutableStateOf(false) }
    val screenFocus = remember { FocusRequester() }
    val transportFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { screenFocus.requestFocus() }
    LaunchedEffect(controlsVisible, remote) { if (controlsVisible && remote) transportFocus.requestFocus() }
    fun revealControls() {
        controlsVisible = true
        controlInteraction++
    }
    BackHandler(onBack = onEye)
    LaunchedEffect(playing, state.currentProject != null) {
        if (!playing && state.currentProject != null && !state.finished) controlsVisible = true
    }
    LaunchedEffect(controlInteraction, playing) {
        if (controlsVisible && playing && !remote) {
            delay(6000)
            controlsVisible = false
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val canToggle = state.active && !state.finished && state.error == null &&
        (audioReady || state.currentProject != null || state.preparing || state.pausedByUser)
    val canPause = !state.pausedByUser && (playing || state.preparing)
    val toggle = { onTogglePlayback(); revealControls() }
    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.key in setOf(Key.DirectionUp, Key.DirectionDown,
                Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter)) {
            remote = true
            if (!controlsVisible) { revealControls(); true } else false
        } else false
    }.focusRequester(screenFocus).focusable()) {
        preview(Modifier.fillMaxSize())
        // Receive screen gestures above native video surfaces. The visible control buttons remain above this layer.
        Box(Modifier.matchParentSize().testTag("television-fullscreen")
            .combinedClickable(interactionSource = interaction, indication = null, onClickLabel = "إظهار أدوات التلفاز",
                onDoubleClick = if (canToggle) toggle else null, onClick = ::revealControls))
        if (state.preparing || state.pausedByUser && state.currentProject == null || state.error != null || state.finished) {
            Surface(Modifier.align(Alignment.Center).safeDrawingPadding().padding(24.dp).widthIn(max = 520.dp),
                color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when {
                        state.pausedByUser && !state.preparing && state.error == null && state.currentProject == null -> {
                            Text("توقف تجهيز التلاوة مؤقتًا", style = MaterialTheme.typography.titleMedium)
                            Button(onClick = toggle, modifier = Modifier.heightIn(min = 48.dp)) { Text("استكمال التلاوة") }
                        }
                        state.preparing -> {
                            CircularProgressIndicator()
                            Text(state.status ?: "تجهيز السورة والتلاوة…", style = MaterialTheme.typography.titleMedium)
                            Text("السورة ${arabic(state.chapterId ?: state.configuration?.firstChapter ?: 1)} · ${state.configuration?.studioReciter?.sourceId ?: "Quran.com"}",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        state.error != null -> {
                            Text("تعذّر متابعة التلفاز", style = MaterialTheme.typography.titleMedium)
                            Text(state.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("television-error"))
                            Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("إعادة المحاولة") }
                        }
                        else -> {
                            Text("اكتمل نطاق التشغيل", style = MaterialTheme.typography.titleMedium)
                            Button(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("تشغيل النطاق مجددًا") }
                        }
                    }
                    TextButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) { Text("إيقاف التلفاز") }
                }
            }
        } else if (state.waitingForNext) {
            Surface(
                Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp),
                color = Color.Black.copy(alpha = .82f), contentColor = Color.White, shape = MaterialTheme.shapes.medium,
            ) {
                Text("تجهيز التلاوة التالية…", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (controlsVisible) {
            queueLabel?.let { Text(it, Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(16.dp),
                color = Color.White, style = MaterialTheme.typography.labelLarge) }
            Row(
                Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(16.dp)
                    .background(Color.Black.copy(alpha = .82f), MaterialTheme.shapes.medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onPrevious != null) IconButton(onClick = onPrevious, modifier = Modifier.testTag("television-playlist-previous")) {
                    Icon(Icons.Outlined.SkipPrevious, "التلاوة السابقة", tint = Color.White)
                }
                IconButton(onClick = toggle,
                    enabled = canToggle,
                    modifier = Modifier.focusRequester(transportFocus).testTag("television-play-pause")) {
                    Icon(if (canPause) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        if (canPause) "إيقاف التلاوة مؤقتًا" else "استكمال التلاوة", tint = Color.White)
                }
                if (onNext != null) IconButton(onClick = onNext, modifier = Modifier.testTag("television-playlist-next")) {
                    Icon(Icons.Outlined.SkipNext, "التلاوة التالية", tint = Color.White)
                }
                IconButton(onClick = onEye, enabled = state.currentProject != null, modifier = Modifier.testTag("television-eye")) {
                    Icon(Icons.Outlined.Visibility, "العودة إلى أدوات الاستوديو مع استمرار التلاوة",
                        tint = Color.White.copy(alpha = if (state.currentProject == null) .38f else 1f))
                }
                IconButton(onClick = { onRotate(); revealControls() }, modifier = Modifier.testTag("television-rotate")) {
                    Icon(Icons.Outlined.ScreenRotation, if (portrait) "تبديل إلى الوضع الأفقي" else "تبديل إلى الوضع العمودي", tint = Color.White)
                }
                IconButton(
                    onClick = { onToggleKeepScreenOn(); revealControls() },
                    modifier = Modifier.testTag("television-keep-screen-on").semantics {
                        stateDescription = if (keepScreenOn) "الشاشة تبقى مضاءة" else "يُسمح بانطفاء الشاشة"
                    },
                ) {
                    Icon(
                        if (keepScreenOn) Icons.Outlined.BrightnessHigh else Icons.Outlined.Bedtime,
                        if (keepScreenOn) "السماح بانطفاء الشاشة" else "إبقاء الشاشة مضاءة",
                        tint = Color.White,
                    )
                }
                IconButton(onClick = onStop, modifier = Modifier.testTag("television-stop")) {
                    Icon(Icons.Outlined.Close, "إيقاف التلفاز", tint = Color.White)
                }
            }
        }
    }
}
