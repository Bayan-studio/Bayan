package com.bayan.studio.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.*
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun StudioHome(vm: BayanViewModel, repo: QuranRepository, onCreate: () -> Unit, onBrowseIndex: () -> Unit) {
    var deleteId by remember { mutableStateOf<String?>(null) }
    var downloads by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val projects = vm.projects
    val surahs = remember(repo) { repo.surahs.associateBy { it.id } }
    val matches = remember(projects, query, surahs) {
        val term = normalizeIndexSearch(query)
        if (term.isBlank()) projects else projects.filter { project ->
            normalizeIndexSearch(project.title).contains(term) ||
                surahs[project.surahId]?.matchesSearch(term) == true
        }
    }
    val date = remember { SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("ar")) }
    fun closeSearch() { searching = false; query = "" }
    BackHandler(searching) { closeSearch() }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importProjectFromUri)
    }
    val homeList = rememberLazyListState()
    val resultList = rememberLazyListState()
    val scope = rememberCoroutineScope()
    if (downloads) {
        BackHandler { downloads = false }
        OfflineDownloadsScreen(vm, repo, onBack = { downloads = false })
        return
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        ReferenceHeader("الاستوديو") {
            if (searching || projects.isNotEmpty()) {
                IconButton(onClick = { if (searching) closeSearch() else { searching = true; scope.launch { resultList.scrollToItem(0) } } }) {
                    if (searching) Icon(Icons.Outlined.Close, "إغلاق البحث")
                    else Icon(Icons.Outlined.Search, "بحث في مشاريعي")
                }
            }
        }
        if (searching) {
            OutlinedTextField(query, { query = it; scope.launch { resultList.scrollToItem(0) } }, singleLine = true,
                label = { Text("اسم المشروع أو السورة أو رقمها") },
                modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("project-search"),
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; scope.launch { resultList.scrollToItem(0) } }) {
                    Icon(Icons.Outlined.Clear, "مسح البحث")
                } })
        }
        LazyColumn(Modifier.fillMaxSize(), state = if (searching) resultList else homeList) {
            if (!searching) {
                item("actions") {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onCreate, shape = MaterialTheme.shapes.small,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(12.dp)) {
                            Icon(Icons.Outlined.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("إنشاء كروما جديدة")
                        }
                        OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/*")) },
                            shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(12.dp)) {
                            Icon(Icons.Outlined.FileOpen, null)
                            Spacer(Modifier.width(8.dp))
                            Text("استيراد مشروع")
                        }
                    }
                    ListItem(
                        modifier = Modifier.testTag("get-recordings").clickable { downloads = true },
                        leadingContent = { Icon(Icons.Outlined.Download, null) },
                        headlineContent = { Text("التنزيلات دون اتصال") },
                        trailingContent = { Icon(Icons.AutoMirrored.Outlined.ArrowForward, null) },
                    )
                    HorizontalDivider(color = Line)
                }
            }
            item("projects-heading") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (searching) "نتائج البحث" else "مشاريعي",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (matches.isNotEmpty()) Text(arabic(matches.size), color = Muted)
                }
            }
            if (matches.isEmpty()) item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text(if (searching) "لا توجد مشاريع مطابقة." else "ستظهر هنا المشاريع التي تنشئها أو تستوردها.",
                        style = MaterialTheme.typography.bodyMedium, color = Muted)
                    if (searching) TextButton(onClick = ::closeSearch) { Text("عرض كل المشاريع") }
                    else TextButton(onClick = onBrowseIndex) {
                        Icon(ReferenceIcons.Index, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("اختيار سورة من الفهرس")
                    }
                }
            }
            items(matches, key = { it.id }) { project ->
                Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "فتح المشروع") {
                        vm.openProject(project)
                    }.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(48.dp).background(Color(project.background.toInt()), MaterialTheme.shapes.small),
                            contentAlignment = Alignment.Center) {
                            Icon(if (project.portrait) Icons.Outlined.StayCurrentPortrait else Icons.Outlined.StayCurrentLandscape,
                                if (project.portrait) "عمودي" else "أفقي", tint = Color(project.textColor.toInt()))
                        }
                        Column {
                            Text(project.title, style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val surah = surahs[project.surahId]?.name ?: arabic(project.surahId)
                            val range = if (project.startAyah == project.endAyah) "الآية ${arabic(project.startAyah)}"
                                else "من ${arabic(project.startAyah)} إلى ${arabic(project.endAyah)}"
                            Text("$surah · $range · ${date.format(Date(project.updatedAt))}",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                    }
                    IconButton(onClick = { deleteId = project.id }) {
                        Icon(Icons.Outlined.DeleteOutline, "حذف ${project.title}", tint = Muted)
                    }
                }
                HorizontalDivider(color = Line, modifier = Modifier.padding(start = 76.dp))
            }
        }
    }
    deleteId?.let { id -> AlertDialog(onDismissRequest = { deleteId = null }, title = { Text("حذف المشروع؟") }, text = { Text("ستُحذف نسخة المشروع من هذا الجهاز. الفيديوهات المصدّرة تبقى في المعرض.") }, confirmButton = { TextButton(onClick = { vm.deleteProject(id); deleteId = null }) { Text("حذف", color = MaterialTheme.colorScheme.error) } }, dismissButton = { TextButton(onClick = { deleteId = null }) { Text("إلغاء") } }) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateProjectSheet(vm: BayanViewModel, repo: QuranRepository, onDismiss: () -> Unit, onCreate: (StudioProject) -> Unit, initialSurahId: Int, initialAyah: Int, finalAyah: Int) {
    var surahId by rememberSaveable { mutableIntStateOf(initialSurahId) }
    var title by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf(initialAyah.toString()) }
    var end by rememberSaveable { mutableStateOf(finalAyah.toString()) }
    var portrait by rememberSaveable { mutableStateOf(true) }
    var chooseSurah by rememberSaveable { mutableStateOf(false) }
    val defaults = vm.defaultSettings.effective()
    var includeBasmalah by rememberSaveable { mutableStateOf(defaults.includeBasmalah) }
    var reciterId by rememberSaveable { mutableStateOf(defaults.reciterId) }
    var edition by rememberSaveable { mutableStateOf(defaults.studioReciter) }
    var error by remember { mutableStateOf<String?>(null) }
    val surah = repo.surahs.first { it.id == surahId }
    val requiredAudioRanges = buildMap {
        val first = start.toIntOrNull()?.coerceIn(1, surah.ayahCount) ?: 1
        val last = end.toIntOrNull()?.coerceIn(first, surah.ayahCount) ?: surah.ayahCount
        put(surahId, first..last)
        if (includeBasmalah && first == 1 && surahId !in setOf(1,9)) put(1, 1..1)
    }
    var verifyAgain by remember { mutableIntStateOf(0) }
    var checkingEdition by remember(edition, reciterId, requiredAudioRanges, verifyAgain) {
        mutableStateOf(edition != null || reciterId != null)
    }
    var editionError by remember(edition, reciterId, requiredAudioRanges, verifyAgain) { mutableStateOf<String?>(null) }
    LaunchedEffect(edition, reciterId, requiredAudioRanges, verifyAgain, vm.studioCatalogWindow) {
        val selected = edition
        editionError = null
        checkingEdition = false
        val nativeId = reciterId
        if (selected == null && nativeId == null) return@LaunchedEffect
        checkingEdition = true
        try {
            if (!vm.hasStudioWords(nativeId, selected, requiredAudioRanges)) editionError = missingStudioWords
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            editionError = failure.message?.takeIf { it.any { char -> char in '\u0600'..'\u06ff' } }
                ?: "تعذّر التحقق من توقيت القارئ للنطاق المختار."
        } finally {
            checkingEdition = false
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Cream, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("كروما جديدة")
            OutlinedTextField(value = title, onValueChange = { title = it.take(80) }, label = { Text("اسم المشروع (اختياري)") }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small)
            OutlinedCard(onClick = { chooseSurah = true }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.AutoMirrored.Outlined.MenuBook, null, tint = Green); Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Text("السورة", color = Muted, style = MaterialTheme.typography.bodySmall); Text(surah.name, style = MaterialTheme.typography.titleMedium) }; Icon(Icons.Outlined.ExpandMore, "اختيار السورة") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(start, { start = it; error = null }, label = { Text("من الآية") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, isError = error != null, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.small)
                OutlinedTextField(end, { end = it; error = null }, label = { Text("إلى الآية") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, isError = error != null, modifier = Modifier.weight(1f), shape = MaterialTheme.shapes.small)
            }
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Text("مقاس المشهد", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilterChip(selected = portrait, onClick = { portrait = true }, label = { Text("عمودي ٩:١٦") }, leadingIcon = { Icon(Icons.Outlined.StayCurrentPortrait, null, Modifier.size(18.dp)) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
                FilterChip(selected = !portrait, onClick = { portrait = false }, label = { Text("أفقي ١٦:٩") }, leadingIcon = { Icon(Icons.Outlined.StayCurrentLandscape, null, Modifier.size(18.dp)) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp))
            }
            if (start.toIntOrNull() == 1 && surahId !in setOf(1, 9)) {
                EditorToggle("إضافة البسملة في بداية السورة", includeBasmalah, { includeBasmalah = it }, tag = "create-basmalah")
            }
            StudioProjectReciterButton(vm, reciterId, edition, requiredAudioRanges) { id, source ->
                reciterId = id
                edition = source
                error = null
            }
            editionError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { verifyAgain++ }) { Text("إعادة التحقق من القارئ") }
            }
            if (checkingEdition) LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick = {
                val first = start.toIntOrNull(); val last = end.toIntOrNull()
                if (reciterId == null && edition == null) error = "اختر قارئ المشروع أولًا."
                else if (first == null || last == null || first < 1 || last < first || last > surah.ayahCount) error = "اختر نطاقًا صحيحًا بين ١ و${arabic(surah.ayahCount)}."
                else onCreate(defaults.applyTo(StudioProject(title = title.trim().ifBlank { "مشهد ${surah.name}" },
                    surahId = surah.id, startAyah = first, endAyah = last, portrait = portrait))
                    .copy(reciterId = reciterId ?: 7, studioReciter = edition, includeBasmalah = includeBasmalah))
            }, enabled = editionError == null && !checkingEdition && !vm.projectOpening,
                modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = MaterialTheme.shapes.small) { Text("فتح الاستوديو"); Spacer(Modifier.width(12.dp)); Icon(Icons.AutoMirrored.Outlined.ArrowBack, null) }
        }
    }
    if (chooseSurah) SurahChooser(repo.surahs, onDismiss = { chooseSurah = false }, onSelect = { surahId = it.id; start = "1"; end = it.ayahCount.toString(); error = null; chooseSurah = false })
}

@Composable
fun SurahChooser(surahs: List<Surah>, onDismiss: () -> Unit, onSelect: (Surah) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(surahs, query) {
        val term = normalizeIndexSearch(query)
        surahs.filter { it.matchesSearch(term) }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("اختيار السورة") }, text = {
        Column {
            OutlinedTextField(query, { query = it }, label = { Text("بحث باسم السورة أو رقمها") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (matches.isEmpty()) item {
                    Text("لا توجد سورة مطابقة. جرّب اسمًا أو رقمًا آخر.", Modifier.padding(12.dp), color = Muted)
                }
                items(matches, key = { it.id }) { surah ->
                    TextButton(onClick = { onSelect(surah) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("choose-surah-${surah.id}")) { Text("${arabic(surah.id)}   ${surah.name}", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start); Text("${arabic(surah.ayahCount)} آية", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } })
}


