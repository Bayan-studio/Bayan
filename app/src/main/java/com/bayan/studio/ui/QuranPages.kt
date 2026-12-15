package com.bayan.studio.ui

import android.content.Intent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.Surah
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val juzNames = listOf("الأول", "الثاني", "الثالث", "الرابع", "الخامس", "السادس", "السابع", "الثامن", "التاسع", "العاشر", "الحادي عشر", "الثاني عشر", "الثالث عشر", "الرابع عشر", "الخامس عشر", "السادس عشر", "السابع عشر", "الثامن عشر", "التاسع عشر", "العشرون", "الحادي والعشرون", "الثاني والعشرون", "الثالث والعشرون", "الرابع والعشرون", "الخامس والعشرون", "السادس والعشرون", "السابع والعشرون", "الثامن والعشرون", "التاسع والعشرون", "الثلاثون")

@Composable
fun ReferenceHeader(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Surface(color = ReferenceHeaderBackground, contentColor = ReferenceHeaderContent) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(4.dp).semantics { heading() })
            actions()
            if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "رجوع") }
        }
    }
}

@Composable
fun QuranIndexScreen(
    vm: BayanViewModel,
    repo: QuranRepository,
    onSelectSurah: (JuzSurahRange) -> Unit,
    onListen: (chapterId: Int) -> Unit,
    onChooseDefaultReader: () -> Unit,
) {
    val library = remember(repo) { QuranLibrary(repo) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var expandedJuz by rememberSaveable { mutableIntStateOf(0) }
    var selectedSurahId by rememberSaveable { mutableIntStateOf(0) }
    var juzLoaded by remember(repo) { mutableStateOf(false) }
    var juzError by remember(repo) { mutableStateOf(false) }
    var juzRetry by remember(repo) { mutableIntStateOf(0) }
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val surahList = rememberLazyListState()
    val juzList = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val search = normalizeIndexSearch(query)
    LaunchedEffect(repo, tab, juzRetry) {
        if (tab != 1 || juzLoaded) return@LaunchedEffect
        juzError = false
        try {
            repo.initializeJuz()
            juzLoaded = true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            juzError = true
        }
    }
    val filtered = remember(library.surahs, search) { library.surahs.filter { it.matchesSearch(search) } }
    fun updateQuery(value: String) {
        if (query == value) return
        query = value
        val currentList = if (tab == 0) surahList else juzList
        scope.launch { currentList.scrollToItem(0) }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("quran-index")) {
        ReferenceHeader("الفهرس", actions = {
            IconButton(onClick = onChooseDefaultReader) {
                Icon(Icons.Outlined.Headphones, "قارئ الفهرس الافتراضي")
            }
            IconButton(onClick = { searching = !searching; if (!searching) updateQuery("") }) {
                Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, if (searching) "إغلاق البحث" else "بحث في السور والأجزاء")
            }
        })
        Row(Modifier.fillMaxWidth().background(ReferenceHeaderBackground)) {
            listOf("السور", "الأجزاء").forEachIndexed { index, label ->
                Column(Modifier.weight(1f).selectable(selected = tab == index, role = Role.Tab, onClick = { tab = index }).testTag("index-tab-$index")) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(12.dp), contentAlignment = Alignment.Center) {
                        Text(label, color = if (tab == index) ReferenceHeaderContent else ReferenceHeaderContent.copy(alpha = .7f), style = MaterialTheme.typography.titleMedium)
                    }
                    Box(Modifier.fillMaxWidth().height(3.dp).background(if (tab == index) ReferenceHeaderContent else ReferenceHeaderBackground))
                }
            }
        }
        if (searching) OutlinedTextField(query, ::updateQuery, label = { Text(if (tab == 0) "اسم السورة أو رقمها" else "رقم الجزء أو اسمه") },
            modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("surah-search"), singleLine = true)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("index-list"), state = if (tab == 0) surahList else juzList) {
            if (tab == 0) {
                items(filtered, key = { "surah-${it.id}" }) { surah ->
                    SurahIndexRow(surah, library.surahPage(surah.id)) {
                        keyboard?.hide()
                        selectedSurahId = surah.id
                    }
                }
                if (filtered.isEmpty()) item { Text("لا توجد سورة مطابقة. جرّب اسمًا آخر.", Modifier.padding(24.dp), color = Muted) }
            } else if (!juzLoaded) {
                item {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (juzError) {
                            Text("تعذّر تحميل فهرس الأجزاء. تحقق من الاتصال.", color = Muted)
                            TextButton(onClick = { juzError = false; juzRetry++ }) { Text("إعادة المحاولة") }
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("جارٍ تحميل فهرس الأجزاء…", color = Muted)
                        }
                    }
                }
            } else {
                val matching = (1..30).filter { search.isBlank() || normalizeIndexSearch(juzNames[it - 1]).contains(search) || it.toString() == search }
                items(matching, key = { "juz-$it" }) { juz ->
                    val first = library.juzStart(juz)
                    Surface(onClick = { expandedJuz=if(expandedJuz==juz)0 else juz }, color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth().testTag("juz-row-$juz").semantics { stateDescription=if(expandedJuz==juz)"مفتوح" else "مطوي" }) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${arabic(juz)}.  الجزء ${juzNames[juz - 1]}", color = ReferenceTitleColor, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(end = 12.dp))
                            Text("صفحة ${arabic(first.page)}", color = Muted)
                            Spacer(Modifier.width(8.dp))
                            Icon(if(expandedJuz==juz)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null,tint=ReferenceGreen)
                        }
                    }
                    if(expandedJuz==juz) Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(start=24.dp,end=24.dp,bottom=12.dp)) {
                        library.juzSurahs(juz).forEach { entry ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                                .testTag("juz-$juz-surah-${entry.surah.id}"),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                    Text("سورة ${entry.surah.name}", style = MaterialTheme.typography.bodyLarge)
                                    Text("من ${arabic(entry.startAyah)} إلى ${arabic(entry.endAyah)}",
                                        style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                                TextButton(onClick = { keyboard?.hide(); onSelectSurah(entry) },
                                    modifier = Modifier.testTag("juz-create-$juz-${entry.surah.id}")) {
                                    Icon(ReferenceIcons.Studio, null, Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("إنشاء مشروع")
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = Line)
                }
                if (matching.isEmpty()) item { Text("لا يوجد جزء مطابق للبحث.", Modifier.padding(24.dp), color = Muted) }
            }
            item {
                TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, QuranRepository.SOURCE_URL.toUri())) }.onFailure { vm.message = "تعذّر فتح مصدر النص." } }, modifier = Modifier.fillMaxWidth()) { Text("البيانات مباشرة من Quran.com", color = ReferenceGreen) }
            }
        }
    }
    library.surahs.firstOrNull { it.id == selectedSurahId }?.let { surah ->
        SurahActionsDialog(
            surah = surah,
            onDismiss = { selectedSurahId = 0 },
            onOpenStudio = {
                selectedSurahId = 0
                onSelectSurah(JuzSurahRange(surah, 1, surah.ayahCount))
            },
            onListen = {
                selectedSurahId = 0
                onListen(surah.id)
            },
        )
    }
}

