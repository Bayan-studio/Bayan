package com.bayan.studio.ui

import android.view.Gravity
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.ReciterPresentation
import com.bayan.studio.data.ReciterQuery
import com.bayan.studio.data.presentation
import com.bayan.studio.data.StudioReciter
import com.bayan.studio.data.QuranStructure
import com.bayan.studio.data.PUBLISHER_METADATA_AGE_MS
import com.bayan.studio.data.missingStudioWords
import com.bayan.studio.ui.listening.ListeningLoad
import com.bayan.studio.ui.listening.ListeningCatalogCheck
import com.bayan.studio.ui.listening.ListeningReader
import com.bayan.studio.ui.listening.ReaderTiming
import com.bayan.studio.ui.listening.listeningProviders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
fun StudioReciterButton(vm: BayanViewModel, modifier: Modifier = Modifier) {
    val project = vm.editor ?: return
    val ranges = buildMap {
        put(project.surahId, project.startAyah..project.endAyah)
        if (project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1, 9)) put(1, 1..1)
    }
    StudioProjectReciterButton(
        vm, project.reciterId.takeIf { project.studioReciter == null }, project.studioReciter,
        ranges, title = "قارئ الكروما", requireWordTiming = !vm.televisionActive, onSelect = vm::selectStudioReciter,
        modifier = modifier.testTag("studio-reciter-select"),
    )
}

@Composable
internal fun StudioProjectReciterButton(
    vm: BayanViewModel,
    selectedId: Int?,
    selectedEdition: StudioReciter?,
    requiredRanges: Map<Int, IntRange> = emptyMap(),
    title: String = "قارئ المشروع",
    modifier: Modifier = Modifier.testTag("create-reciter-select"),
    requireWordTiming: Boolean = true,
    onSelect: (Int?, StudioReciter?) -> Unit,
) {
    LaunchedEffect(vm) {
        while (true) {
            vm.ensureStudioReciters()
            delay(PUBLISHER_METADATA_AGE_MS - System.currentTimeMillis() % PUBLISHER_METADATA_AGE_MS + 1L)
        }
    }
    var open by rememberSaveable { mutableStateOf(false) }
    val options = remember(vm.studioReciters, requireWordTiming) {
        vm.studioReciters.filter { !requireWordTiming || it.riwayah == "حفص عن عاصم" }.map { it.presentation() }
    }
    val selected = options.firstOrNull { it.id == selectedId }
    val source = listeningProviders.firstOrNull { it.id == selectedEdition?.sourceId }
    OutlinedButton(onClick = { open = true }, modifier = modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
            Text(title, style = MaterialTheme.typography.labelSmall)
            Text(selectedEdition?.name ?: selected?.name ?: if (vm.recitersLoading) "تحميل القرّاء…" else "اختيار القارئ")
            (source?.name ?: selected?.detail)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.Outlined.ExpandMore, null)
    }
    if (open) StudioReciterSourcesDialog(vm, selectedId, selectedEdition, requiredRanges, options, requireWordTiming,
        onSelect = { id, edition -> open = false; onSelect(id, edition) },
        onDismiss = { open = false },
    )
}

