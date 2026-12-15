package com.bayan.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import com.bayan.studio.ui.listening.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.normalizeQuranWord
import com.bayan.studio.data.presentation

/** Explicit, independent downloads. This screen never downloads simply because it is opened. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineDownloadsScreen(vm: BayanViewModel, repo: QuranRepository, onBack: () -> Unit) {
    var surahId by rememberSaveable { mutableIntStateOf(1) }
    var reciterId by rememberSaveable { mutableStateOf<Int?>(null) }
    var translationId by rememberSaveable { mutableStateOf<Int?>(null) }
    var includeText by rememberSaveable { mutableStateOf(true) }
    var includeTiming by rememberSaveable { mutableStateOf(false) }
    var includeAudio by rememberSaveable { mutableStateOf(false) }
    var includeTranslation by rememberSaveable { mutableStateOf(false) }
    var includeBasmalah by rememberSaveable { mutableStateOf(true) }
    var chooseSurah by rememberSaveable { mutableStateOf(false) }
    var chooseReciter by rememberSaveable { mutableStateOf(false) }
    var chooseTranslation by rememberSaveable { mutableStateOf(false) }
    var validation by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteSurah by rememberSaveable { mutableStateOf<Int?>(null) }
    val surah = repo.surahs.first { it.id == surahId }
    val busy = vm.offlineBusy || vm.offlineDeleting
    val chapterDownloads = vm.offlinePackages.filter { it.surahId != null }.groupBy { checkNotNull(it.surahId) }.toSortedMap()
    val needsReciter = includeTiming || includeAudio
    var adding by rememberSaveable { mutableStateOf(false) }
    var player by rememberSaveable { mutableStateOf(false) }
    val savedState = rememberLazyListState()
    val formState = rememberLazyListState()
    LaunchedEffect(vm) { vm.refreshOfflinePackages() }
    val device = rememberDeviceRecordings(vm)
    val recordings = device.library?.recordings.orEmpty()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val listening = vm.listening
    LaunchedEffect(listening) { listening.loadPlaylists() }
    val playlists = (listening.playlists as? ListeningLoad.Ready)?.value.orEmpty()
    val inventory = listening.downloads.inventory
    val owners = remember(playlists, inventory) {
        playlists.flatMap { list -> inventory[list.id].orEmpty().keys.map { it to list } }
            .groupBy({ it.first }, { it.second })
    }
    val back = { if (adding) adding = false else onBack() }
    BackHandler(adding) { adding = false }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("offline-downloads-screen")) {
        ReferenceHeader(if (adding) "تنزيل جديد" else "التنزيلات دون اتصال", onBack = back)
        if (!adding) {
            PrimaryTabRow(selectedTabIndex = if (player) 1 else 0) {
                Tab(selected = !player, onClick = { player = false }, text = { Text("على الجهاز") })
                Tab(selected = player, onClick = { player = true }, modifier = Modifier.testTag("downloads-player"), text = { Text("قوائم المشغّل") })
            }
        }
        if (player) {
            ListeningDownloadsScreen(vm.listening, vm, onBack)
        } else if (adding) LazyColumn(
            Modifier.fillMaxSize().imePadding().testTag("offline-download-form"), state = formState,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!vm.online) item { Text("يلزم اتصال بالإنترنت لتنزيل بيانات جديدة.", color = Muted) }
            item {
                DownloadChoiceField("السورة", "${surah.name} · ${arabic(surah.ayahCount)} آيات", !busy, "offline-surah") { chooseSurah = true }
            }
            item {
                Column {
                    DownloadCheckbox("نص السورة وبيانات الآيات", null, includeText, !busy, "offline-text") { includeText = it; validation = null }
                    DownloadCheckbox("توقيت التلاوة", "للكلمات أو للآيات حسب القارئ", includeTiming, !busy, "offline-timing") { includeTiming = it; validation = null }
                    DownloadCheckbox("التلاوة الصوتية", null, includeAudio, !busy, "offline-audio") { includeAudio = it; validation = null }
                    DownloadCheckbox("ترجمة الآيات", null, includeTranslation, !busy, "offline-translation") {
                        includeTranslation = it; validation = null
                        if (it && vm.translationResources.isEmpty()) vm.loadTranslationResources()
                    }
                }
            }
            if (surahId !in setOf(1, 9)) item {
                DownloadCheckbox("إرفاق حزم الفاتحة للبسملة", "تُحفظ الفاتحة كسورة مستقلة بنفس الاختيارات.", includeBasmalah, !busy, "offline-basmalah") { includeBasmalah = it; validation = null }
            }
            if (needsReciter) item {
                val reciter = vm.studioReciters.firstOrNull { it.id == reciterId }?.presentation()
                DownloadChoiceField("قارئ التلاوة والتوقيت", reciter?.name ?: "اختيار القارئ", !busy, "offline-reciter", detail = reciter?.detail) {
                    if (vm.studioReciters.isEmpty()) vm.loadReciters()
                    chooseReciter = true
                }
            }
            if (includeTranslation) item {
                val resource = vm.translationResources.firstOrNull { it.id == translationId }
                DownloadChoiceField("الترجمة", resource?.let { "${it.name} · ${it.language}" } ?: "اختيار ترجمة", !busy, "offline-translation-resource") {
                    if (vm.translationResources.isEmpty()) vm.loadTranslationResources()
                    chooseTranslation = true
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (includeAudio && includeTiming.not()) Text("الصوت وحده لا يتضمن مزامنة الكلمات. نزّل التوقيت أيضًا إذا أردت التحرير المتزامن دون اتصال.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    validation?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) }
                    if (vm.offlineBusy) {
                        val progress = vm.offlineProgress
                        Text(vm.offlineStatus ?: "جاري تنزيل البيانات…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        vm.offlineTransfer?.let { meter ->
                            val transfer by meter.progress.collectAsState()
                            DownloadProgressDetails(transfer, progress, vm.offlineSingleBody)
                        }
                        Text("أبقِ التطبيق مفتوحًا حتى يكتمل التنزيل.", style = MaterialTheme.typography.bodySmall, color = Muted)
                        OutlinedButton(onClick = vm::cancelOfflineDownload, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cancel-offline-download")) { Text("إلغاء التنزيل") }
                    } else if (vm.offlineDeleting) {
                        Text("جارٍ حذف التنزيل…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    } else {
                        Button(onClick = {
                            validation = when {
                                !includeText && !includeTiming && !includeAudio && !includeTranslation -> "اختر نوعًا واحدًا على الأقل لتنزيله."
                                needsReciter && reciterId == null -> "اختر قارئ التلاوة والتوقيت أولًا."
                                includeTranslation && translationId == null -> "اختر مورد الترجمة أولًا."
                                else -> null
                            }
                            if (validation == null) vm.downloadOffline(surahId, reciterId ?: 0, includeText, includeTiming, includeAudio, translationId.takeIf { includeTranslation }, includeBasmalah && surahId !in setOf(1, 9))
                        }, enabled = vm.online, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("start-offline-download"), shape = MaterialTheme.shapes.small) {
                            Icon(Icons.Outlined.FileDownload, null); Spacer(Modifier.width(8.dp)); Text("تنزيل المحدد")
                        }
                        vm.offlineStatus?.let { Text(it, color = Green, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        if (vm.offlineProgress == 1f && vm.offlineError == null) TextButton(onClick = { adding = false },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("show-offline-downloads")) { Text("عرض التنزيلات") }
                    }
                    vm.offlineError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) }
                }
            }
        } else LazyColumn(
            Modifier.fillMaxSize().testTag("offline-downloads-list"), state = savedState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (device.failed || device.library == null || recordings.isNotEmpty()) item("recordings") {
                DeviceRecordingsSection(vm, allowStudio = true, state = device)
            }
            val previewCount = 3
            val visible = if (expanded) recordings else recordings.take(previewCount)
            items(visible, key = { "recording-${it.track.id}" }) { recording ->
                val track = recording.track
                val owner = owners[track.id]?.singleOrNull()
                val source = if (owners.containsKey(track.id)) DeviceRecordingOrigin.PLAYER.label
                    else device.library?.origins?.get(track.id)?.label
                val action by remember(listening, track.id) {
                    derivedStateOf { listening.playback.takeIf { it.track?.id == track.id }?.action() }
                }
                val size = storedDownloadSize(recording.bytes).replace(' ', '\u00a0')
                var confirm by rememberSaveable { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag("offline-recording-${track.id}"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable {
                        if (action != null) listening.playPause() else listening.playDownloadedTrack(track)
                    }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(action?.first ?: Icons.Outlined.PlayArrow, action?.second ?: "استماع", tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            ListeningTrackTitle(track, MaterialTheme.typography.titleSmall)
                            Text(listOfNotNull(track.readerName, source, size).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                    if (owner != null) {
                        DeleteDownloadButton(track.displayTitle(), !listening.downloadsBusy,
                            "offline-delete-recording-${track.id}") { confirm = true }
                        if (confirm) ListeningRemoveDownloadDialog(owner, listening, track) { confirm = false }
                    } else if (owners[track.id].orEmpty().size > 1) {
                        TextButton(onClick = { player = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("إدارة") }
                    }
                }
            }
            if (recordings.size > previewCount) item("show-recordings") {
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (expanded) "عرض أقل" else "عرض كل التسجيلات (${arabic(recordings.size)})")
                }
            }
            item("summary") {
                if (recordings.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Line)
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        DownloadSectionTitle("حزم السور")
                        if (chapterDownloads.isNotEmpty()) Text(storedDownloadSize(vm.offlinePackages.sumOf { it.bytes }),
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Button(onClick = { adding = true; vm.clearOfflineResult(); validation = null }, enabled = !vm.offlineDeleting,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("new-offline-download"),
                        shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(12.dp)) {
                        Text(if (vm.offlineBusy) "عرض التقدّم" else "تنزيل جديد")
                    }
                }
                if (!vm.online) Text("أنت دون اتصال. يمكنك إدارة التنزيلات المحفوظة.", color = Muted, style = MaterialTheme.typography.bodySmall)
                val status = if (vm.offlineDeleting) "جارٍ الحذف…" else vm.offlineStatus
                status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Green, style = MaterialTheme.typography.bodySmall) }
                vm.offlineError?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.error) }
            }
            if (recordings.isEmpty() && device.library != null && !device.failed && chapterDownloads.isEmpty()) item {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("لا توجد ملفات محمّلة بعد", style = MaterialTheme.typography.titleMedium)
                    Text("اختر «تنزيل جديد» لحفظ نص سورة أو تلاوتها أو توقيتها أو ترجمتها من Quran.com.",
                        style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
            }
            chapterDownloads.forEach { (chapterId, packages) ->
                val chapterName = repo.surahs.first { it.id == chapterId }.name
                item(key = "chapter-$chapterId") {
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(chapterName, style = MaterialTheme.typography.titleMedium)
                            if (packages.size > 1) Text(storedDownloadSize(packages.sumOf { it.bytes }), color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (packages.size > 1) DeleteDownloadButton(chapterName, !busy,
                            "offline-chapter-delete-$chapterId", "حذف التنزيلات") { deleteSurah = chapterId }
                    }
                }
                items(packages, key = { it.id }) { item ->
                    Column(Modifier.padding(start = 12.dp)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.label.substringAfter(" · "), style = MaterialTheme.typography.titleSmall)
                                Text(storedDownloadSize(item.bytes), color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            DeleteDownloadButton(item.label, !busy, "offline-package-delete-${item.id}") { deleteId = item.id }
                        }
                    }
                }
            }
        }
    }
    if (chooseSurah) SurahChooser(repo.surahs, onDismiss = { chooseSurah = false }, onSelect = { surahId = it.id; chooseSurah = false; validation = null })
    if (chooseReciter) DownloadPicker(
        title = "قارئ التلاوة والتوقيت", selectedId = reciterId,
        options = vm.studioReciters.map { source -> source.presentation().let {
            DownloadOption(it.id, it.name, it.detail, !source.repeatsWords, it.searchText)
        } },
        loading = vm.recitersLoading, error = vm.recitersError, onRetry = vm::loadReciters,
        onSelect = { reciterId = it; validation = null; chooseReciter = false }, onDismiss = { chooseReciter = false },
    )
    if (chooseTranslation) LanguageTranslationPicker(
        resources=vm.translationResources, selectedId = translationId,
        loading = vm.translationsLoading, error = vm.translationError.takeIf { vm.translationResources.isEmpty() }, onRetry = vm::loadTranslationResources,
        onSelect = { translationId = it; validation = null; chooseTranslation = false }, onDismiss = { chooseTranslation = false },
    )
    val target = deleteSurah?.let(chapterDownloads::get).orEmpty().ifEmpty { vm.offlinePackages.filter { it.id == deleteId } }
    if (target.isNotEmpty()) {
        val group = deleteSurah != null
        val name = deleteSurah?.let { chapter -> repo.surahs.first { it.id == chapter }.name } ?: target.first().label
        val dismiss = { deleteId = null; deleteSurah = null }
        val size = storedDownloadSize(target.sumOf { it.bytes })
        val scope = if (group) "ستُحذف كل تنزيلات الاستوديو لسورة «$name» وعددها ${arabic(target.size)}" else "سيُحذف تنزيل «$name»"
        AlertDialog(onDismissRequest = dismiss, title = { Text(if (group) "حذف تنزيلات السورة؟" else "حذف التنزيل؟") },
            text = { Text("$scope من الجهاز ($size). تبقى المشاريع والفيديوهات المصدّرة محفوظة.") },
            confirmButton = { TextButton(onClick = { vm.deleteOfflinePackages(target.map { it.id }); dismiss() }, enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("confirm-delete-offline")) { Text("حذف التنزيل", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("cancel-delete-offline")) { Text("إلغاء") } })
    }
}

@Composable
private fun DownloadSectionTitle(title: String) = Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })

@Composable
private fun DownloadChoiceField(title: String, value: String, enabled: Boolean, tag: String, detail: String? = null, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag), shape = MaterialTheme.shapes.small) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(title, style = MaterialTheme.typography.labelSmall)
            Text(value, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
        }
        Spacer(Modifier.width(8.dp)); Icon(Icons.Outlined.ExpandMore, null)
    }
}

@Composable
private fun DownloadCheckbox(title: String, detail: String?, selected: Boolean, enabled: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(selected, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).testTag(tag).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(selected, onCheckedChange = null, enabled = enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

private data class DownloadOption(val id: Int, val label: String, val detail: String? = null, val enabled: Boolean = true,
    val searchText: String = label)

@Composable
private fun DownloadPicker(title: String, selectedId: Int?, options: List<DownloadOption>, loading: Boolean, error: String?, onRetry: () -> Unit, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(options, query) { options.filter { normalizeQuranWord("${it.searchText} ${it.detail.orEmpty()}").contains(normalizeQuranWord(query), true) } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(.94f).fillMaxHeight(.8f)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text("موارد Quran.com", color = Muted, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(query, { query = it }, label = { Text("البحث بالاسم أو اللغة") }, leadingIcon = { Icon(Icons.Outlined.Search, null) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("offline-picker-search"))
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (options.isEmpty() && !loading) {
                    Text(error ?: "لم تتوفر الموارد. أعد المحاولة مع اتصال بالإنترنت.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onRetry) { Text("إعادة المحاولة") }
                }
                LazyColumn(Modifier.weight(1f).testTag("offline-picker-list")) {
                    items(filtered, key = { it.id }) { option ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).selectable(selectedId == option.id, enabled = option.enabled, role = Role.RadioButton, onClick = { onSelect(option.id) }).testTag("offline-option-${option.id}").padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selectedId == option.id, onClick = null, enabled = option.enabled)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(option.label, style = MaterialTheme.typography.bodyLarge, color = if (option.enabled) Ink else Muted)
                                option.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                            }
                        }
                        HorizontalDivider(color = Line)
                    }
                    if (options.isNotEmpty() && filtered.isEmpty()) item { Text("لا توجد نتائج لهذا البحث.", Modifier.padding(vertical = 24.dp), color = Muted) }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text("إغلاق") }
            }
        }
    }
}