@Composable
private fun SurahActionsDialog(
    surah: Surah,
    onDismiss: () -> Unit,
    onOpenStudio: () -> Unit,
    onListen: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("سورة ${surah.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenStudio,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("index-open-studio"),
                ) {
                    Icon(ReferenceIcons.Studio, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("إنشاء مشروع في الاستوديو", Modifier.weight(1f))
                }
                FilledTonalButton(
                    onClick = onListen,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("index-listen-in-player"),
                ) {
                    Icon(Icons.Outlined.Headphones, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("الاستماع في المشغّل", Modifier.weight(1f))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SurahIndexRow(surah: Surah, page: Int, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()
        .testTag("surah-row-${surah.id}")
        .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onClick,
            onLongClickLabel = "عرض خيارات سورة ${surah.name}")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${arabic(surah.id)}.  سورة ${surah.name}", color = ReferenceTitleColor, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).padding(end = 12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text("صفحة ${arabic(page)}", color = Muted)
                Text("${arabic(surah.ayahCount)} آيات", color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    HorizontalDivider(color = Line)
}

internal fun Surah.matchesSearch(term: String): Boolean =
    term.isBlank() || normalizeIndexSearch(name).contains(term) ||
        englishName.contains(term, ignoreCase = true) || id.toString() == term

internal fun normalizeIndexSearch(value: String): String = value.lowercase().trim()
    .replace(Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]"), "")
    .map { when (it) { 'أ','إ','آ','ٱ' -> 'ا'; 'ى' -> 'ي'; 'ة' -> 'ه'; in '٠'..'٩' -> '0' + (it - '٠'); else -> it } }.joinToString("")