@Composable
private fun StudioReciterSourcesDialog(
    vm: BayanViewModel,
    selectedId: Int?,
    selectedEdition: StudioReciter?,
    requestedRanges: Map<Int, IntRange>,
    quranComOptions: List<ReciterPresentation>,
    requireWordTiming: Boolean,
    onSelect: (Int?, StudioReciter?) -> Unit,
    onDismiss: () -> Unit,
) {
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var directQuery by rememberSaveable { mutableStateOf("") }
    var sourceQuery by rememberSaveable { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf<String?>(null) }
    var validation by remember { mutableStateOf<Job?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    var referenceChapter by rememberSaveable { mutableIntStateOf(1) }
    var choosingChapter by rememberSaveable { mutableStateOf(false) }
    val requiredRanges = if (requireWordTiming && requestedRanges.isEmpty())
        mapOf(referenceChapter to 1..QuranStructure.ayahCount(referenceChapter)) else requestedRanges
    val window = vm.studioCatalogWindow
    var editions by remember(window) { mutableStateOf<List<ListeningReader>?>(null) }
    val model = vm.listening
    val shared = (model.catalog as? ListeningLoad.Ready)?.value
    val bySource = remember(shared) { shared?.readers.orEmpty().filterNot { it.isArchive }.groupBy { it.sourceId } }
    val scope = rememberCoroutineScope()
    val resolver = vm.studioRecitationSources
    val query = if (sourceId == null) directQuery else sourceQuery
    val nameQuery = remember(query) { ReciterQuery(query) }
    val searchingAll = sourceId == null && directQuery.isNotBlank()
    val activeSource = listeningProviders.firstOrNull { it.id == sourceId }
    val showQuranCom = searchingAll || sourceId == "quran.com"
    val targets = if (searchingAll) resolver.sources.keys.filter { it != "quran.com" } else
        listOfNotNull(sourceId?.takeUnless { it == "quran.com" || it !in resolver.sources })
    val sourceCatalogs = targets.map { id ->
        val rows = bySource[id].orEmpty()
        val state: ListeningLoad<List<ListeningReader>> = when {
            rows.isNotEmpty() || model.catalogChecks[id] == ListeningCatalogCheck.READY -> ListeningLoad.Ready(rows)
            model.catalogChecks[id] == ListeningCatalogCheck.FAILED -> ListeningLoad.Error("تعذّر تحميل قرّاء المصدر.")
            else -> ListeningLoad.Loading
        }
        id to state
    }
    val verified = remember(requiredRanges, retry, window) { mutableStateMapOf<String, ListeningReader>() }
    var checkingCatalog by remember { mutableStateOf(false) }
    var checkingNative by remember { mutableStateOf(false) }
    val nativeWords = remember(requiredRanges, retry, window) { mutableStateMapOf<Int, Boolean>() }
    LaunchedEffect(showQuranCom, requiredRanges, quranComOptions, query, retry, window) {
        if (!showQuranCom || !requireWordTiming) return@LaunchedEffect
        val options = quranComOptions.filter { it.available && it.id !in nativeWords && it.nameIndex.matches(nameQuery) }
        checkingNative = options.isNotEmpty()
        try {
            if (query.isNotBlank()) delay(160)
            val permits = Semaphore(3)
            options.map { option -> launch {
                permits.withPermit {
                    try { nativeWords[option.id] = vm.hasStudioWords(option.id, null, requiredRanges) }
                    catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { }
                }
            } }.forEach { it.join() }
        } finally { checkingNative = false }
    }

    suspend fun eligible(reader: ListeningReader): ReaderTiming? {
        val quran = vm.repository ?: return null
        return try { ReaderTiming.WORD.takeIf { vm.studioWordTimings.externalReader(reader, requiredRanges, quran) } }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
    }

    LaunchedEffect(sourceId, searchingAll, retry, window) {
        if (showQuranCom) vm.ensureStudioReciters()
        targets.forEach(model::loadCatalogSource)
    }

    LaunchedEffect(sourceCatalogs, query, requiredRanges, retry, window) {
        if (!requireWordTiming) return@LaunchedEffect
        val candidates = sourceCatalogs.flatMap { (_, state) ->
            (state as? ListeningLoad.Ready)?.value.orEmpty()
        }.filter { it.key !in verified && it.nameIndex.matches(nameQuery) &&
            requiredRanges.keys.all { chapter -> it.supportsChapter(chapter.toString()) } }
        checkingCatalog = candidates.isNotEmpty()
        try {
            if (query.isNotBlank()) delay(250)
            val permits = Semaphore(3)
            candidates.sortedByDescending { it.timing != null }.map { reader -> launch {
                val timing = permits.withPermit { eligible(reader) }
                if (timing != null) verified[reader.key] = reader.copy(timing = timing)
            } }.forEach { it.join() }
        } finally { checkingCatalog = false }
    }

    fun back() {
        if (checked != null) {
            validation?.cancel()
            return
        }
        issue = null
        if (editions != null) {
            editions = null
        } else if (sourceId != null) {
            sourceQuery = ""
            sourceId = null
        } else onDismiss()
    }
    fun selectExternal(reader: ListeningReader) {
        checked = reader.key
        issue = null
        validation = scope.launch {
            try {
                val provider = resolver.sources.getValue(reader.sourceId)
                if (reader.needsEditions) {
                    editions = provider.editions(reader).mapNotNull { edition ->
                        if (!requireWordTiming) return@mapNotNull edition.takeIf { !it.isArchive && it.chapterIds?.isEmpty() != true }
                        if (!requiredRanges.keys.all { edition.supportsChapter(it.toString()) }) return@mapNotNull null
                        val timing = eligible(edition)
                        timing?.let { edition.copy(timing = it) }
                    }
                    if (editions.isNullOrEmpty()) issue = if (requireWordTiming) "لم يتوفر إصدار متزامن لهذا النطاق." else "لا تتوفر سور مسجلة لهذا القارئ."
                } else {
                    val choice = StudioReciter(reader.sourceId, reader.id, reader.name)
                    if (!requireWordTiming) {
                        onSelect(null, choice)
                        return@launch
                    }
                    val ranges = requiredRanges.ifEmpty {
                        val chapter = (reader.chapterIds ?: provider.availableChapterIds(reader.id))
                            .mapNotNull(String::toIntOrNull).minOrNull()
                            ?: error("لم تتوفر سورة للتحقق من توقيت هذا الإصدار.")
                        mapOf(chapter to (1..1))
                    }
                    check(vm.hasStudioWords(null, choice, ranges)) { missingStudioWords }
                    onSelect(null, choice)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                issue = error.message?.takeIf { it.any { char -> char in '\u0600'..'\u06ff' } }
                    ?: "تعذّر التحقق من توقيت هذا الإصدار. أعد المحاولة."
            } finally { checked = null }
        }
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL) }
        Surface(shape = MaterialTheme.shapes.large,
            modifier = Modifier.padding(top = 12.dp).widthIn(max = 520.dp).fillMaxWidth(.94f).fillMaxHeight(.82f)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { if (sourceId == null) directQuery = it else sourceQuery = it },
                        label = { Text("البحث باسم القارئ") },
                        leadingIcon = { Icon(Icons.Outlined.Search, null) },
                        trailingIcon = if (query.isBlank()) null else ({
                            IconButton(onClick = { if (sourceId == null) directQuery = "" else sourceQuery = "" }) {
                                Icon(Icons.Outlined.Close, "مسح البحث")
                            }
                        }),
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("reciter-picker-query"),
                    )
                    IconButton(onClick = ::back) {
                        if (checked != null) Icon(Icons.Outlined.Close, "إلغاء التحقق")
                        else if (sourceId != null || editions != null) Icon(Icons.AutoMirrored.Outlined.ArrowBack, "رجوع")
                        else Icon(Icons.Outlined.Close, "إغلاق")
                    }
                }
                if (activeSource != null) Text(activeSource.name, style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() })
                if (requireWordTiming && requestedRanges.isEmpty()) {
                    val name = vm.repository?.surahs?.firstOrNull { it.id == referenceChapter }?.name.orEmpty()
                    TextButton(onClick = { choosingChapter = true }, enabled = checked == null) {
                        Text("التحقق من توقيت كلمات سورة $name")
                    }
                }
                if (checked != null || checkingCatalog || checkingNative || (showQuranCom && vm.recitersLoading) || sourceCatalogs.any { it.second is ListeningLoad.Loading }) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("studio-edition-verifying"))
                }
                issue?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                LazyColumn(Modifier.weight(1f).testTag("reciter-picker-list")) {
                    val variants = editions
                    if (variants != null) {
                        items(variants, key = { it.key }) { reader ->
                            ExternalReciterRow(reader, selectedEdition, checked == null) { selectExternal(reader) }
                        }
                    } else if (sourceId == null && !searchingAll) {
                        items(listeningProviders.filter { it.id in resolver.sources }, key = { it.id }) { provider ->
                            Surface(onClick = {
                                sourceId = provider.id
                                sourceQuery = ""
                                issue = null
                            }, modifier = Modifier.testTag("studio-provider-${provider.id}")) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(provider.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    } else {
                        if (showQuranCom) {
                            val found = quranComOptions.filter { it.available && (!requireWordTiming || nativeWords[it.id] == true) && it.nameIndex.matches(nameQuery) }
                            if (searchingAll && found.isNotEmpty()) item { Text("Quran.com", style = MaterialTheme.typography.titleMedium) }
                            items(found, key = { "quran-${it.id}" }) { option ->
                                StudioReciterRow(option.name, option.detail, if (requireWordTiming) ReaderTiming.WORD.label else null, option.id == selectedId,
                                    option.available && checked == null, Modifier.testTag("reciter-option-${option.id}")) {
                                    onSelect(option.id, null)
                                }
                            }
                            if (sourceId == "quran.com" && found.isEmpty() && !checkingNative && !vm.recitersLoading && vm.recitersError == null) {
                                item { Text(if (requireWordTiming) "لم يتوفر إصدار بتوقيت كامل لكلمات النطاق." else "لا توجد نتائج لهذا البحث.", Modifier.padding(12.dp)) }
                                if (requireWordTiming) item { TextButton(onClick = { vm.loadReciters(); retry++ }) { Text("إعادة فحص التوقيت") } }
                            }
                            if (vm.recitersError != null) item {
                                TextButton(onClick = vm::loadReciters) { Text("إعادة تحميل قرّاء Quran.com") }
                            }
                        }
                        for ((id, state) in sourceCatalogs) {
                            when (state) {
                                is ListeningLoad.Ready -> {
                                    val found = (if (requireWordTiming) state.value.mapNotNull { verified[it.key] } else state.value)
                                        .filter { it.nameIndex.matches(nameQuery) }
                                        .sortedWith(compareBy({ it.name }, { it.detail.orEmpty() }))
                                    if (searchingAll && found.isNotEmpty()) item(key = "group-$id") {
                                        Text(resolver.sources.getValue(id).name, Modifier.padding(top = 12.dp),
                                            style = MaterialTheme.typography.titleMedium)
                                    }
                                    found.groupBy { it.personKey }.forEach { (person, variants) ->
                                        val grouped = variants.size > 1
                                        if (grouped) item(key = "person-$id-$person") {
                                            Text(variants.first().name, Modifier.fillMaxWidth().padding(top = 12.dp)
                                                .semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                                        }
                                        items(variants, key = { it.key }) { reader ->
                                            ExternalReciterRow(reader, selectedEdition, checked == null, grouped) { selectExternal(reader) }
                                        }
                                    }
                                    if (found.isEmpty() && sourceId == id && !checkingCatalog) item {
                                        Text(if (requireWordTiming) "لم تتوفر تلاوة بتوقيت متوافق مع النطاق المحدد." else "لا توجد تلاوات مطابقة للبحث.", Modifier.padding(12.dp))
                                    }
                                }
                                is ListeningLoad.Error -> item(key = "error-$id") {
                                    TextButton(onClick = { model.retryCatalogSource(id); retry++ }) { Text("إعادة تحميل قرّاء ${resolver.sources.getValue(id).name}") }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
    if (choosingChapter) vm.repository?.let { repo ->
        SurahChooser(repo.surahs, { choosingChapter = false }) {
            referenceChapter = it.id
            editions = null
            choosingChapter = false
        }
    }
}

@Composable
private fun ExternalReciterRow(reader: ListeningReader, selected: StudioReciter?, enabled: Boolean, grouped: Boolean = false, onClick: () -> Unit) {
    val isSelected = selected?.let { it.sourceId == reader.sourceId && it.editionId == reader.id } == true
    val name = if (grouped) reader.detail ?: reader.name else reader.name
    val detail = if (grouped) null else reader.detail
    StudioReciterRow(name, detail, reader.timing?.label, isSelected, enabled, Modifier.testTag("studio-edition-${reader.key}"), onClick)
}

@Composable
private fun StudioReciterRow(
    name: String, detail: String?, reason: String?, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit,
) {
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            listOfNotNull(detail, reason).forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}
