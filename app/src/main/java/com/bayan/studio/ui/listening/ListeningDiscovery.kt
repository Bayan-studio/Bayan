package com.bayan.studio.ui.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.normalizeQuranWord
import com.bayan.studio.data.ReciterQuery
import com.bayan.studio.ui.arabic
import kotlinx.coroutines.delay
import java.util.Calendar

@Composable
internal fun ListeningDiscovery(
    model: ListeningViewModel, search: String, onSearch: (String) -> Unit,
    onReader: (ListeningReader) -> Unit, onChapter: (ListeningChapter) -> Unit,
    onRandomStarted: () -> Unit = {}, listState: LazyListState = rememberLazyListState(),
) {
    var showSources by rememberSaveable { mutableStateOf(false) }
    var showAllReaders by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(model) { model.loadCatalog() }
    LaunchedEffect(model, search, showAllReaders) {
        if (search.isNotBlank() && !showAllReaders) delay(350)
        model.loadFullCatalog()
    }
    val catalogState = model.catalog
    val catalog = (catalogState as? ListeningLoad.Ready)?.value
    val people = remember(catalog) { catalog?.readers.orEmpty().filterNot { it.isArchive }.listeningPeople() }
    val archiveMatches = remember(catalog, search) {
        catalog?.readers.orEmpty().filter { it.isArchive && search.isNotBlank() &&
            matchesListeningSearch("${it.name} ${it.sourceName} ${it.searchName}", search, it.id) }
    }
    val readers = remember(people, search) { people.matchingReaders(search) }
    fun Calendar.localDay() = (timeInMillis + timeZone.getOffset(timeInMillis)) / 86_400_000L
    val day by produceState(Calendar.getInstance().localDay()) {
        while (true) {
            val calendar = Calendar.getInstance()
            value = calendar.localDay()
            val now = calendar.timeInMillis
            calendar.add(Calendar.DATE, 1)
            calendar.set(Calendar.HOUR_OF_DAY, 0)
            calendar.set(Calendar.MINUTE, 0)
            calendar.set(Calendar.SECOND, 0)
            calendar.set(Calendar.MILLISECOND, 0)
            delay((calendar.timeInMillis - now).coerceAtLeast(1))
        }
    }
    val shelf = remember(people, day) { dailyListeningPeople(people, day, limit = 12) }
    val readersBySource = remember(catalog) {
        catalog?.readers.orEmpty().groupBy { it.sourceId }
    }
    val sourceIds = model.catalogSourceIds
    val checks = model.catalogChecks
    val homeSources = remember(model, sourceIds, readersBySource, checks) {
        discoverySourceOrder(model.listeningProviders, sourceIds, readersBySource, checks)
    }
    val hasChapters = !catalog?.chapters.isNullOrEmpty()
    val chapters = remember(catalog, search) {
        if (search.isBlank()) emptyList()
        else catalog?.chapters.orEmpty().filter { matchesListeningSearch("سورة ${it.title} ${it.searchName}", search, it.id) }
    }
    if (showSources) ListeningSourcesDialog(model, onDismiss = { showSources = false }, onArchive = {
        showSources = false
        onReader(it)
    })
    if (showAllReaders) AllListeningReaders(
        remember(people) { people.sortedBy { it.name } }, model, onDismiss = { showAllReaders = false },
        onReader = { showAllReaders = false; onReader(it) },
    )

    Column(Modifier.widthIn(max = 1120.dp).fillMaxSize()) {
        val colors = MaterialTheme.colorScheme
        Row(Modifier.fillMaxWidth().background(colors.primaryContainer).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("الاستماع", style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = { model.cancelDiscoverySetup(); showAllReaders = true },
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-all-readers")) { Text("القرّاء") }
            TextButton(onClick = { model.cancelDiscoverySetup(); showSources = true },
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-sources")) { Text("المصادر") }
        }
        LazyColumn(
            state = listState, modifier = Modifier.fillMaxWidth().testTag("listening-discovery"),
            contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "header") {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.background)))
                    .padding(horizontal = 16.dp, vertical = 8.dp)) {
                    ListeningSearch(search, {
                        if (model.discoveryStart == ListeningLoad.Loading) model.cancelDiscoverySetup()
                        onSearch(it)
                    }, "البحث عن سورة أو قارئ", "listening-search")
                }
            }
            when (catalogState) {
                ListeningLoad.Idle, ListeningLoad.Loading -> item { ListeningLoading("جارٍ تحميل فهرس التلاوات…") }
                is ListeningLoad.Error -> item { ListeningStatus(catalogState.message, onRetry = model::retryUnavailableSources) }
                is ListeningLoad.Ready -> {
                    if (search.isBlank()) {
                        item(key = "random") { RandomListeningCard(model, hasChapters, people.isNotEmpty(), onRandomStarted) }
                        if (shelf.isNotEmpty()) {
                            item(key = "readers-title") { ListeningSectionTitle("اكتشف القرّاء") }
                            item(key = "reader-shelf") { ReaderShelf(shelf, model, onReader) }
                        }
                    } else {
                        items(archiveMatches, key = { "archive:${it.key}" }) { archive ->
                            TextButton(onClick = { onReader(archive) }, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text("${archive.name} · ${archive.sourceName}")
                            }
                        }
                        if (chapters.isNotEmpty()) item(key = "chapter-title") { ListeningSectionTitle("السور المطابقة") }
                        items(chapters, key = { "surah:${it.id}" }) { chapter ->
                            ListeningChapterRow(chapter, onClick = { onChapter(chapter) })
                        }
                        if (readers.isNotEmpty()) item(key = "readers-title") { ListeningSectionTitle("القرّاء") }
                        items(readers, key = { "reader:${it.key}" }) { person ->
                            ListeningPersonRow(person, model, onClick = { onReader(person.readers.first()) })
                        }
                        if (model.catalogPendingSourceIds.isNotEmpty()) {
                            item { ListeningLoading("جارٍ البحث في بقية المصادر…") }
                        } else if (model.catalogUnavailableSourceIds.isNotEmpty()) {
                            item { ListeningStatus("تعذّر البحث في بعض المصادر.", onRetry = model::retryUnavailableSources) }
                        } else if (chapters.isEmpty() && readers.isEmpty() && archiveMatches.isEmpty()) {
                            item { ListeningStatus("لا توجد نتائج لهذا البحث.") }
                        }
                    }
                }
            }
            if (search.isBlank()) {
                items(homeSources, key = { "source:${it.id}" }) { provider ->
                    val sourceReaders = readersBySource[provider.id].orEmpty()
                    val providerShelf = remember(sourceReaders, day) {
                        dailyListeningPeople(sourceReaders.filterNot { it.isArchive }.listeningPeople(), day, 8, provider.id)
                    }
                    Column(Modifier.fillMaxWidth().testTag("listening-home-source-${provider.id}")) {
                        SourceDiscoveryHeader(provider, model, hasChapters && providerShelf.isNotEmpty(), onRandomStarted)
                        sourceReaders.filter { it.isArchive }.forEach { archive ->
                            TextButton(onClick = { onReader(archive) },
                                modifier = Modifier.padding(horizontal = 16.dp).testTag("listening-archive-${provider.id}")) {
                                Text(archive.name)
                            }
                        }
                        if (providerShelf.isNotEmpty()) ReaderShelf(providerShelf, model, onReader)
                        when (checks[provider.id]) {
                            null -> ListeningStatus("بانتظار فحص فهرس هذا المصدر…")
                            ListeningCatalogCheck.LOADING -> ListeningLoading(
                                if (sourceReaders.isEmpty()) "جارٍ تحميل فهرس هذا المصدر…" else "جارٍ تحديث الفهرس…")
                            ListeningCatalogCheck.FAILED -> ListeningStatus(
                                if (sourceReaders.isEmpty()) "تعذّر تحميل فهرس هذا المصدر."
                                else "تعذّر تحديث الفهرس. تُعرض النتائج السابقة.",
                            ) { model.retryCatalogSource(provider.id) }
                            ListeningCatalogCheck.READY -> if (sourceReaders.isEmpty()) {
                                ListeningStatus("لا توجد تلاوات في فهرس هذا المصدر.") { model.retryCatalogSource(provider.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RandomListeningCard(model: ListeningViewModel, hasChapters: Boolean, hasReaders: Boolean, onStarted: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { model.playRandomReader(onStarted = onStarted) },
                enabled = hasChapters && hasReaders && model.discoveryStart != ListeningLoad.Loading,
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-discovery-start"),
            ) {
                Icon(Icons.Outlined.Shuffle, null, Modifier.size(20.dp))
                Text("استمع لقارئ عشوائي", Modifier.padding(start = 8.dp))
            }
            RandomListeningStatus(model, sourceId = null)
            if (!hasChapters) {
                if (model.catalogPendingSourceIds.isNotEmpty()) {
                    Text("جارٍ تحميل أسماء السور…", style = MaterialTheme.typography.bodySmall)
                } else ListeningStatus("تعذّر تحميل أسماء السور.",
                    onRetry = if (model.catalogUnavailableSourceIds.isNotEmpty()) model::retryUnavailableSources else null)
            } else if (!hasReaders) {
                val message = if (model.catalogPendingSourceIds.isEmpty()) "لا يوجد قارئ متاح للاستماع العشوائي."
                    else "جارٍ تحميل فهارس القرّاء…"
                Text(message, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RandomListeningStatus(model: ListeningViewModel, sourceId: String?) {
    if (model.discoverySourceId != sourceId) return
    val modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when (val state = model.discoveryStart) {
        ListeningLoad.Loading -> Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("جارٍ اختيار التلاوة…", style = MaterialTheme.typography.bodySmall)
        }
        is ListeningLoad.Error -> Text(state.message, modifier, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
        else -> Unit
    }
}

@Composable
private fun SourceDiscoveryHeader(
    provider: ListeningProvider, model: ListeningViewModel, hasChapters: Boolean, onStarted: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(provider.name, Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content, textAlign = TextAlign.Right),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            TextButton(
                onClick = { model.playRandomReader(provider.id, onStarted) },
                enabled = hasChapters && model.discoveryStart != ListeningLoad.Loading,
                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-random-source-${provider.id}"),
            ) {
                Icon(Icons.Outlined.Shuffle, null, Modifier.size(20.dp))
                Text("استماع عشوائي", Modifier.padding(start = 8.dp))
            }
        }
        RandomListeningStatus(model, provider.id)
    }
}

@Composable
private fun ReaderShelf(people: List<ListeningPerson>, model: ListeningViewModel, onReader: (ListeningReader) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(people, key = { it.key }) { person ->
            ListeningReaderCard(person, model, onClick = { onReader(person.readers.first()) })
        }
    }
}

@Composable
private fun AllListeningReaders(
    people: List<ListeningPerson>, model: ListeningViewModel, onDismiss: () -> Unit, onReader: (ListeningReader) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(people, query) { people.matchingReaders(query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("جميع القرّاء") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ListeningSearch(query, { query = it }, "البحث باسم القارئ", "listening-all-readers-search")
                LazyColumn(Modifier.heightIn(max = 360.dp).testTag("listening-all-readers-results")) {
                    items(matches, key = { it.key }) { person ->
                        ListeningPersonRow(person, model, inset = false, onClick = { onReader(person.readers.first()) })
                    }
                    when {
                        model.catalogPendingSourceIds.isNotEmpty() -> item { ListeningLoading("جارٍ تحميل بقية المصادر…") }
                        model.catalogUnavailableSourceIds.isNotEmpty() -> item {
                            ListeningStatus("تعذّر تحميل بعض المصادر.", onRetry = model::retryUnavailableSources)
                        }
                    }
                    if (matches.isEmpty() && model.catalogPendingSourceIds.isEmpty()) {
                        item { Text("لا يوجد قارئ مطابق.", Modifier.padding(vertical = 8.dp)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

@Composable
internal fun ListeningReaderDetail(
    reader: ListeningReader, chapters: List<ListeningChapter>, model: ListeningViewModel,
    onBack: () -> Unit, onAdd: (ListeningTrack) -> Unit,
    onSaveReader: (List<ListeningTrack>, String) -> Unit,
) {
    val samePerson = ((model.catalog as? ListeningLoad.Ready)?.value?.readers).orEmpty()
        .filter { if (reader.isArchive) it.key == reader.key else !it.isArchive && it.personKey == reader.personKey }
        .ifEmpty { listOf(reader) }
    val variants = editionOptions(samePerson, model, includeUnresolved = true)
    var selected by rememberSaveable(reader.key) { mutableStateOf(reader.key) }
    var sourceMenu by remember { mutableStateOf(false) }
    val requested = samePerson.firstOrNull { it.key == selected } ?: reader
    val current = variants.firstOrNull { it.key == selected }
        ?: variants.firstOrNull { requested.ownsEditionKey(it.key) }
        ?: variants.firstOrNull() ?: reader
    LaunchedEffect(samePerson, model.catalogWindow) { samePerson.filter { it.needsEditions }.forEach(model::loadEditions) }
    LaunchedEffect(current.key, model.catalogWindow) { model.loadReader(current) }
    val result = model.recordingsForReader(current, chapters)
    val tracks = (result as? ListeningLoad.Ready)?.value.orEmpty()
    val archiveState = if (current.isArchive) model.archiveState(current) else null
    val portrait = samePerson.firstNotNullOfOrNull { it.portraitUrl }
    val focus = LocalFocusManager.current
    var showSurahSearch by rememberSaveable(reader.key) { mutableStateOf(false) }
    var surahSearch by rememberSaveable(reader.key) { mutableStateOf("") }
    val closeSurahSearch = {
        focus.clearFocus()
        surahSearch = ""
        showSurahSearch = false
    }
    BackHandler(enabled = showSurahSearch, onBack = closeSurahSearch)
    val visibleTracks = remember(chapters, tracks, surahSearch) {
        if (surahSearch.isBlank()) tracks.withIndex().toList()
        else {
            val searchNames = chapters.associate { it.id to it.searchName }
            tracks.withIndex().filter { (_, track) ->
                matchesListeningSearch("${track.surahTitle} ${searchNames[track.id.chapterId].orEmpty()}", surahSearch, track.id.chapterId)
            }
        }
    }
    val details: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!reader.isArchive) ListeningReciterAvatar(
                    portrait, Modifier.size(80.dp).testTag("listening-reader-portrait"), variant = reader.personKey.hashCode(),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(reader.name, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                    if (variants.size > 1) {
                        Box {
                            TextButton(
                                onClick = { sourceMenu = true },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("listening-reader-edition")
                                    .semantics { contentDescription = "اختيار إصدار التلاوة" },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            ) {
                                Text(current.editionLabel(), Modifier.weight(1f, fill = false))
                                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp))
                            }
                            DropdownMenu(sourceMenu, onDismissRequest = { sourceMenu = false }) {
                                variants.forEach { edition ->
                                    DropdownMenuItem(text = {
                                        Column {
                                            Text(edition.editionLabel())
                                            if (!edition.isArchive) ListeningTimingLabel(listOf(edition), model)
                                        }
                                    }, onClick = {
                                        selected = edition.key
                                        sourceMenu = false
                                    })
                                }
                            }
                        }
                    } else Text(current.editionLabel(), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!current.isArchive) ListeningTimingLabel(listOf(current), model)
                    if (tracks.isNotEmpty()) {
                        val playLabel = if (archiveState?.page?.nextCursor != null) "تشغيل التسجيلات المعروضة" else "تشغيل الكل"
                        val saveLabel = if (current.isArchive) "إضافة التسجيلات المعروضة إلى قائمة" else "إضافة كل السور إلى قائمة"
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            ListeningOverviewAction(Icons.Outlined.PlayArrow, playLabel, playLabel, enabled = true,
                                modifier = Modifier.testTag("listening-reader-play"), primary = true) {
                                focus.clearFocus()
                                model.play(tracks)
                            }
                            ListeningOverviewAction(Icons.Outlined.LibraryAdd, saveLabel,
                                if (current.isArchive) saveLabel else "إضافة الكل", enabled = true,
                                modifier = Modifier.testTag("listening-save-reader")) {
                                focus.clearFocus()
                                onSaveReader(tracks, current.playlistName())
                            }
                        }
                    }
                }
            }
            if (samePerson.any { model.readerEditions[it.key] == ListeningLoad.Loading }) {
                Text("جارٍ تحميل الإصدارات الأخرى…", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            samePerson.filter { model.readerEditions[it.key] is ListeningLoad.Error }.forEach { failed ->
                TextButton(onClick = { model.loadEditions(failed) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("إعادة تحميل إصدارات ${failed.sourceName}")
                }
            }
        }
    }
    val rows: LazyListScope.() -> Unit = {
        if (tracks.isEmpty()) when (result) {
            ListeningLoad.Idle, ListeningLoad.Loading -> item { ListeningLoading(if (current.isArchive) "جارٍ تحميل الأرشيف…" else "جارٍ تحميل السور المتاحة…") }
            is ListeningLoad.Error -> item { ListeningStatus(result.message, onRetry = { model.loadReader(current) }) }
            is ListeningLoad.Ready -> item { ListeningStatus(if (current.isArchive) "لا توجد تسجيلات في هذه المجموعة." else "لا تتوفر تسجيلات سور لهذا القارئ.") }
        } else {
            item(key = "track-heading") {
                if (current.isArchive) ListeningSectionTitle("التسجيلات")
                else Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("السور المتاحة", Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium)
                    Text("${arabic(tracks.size)} سورة", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (tracks.size > 1 || showSurahSearch) {
                        IconButton(onClick = { if (showSurahSearch) closeSurahSearch() else showSurahSearch = true },
                            modifier = Modifier.size(48.dp).testTag("listening-reader-search-toggle")) {
                            Icon(if (showSurahSearch) Icons.Outlined.Close else Icons.Outlined.Search,
                                if (showSurahSearch) "إغلاق البحث في السور" else "بحث في سور القارئ")
                        }
                    }
                }
            }
            if (showSurahSearch) item(key = "surah-search") {
                val focusRequester = remember { FocusRequester() }
                ListeningSearch(surahSearch, { surahSearch = it }, "اسم السورة أو رقمها", "listening-reader-surah-search",
                    Modifier.padding(horizontal = 16.dp).focusRequester(focusRequester))
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
            }
            if (visibleTracks.isEmpty()) item { ListeningStatus("لا توجد سورة مطابقة في هذا الإصدار.") }
            items(visibleTracks, key = { it.value.id.toString() }) { (index, track) ->
                ListeningTrackRow(track, model, onPlay = { focus.clearFocus(); model.play(tracks, index) },
                    menuLabel = "إضافة إلى قائمة", onMenuAction = { focus.clearFocus(); onAdd(track) },
                    chapterNumber = if (current.isArchive) null else track.id.chapterId.chapterOrdinal())
            }
        }
        if (archiveState?.page?.nextCursor != null) item {
            when {
                archiveState.loading -> ListeningLoading("جارٍ تحميل تسجيلات أخرى…")
                archiveState.error != null -> ListeningStatus(archiveState.error) { model.loadArchivePage(current) }
                else -> TextButton(onClick = { model.loadArchivePage(current) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("listening-archive-more")) {
                    Text("عرض المزيد من التسجيلات")
                }
            }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 1200.dp).fillMaxSize()) {
        val wide = maxWidth >= 840.dp || maxWidth >= 600.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize()) {
            ListeningPageTitle(if (reader.isArchive) "أرشيف الصلوات" else "القارئ", onBack)
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(.42f).fillMaxHeight().verticalScroll(rememberScrollState())) { details() }
                    VerticalDivider()
                    LazyColumn(Modifier.weight(.58f).fillMaxHeight().testTag("listening-reader-detail"),
                        contentPadding = PaddingValues(bottom = 16.dp), content = rows)
                }
            } else LazyColumn(Modifier.fillMaxSize().testTag("listening-reader-detail"), contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "edition") { details() }
                rows()
            }
        }
    }
}

@Composable
internal fun ListeningReaderDialog(
    chapter: ListeningChapter?, readers: List<ListeningReader>, onDismiss: () -> Unit, onSelect: (ListeningReader) -> Unit,
    model: ListeningViewModel? = null, footer: (@Composable () -> Unit)? = null,
    title: String = if (chapter == null) "قارئ الفهرس الافتراضي" else "اختر قارئًا",
) {
    var search by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val people = remember(readers, chapter) {
        readers.filter { !it.isArchive && (chapter == null || it.supportsChapter(chapter.id)) }.listeningPeople()
    }
    val matches = remember(people, search) { people.matchingReaders(search) }
    val person = if (search.isNotBlank()) matches.singleOrNull() ?: matches.firstOrNull { it.key == selected }
        else matches.firstOrNull { it.key == selected }
    val editions = person?.let { editionOptions(it.readers, model) }.orEmpty()
        .filter { chapter == null || it.supportsChapter(chapter.id) }
    LaunchedEffect(person?.readers) { person?.readers?.filter { it.needsEditions }?.forEach { model?.loadEditions(it) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                chapter?.let { Text("سورة ${it.title}", style = MaterialTheme.typography.titleMedium) }
                ListeningSearch(search, { search = it; selected = null }, "البحث باسم القارئ", "listening-reader-search")
                if (person != null && selected != null && matches.size > 1) {
                    TextButton(onClick = { selected = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("الرجوع إلى القرّاء") }
                }
                LazyColumn(Modifier.heightIn(max = 248.dp).testTag("listening-reader-results")) {
                    if (person != null) {
                        items(editions, key = { it.key }) { edition ->
                            ListeningReaderRow(edition, model, chapter = chapter?.id, inset = false, portraitUrl = person.portraitUrl,
                                onClick = { onSelect(edition) })
                        }
                        if (model != null) {
                            val waiting = person.readers.any { reader ->
                                val result = model.readerEditions[reader.key]
                                reader.needsEditions && (result == null || result == ListeningLoad.Loading)
                            }
                            val failed = person.readers.filter { model.readerEditions[it.key] is ListeningLoad.Error }
                            if (waiting) item {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("جارٍ تحميل إصدارات القارئ…", Modifier.padding(vertical = 8.dp),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            failed.forEach { reader ->
                                item(key = "retry:${reader.key}") {
                                    TextButton(onClick = { model.loadEditions(reader) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text("إعادة تحميل إصدارات ${reader.sourceName}")
                                    }
                                }
                            }
                            if (editions.isEmpty() && !waiting && failed.isEmpty()) item {
                                Text("لا تتوفر تسجيلات مناسبة لهذا القارئ.", Modifier.padding(vertical = 12.dp))
                            }
                        } else if (editions.isEmpty()) item {
                            Text("لا تتوفر تسجيلات مناسبة لهذا القارئ.", Modifier.padding(vertical = 12.dp))
                        }
                    } else items(matches, key = { it.key }) { match ->
                        val single = match.readers.singleOrNull()
                        if (single != null && !single.needsEditions) {
                            ListeningReaderRow(single, model, chapter = chapter?.id, inset = false, onClick = { onSelect(single) })
                        } else ListeningPersonRow(match, model, chapter = chapter?.id, inset = false, onClick = { selected = match.key })
                    }
                    if (matches.isEmpty()) item {
                        Text("لا يوجد قارئ مطابق.", Modifier.padding(vertical = 16.dp))
                    }
                }
                footer?.invoke()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}

private fun editionOptions(readers: List<ListeningReader>, model: ListeningViewModel?, includeUnresolved: Boolean = false): List<ListeningReader> =
    readers.flatMap { reader ->
        if (model == null || !reader.needsEditions) listOf(reader)
        else (model.readerEditions[reader.key] as? ListeningLoad.Ready)?.value
            ?: if (includeUnresolved) listOf(reader) else emptyList()
    }

private fun ListeningReader.editionLabel(): String = listOfNotNull(sourceName, detail).joinToString(" · ")

private fun List<ListeningPerson>.matchingReaders(text: String): List<ListeningPerson> {
    if (text.isBlank()) return this
    val query = ReciterQuery(text)
    return filter { person -> person.readers.any { it.nameIndex.matches(query) } }
}

@Composable
internal fun ListeningPageTitle(title: String, onBack: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = if (onBack == null) 16.dp else 8.dp, end = 8.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        onBack?.let {
            IconButton(onClick = it, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "رجوع")
            }
        }
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = if (onBack == null) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
    }
}

@Composable
internal fun ListeningSectionTitle(title: String) {
    Text(title, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun ListeningStatus(message: String, onRetry: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        onRetry?.let { TextButton(onClick = it, modifier = Modifier.heightIn(min = 48.dp)) { Text("إعادة المحاولة") } }
    }
}

@Composable
private fun ListeningLoading(message: String) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ListeningSearch(search: String, onSearch: (String) -> Unit, label: String, tag: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = search, onValueChange = onSearch,
        modifier = modifier.fillMaxWidth().testTag(tag), label = { Text(label) }, singleLine = true,
        shape = MaterialTheme.shapes.small,
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        trailingIcon = if (search.isBlank()) null else {
            { IconButton(onClick = { onSearch("") }) { Icon(Icons.Outlined.Close, "مسح البحث") } }
        },
    )
}

@Composable
private fun ListeningReaderCard(person: ListeningPerson, model: ListeningViewModel, onClick: () -> Unit) {
    Card(
        onClick = onClick, modifier = Modifier.width(144.dp).testTag("listening-reader-${person.readers.first().id}"),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ListeningReciterAvatar(person.portraitUrl, Modifier.fillMaxWidth().aspectRatio(1f), variant = person.key.hashCode())
            Text(person.name, style = MaterialTheme.typography.titleSmall, minLines = 2,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            ListeningTimingLabel(person.readers, model)
        }
    }
}

@Composable
private fun ListeningReaderRow(reader: ListeningReader, model: ListeningViewModel?, chapter: String? = null,
    inset: Boolean = true, portraitUrl: String? = reader.portraitUrl,
    onClick: () -> Unit,
) = ListeningReaderOption(reader.name, reader.editionLabel(), portraitUrl,
    if (reader.sourceId == "quran.com") "listening-reader-option-${reader.id}" else "listening-reader-option-${reader.key}",
    reader.personKey, inset, onClick) { ListeningTimingLabel(listOf(reader), model, chapter) }

@Composable
private fun ListeningPersonRow(person: ListeningPerson, model: ListeningViewModel?, chapter: String? = null,
    inset: Boolean = true, onClick: () -> Unit) {
    val sources = person.readers.distinctBy { it.sourceId }
    val subtitle = if (sources.size == 1) sources.first().sourceName else "${arabic(sources.size)} من المصادر"
    ListeningReaderOption(person.name, subtitle, person.portraitUrl, "listening-person-${person.key}", person.key, inset, onClick) {
        ListeningTimingLabel(person.readers, model, chapter)
    }
}

@Composable
private fun ListeningReaderOption(name: String, subtitle: String, portraitUrl: String?, tag: String, personKey: String,
    inset: Boolean, onClick: () -> Unit, timing: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick)
            .testTag(tag).padding(horizontal = if (inset) 16.dp else 0.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        ListeningReciterAvatar(portraitUrl, Modifier.size(44.dp), variant = personKey.hashCode())
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            timing()
        }
    }
}

@Composable
private fun ListeningTimingLabel(readers: List<ListeningReader>, model: ListeningViewModel?, chapter: String? = null) {
    val editions = remember(readers, chapter) {
        readers.filter { chapter == null || it.timedChapterIds?.contains(chapter) != false }
    }
    val published = editions.filter { chapter == null || it.timedChapterIds?.contains(chapter) == true }
        .mapNotNull { it.timing }.maxOrNull()
    val timing = key(editions, model, chapter) {
        val verified by produceState(published) {
            if (model != null) for (reader in editions) {
                if (value == ReaderTiming.WORD) break
                val found = model.readerTiming(reader, chapter?.toIntOrNull()) ?: continue
                value = maxOf(value ?: found, found)
            }
        }
        verified
    } ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.GraphicEq, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(timing.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ListeningChapterRow(chapter: ListeningChapter, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick)
            .testTag("listening-surah-${chapter.id}").padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(chapter.id.toIntOrNull()?.let(::arabic) ?: chapter.id, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f)) {
            Text("سورة ${chapter.title}", style = MaterialTheme.typography.titleMedium)
            Text("${arabic(chapter.ayahCount)} آية", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun ListeningArtwork(modifier: Modifier = Modifier, variant: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val tone = Math.floorMod(variant, 3)
    Box(
        modifier.clip(MaterialTheme.shapes.small)
            .background(Brush.linearGradient(listOf(colors.primaryContainer,
                if (tone == 0) colors.surfaceContainerHigh else colors.surfaceContainerHighest))),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val weights = listOf(.2f, .36f, .58f, .83f, .62f, .42f, .24f)
            weights.forEachIndexed { index, height ->
                val x = size.width * (.14f + index * .12f)
                val half = (height * if ((index + tone) % 2 == 0) .43f else .35f) * size.height
                drawLine(colors.primary.copy(alpha = .27f), Offset(x, center.y - half), Offset(x, center.y + half),
                    strokeWidth = (size.width * .027f).coerceAtLeast(1f), cap = StrokeCap.Round)
            }
        }
        Box(Modifier.clip(CircleShape).background(colors.primaryContainer).padding(6.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Headphones, null, tint = colors.onPrimaryContainer, modifier = Modifier.size(22.dp))
        }
    }
}

internal fun matchesListeningSearch(haystack: String, query: String, reference: String? = null): Boolean {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return true
    val digits = trimmed.map { it.digitToIntOrNull()?.digitToChar() ?: it }.joinToString("")
    if (reference == digits) return true
    val normalized = normalizeQuranWord(trimmed)
    return haystack.contains(trimmed, ignoreCase = true) ||
        normalized.isNotEmpty() && normalizeQuranWord(haystack).contains(normalized, ignoreCase = true)
}
