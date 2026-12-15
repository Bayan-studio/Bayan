package com.bayan.studio.ui

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import com.bayan.studio.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun EditorBackgroundControls(project: StudioProject, onSettings: (BackgroundSettings) -> Unit) {
    val settings = project.backgroundSettings
    val context = LocalContext.current
    var sourceDuration by remember(project.backgroundVideoUri) { mutableStateOf<Long?>(null) }
    var metadataError by remember(project.backgroundVideoUri) { mutableStateOf<String?>(null) }
    LaunchedEffect(project.backgroundVideoUri) {
        project.backgroundVideoUri?.let { uri ->
            val result = withContext(Dispatchers.IO) { runCatching {
                val reader = MediaMetadataRetriever()
                try { reader.setDataSource(context, uri.toUri()); reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()?.takeIf { it > 0 } ?: error("duration") }
                finally { reader.release() }
            } }
            sourceDuration = result.getOrNull()
            metadataError = if (result.isFailure) "تعذّر قراءة مدة الفيديو. اختر ملفًا صالحًا أو امنح التطبيق الوصول إليه." else null
        }
    }
    var left by remember(settings.cropLeft) { mutableStateOf(percent(settings.cropLeft)) }
    var top by remember(settings.cropTop) { mutableStateOf(percent(settings.cropTop)) }
    var right by remember(settings.cropRight) { mutableStateOf(percent(settings.cropRight)) }
    var bottom by remember(settings.cropBottom) { mutableStateOf(percent(settings.cropBottom)) }
    var scale by remember(settings.scale) { mutableStateOf(percent(settings.scale)) }
    var x by remember(settings.offsetX) { mutableStateOf(percent(settings.offsetX)) }
    var y by remember(settings.offsetY) { mutableStateOf(percent(settings.offsetY)) }
    var error by remember { mutableStateOf<String?>(null) }
    Text("ملاءمة الخلفية", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(settings.fit == "cover", { onSettings(settings.copy(fit = "cover")) }, { Text("ملء الإطار") }, modifier = Modifier.heightIn(min = 48.dp))
        FilterChip(settings.fit == "contain", { onSettings(settings.copy(fit = "contain")) }, { Text("كامل الوسيط") }, modifier = Modifier.heightIn(min = 48.dp))
    }
    Text("حدود القص من المصدر (%)", style = MaterialTheme.typography.titleSmall)
    Text("اليسار والأعلى نقطة البداية، واليمين والأسفل نقطة النهاية. الاتجاهات هنا تخص الصورة الأصلية.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorNumberField("يسار %", left, { left = it }, Modifier.weight(1f), "background-crop-left")
        EditorNumberField("يمين %", right, { right = it }, Modifier.weight(1f), "background-crop-right")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorNumberField("أعلى %", top, { top = it }, Modifier.weight(1f), "background-crop-top")
        EditorNumberField("أسفل %", bottom, { bottom = it }, Modifier.weight(1f), "background-crop-bottom")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorNumberField("تكبير %", scale, { scale = it }, Modifier.weight(1f), "background-scale")
        EditorNumberField("X %", x, { x = it }, Modifier.weight(1f), "background-offset-x")
        EditorNumberField("Y %", y, { y = it }, Modifier.weight(1f), "background-offset-y")
    }
    Button(onClick = {
        val l = decimal(left)?.div(100); val t = decimal(top)?.div(100)
        val r = decimal(right)?.div(100); val b = decimal(bottom)?.div(100)
        val s = decimal(scale)?.div(100); val ox = decimal(x)?.div(100); val oy = decimal(y)?.div(100)
        if (l == null || t == null || r == null || b == null || s == null || ox == null || oy == null || l !in 0f..1f || t !in 0f..1f || r !in 0f..1f || b !in 0f..1f || r - l < .01f || b - t < .01f || s !in .25f..5f || ox !in -2f..2f || oy !in -2f..2f) {
            error = "القص بين ٠ و١٠٠ بعرض وارتفاع ١٪ على الأقل، والتكبير ٢٥–٥٠٠٪ والموضع بين ‎−٢٠٠ و٢٠٠٪."
        } else { error = null; onSettings(settings.copy(cropLeft = l, cropTop = t, cropRight = r, cropBottom = b, scale = s, offsetX = ox, offsetY = oy)) }
    }, modifier = Modifier.fillMaxWidth().testTag("apply-background-geometry")) { Text("تطبيق القص والموضع") }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { onSettings(settings.copy(rotationDegrees = (settings.rotationDegrees + 90) % 360)) }) {
            Icon(Icons.Outlined.RotateRight, null); Spacer(Modifier.width(4.dp)); Text("دوران ${arabic(settings.rotationDegrees)}°")
        }
        Spacer(Modifier.weight(1f))
        Text("انعكاس أفقي", style = MaterialTheme.typography.bodySmall)
        Switch(settings.mirrorX, { onSettings(settings.copy(mirrorX = it)) }, Modifier.semantics { contentDescription = "انعكاس الخلفية أفقيًا" })
    }
    TextButton(onClick = { onSettings(BackgroundSettings()) }) { Icon(Icons.Outlined.Refresh, null); Text("إعادة ضبط الخلفية") }
    if (project.backgroundVideoUri != null) {
        HorizontalDivider()
        Text("المقطع المستخدم من الفيديو", style = MaterialTheme.typography.titleMedium)
        val maximum = sourceDuration
        if (maximum != null) {
            Text("مدة المصدر: ${seconds(maximum)} ثانية", style = MaterialTheme.typography.bodySmall)
            var sourceIn by remember(settings.videoStartMs) { mutableStateOf(seconds(settings.videoStartMs)) }
            var sourceOut by remember(settings.videoEndMs, maximum) { mutableStateOf(seconds(settings.videoEndMs ?: maximum)) }
            var clipError by remember { mutableStateOf<String?>(null) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EditorNumberField("البداية (ث)", sourceIn, { sourceIn = it }, Modifier.weight(1f), "background-video-in")
                EditorNumberField("النهاية (ث)", sourceOut, { sourceOut = it }, Modifier.weight(1f), "background-video-out")
            }
            OutlinedButton(onClick = {
                val a = decimal(sourceIn)?.times(1000)?.toLong(); val b = decimal(sourceOut)?.times(1000)?.toLong()
                if (a == null || b == null || a < 0 || b <= a || b > maximum) clipError = "اختر بداية ونهاية ضمن مدة الملف، والنهاية بعد البداية."
                else { clipError = null; onSettings(settings.copy(videoStartMs = a, videoEndMs = b)) }
            }, Modifier.fillMaxWidth().testTag("apply-background-video-trim")) { Text("تطبيق قص الفيديو") }
            clipError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } else if (metadataError == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        metadataError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        EditorToggle("تكرار الفيديو داخل المشهد", settings.videoLoop, { onSettings(settings.copy(videoLoop = it)) }, "background-video-loop")
        EditorToggle("كتم صوت فيديو الخلفية", settings.videoMuted, { onSettings(settings.copy(videoMuted = it)) }, "background-video-muted")
        EditorValueSlider("صوت الخلفية", settings.videoVolume * 100, 0f..100f, "%", { onSettings(settings.copy(videoVolume = it / 100)) }, "background-video-volume")
        if (settings.videoMuted) Text("الصوت مكتوم؛ ألغِ الكتم لسماع المستوى المحدد.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun EditorTextEffects(vm: BayanViewModel, project: StudioProject) {
    val ayah = vm.selectedEffectAyah
    val effects = project.verseEffects[ayah] ?: project.textEffects
    Text(if (ayah == 0) "مؤثرات البسملة المحددة" else "مؤثرات الآية ${arabic(ayah)}", style = MaterialTheme.typography.titleMedium)
    Text("التعديل يخص الآية المحددة. زر التطبيق المجاور يعمّم الخاصية فقط.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    EditorValueSlider("تلاشي الدخول", effects.fadeInMs.toFloat(), 0f..2000f, "ms", { vm.setSelectedVerseEffects(effects.copy(fadeInMs = it.toLong())) }, "effect-fade-in")
    EditorApplyEffectAll("تلاشي الدخول", "fadeInMs", vm)
    EditorValueSlider("تلاشي الخروج", effects.fadeOutMs.toFloat(), 0f..2000f, "ms", { vm.setSelectedVerseEffects(effects.copy(fadeOutMs = it.toLong())) }, "effect-fade-out")
    EditorApplyEffectAll("تلاشي الخروج", "fadeOutMs", vm)
    EditorValueSlider("سمك حدود النص", effects.strokeWidth, 0f..8f, "px", { vm.setSelectedVerseEffects(effects.copy(strokeWidth = it)) }, "effect-outline")
    EditorApplyEffectAll("سمك الحدود", "strokeWidth", vm)
    EditorColorChoice("لون الحدود", effects.strokeColor, "effect-stroke-color") { vm.setSelectedVerseEffects(effects.copy(strokeColor = it)) }
    EditorApplyEffectAll("لون الحدود", "strokeColor", vm)
    EditorValueSlider("نعومة الظل", effects.shadowRadius, 0f..16f, "px", { vm.setSelectedVerseEffects(effects.copy(shadowRadius = it)) }, "effect-shadow")
    EditorApplyEffectAll("نعومة الظل", "shadowRadius", vm)
    EditorValueSlider("إزاحة الظل أفقيًا", effects.shadowDx, -40f..40f, "px", { vm.setSelectedVerseEffects(effects.copy(shadowDx = it)) }, "effect-shadow-dx")
    EditorApplyEffectAll("إزاحة الظل أفقيًا", "shadowDx", vm)
    EditorValueSlider("إزاحة الظل رأسيًا", effects.shadowDy, -40f..40f, "px", { vm.setSelectedVerseEffects(effects.copy(shadowDy = it)) }, "effect-shadow-dy")
    EditorApplyEffectAll("إزاحة الظل رأسيًا", "shadowDy", vm)
    EditorColorChoice("لون الظل", effects.shadowColor, "effect-shadow-color") { vm.setSelectedVerseEffects(effects.copy(shadowColor = it)) }
    EditorApplyEffectAll("لون الظل", "shadowColor", vm)
    Text("حركة الدخول", style = MaterialTheme.typography.titleSmall)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(listOf("none" to "بدون", "slideUp" to "صعود", "zoomIn" to "تكبير")) { (value, label) ->
            FilterChip(effects.entrance == value, { vm.setSelectedVerseEffects(effects.copy(entrance = value)) }, { Text(label) }, modifier = Modifier.heightIn(min = 48.dp).testTag("effect-entrance-$value"))
        }
    }
    EditorApplyEffectAll("نوع حركة الدخول", "entrance", vm)
    if (effects.entrance != "none") {
        EditorValueSlider("مدة الحركة", effects.entranceDurationMs.toFloat(), 100f..2000f, "ms", { vm.setSelectedVerseEffects(effects.copy(entranceDurationMs = it.toLong())) }, "effect-entrance-duration")
        EditorApplyEffectAll("مدة الحركة", "entranceDurationMs", vm)
    }
    OutlinedButton(onClick = vm::applySelectedEffectsToAll, modifier = Modifier.fillMaxWidth().testTag("apply-effects-to-all")) { Text("تطبيق مؤثرات الآية على كل الآيات") }
    TextButton(onClick = { vm.setSelectedVerseEffects(TextEffects()) }) { Text("إزالة مؤثرات الآية المحددة") }
}

@Composable
internal fun EditorTranslationControls(vm: BayanViewModel, project: StudioProject) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val style = vm.selectedVerseStyle
    EditorScopeHeading(vm, "الترجمة")
    EditorToggle("إظهار الترجمة", style.translationEnabled, { enabled ->
        vm.updateSelectedStyle(style.copy(translationEnabled = enabled))
        if (enabled && vm.translationResources.isEmpty()) vm.loadTranslationResources()
    }, "translation-enabled")
    EditorApplyAll("إظهار الترجمة", "translationEnabled", vm)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(style.translationMode == "ayah", { vm.updateSelectedStyle(style.copy(translationMode = "ayah")) }, { Text("ترجمة الآية") }, modifier = Modifier.heightIn(min = 48.dp))
        FilterChip(style.translationMode == "words", { vm.updateSelectedStyle(style.copy(translationMode = "words", translationEnabled = true)) }, { Text("الكلمات الظاهرة") }, modifier = Modifier.heightIn(min = 48.dp).testTag("word-translation-mode"))
    }
    EditorApplyAll("نمط الترجمة", "translationMode", vm)
    if (style.translationMode == "words") {
        Text("معاني كلمات Quran.com · الإنجليزية", style = MaterialTheme.typography.titleSmall)
        Text("تتبع معاني الكلمات الظاهرة بارتباطها الأصلي. ترجمات الآيات المنشورة لا تتضمن محاذاة لكل كلمة، لذلك لا يُخمَّن تقسيمها.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        OutlinedButton(onClick = { choosing = true; if (vm.translationResources.isEmpty()) vm.loadTranslationResources() }, modifier = Modifier.fillMaxWidth().testTag("choose-translation")) {
            Text(vm.translationResources.firstOrNull { it.id == style.translationResourceId }?.name ?: "اختيار لغة الترجمة وموردها")
        }
        EditorApplyAll("مورد الترجمة", "translationResourceId", vm)
    }
    if (vm.translationsLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    vm.translationError?.let { error -> Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall); TextButton(onClick = vm::loadTranslationResources) { Text("إعادة تحميل الترجمات") } }
    if (style.translationEnabled) {
        EditorValueSlider("حجم الترجمة", style.translationFontSize, 10f..36f, "sp", { vm.updateSelectedStyle(style.copy(translationFontSize = it)) }, "translation-font-size")
        EditorApplyAll("حجم الترجمة", "translationSize", vm)
        EditorColorChoice("لون الترجمة", style.translationColor, "translation-color") { vm.updateSelectedStyle(style.copy(translationColor = it)) }
        EditorApplyAll("لون الترجمة", "translationColor", vm)
    }
    EditorMetadataControls(vm, project)
    if (choosing) LanguageTranslationPicker(vm.translationResources, style.translationResourceId,
        vm.translationsLoading, vm.translationError, vm::loadTranslationResources,
        onSelect = { id -> vm.updateSelectedStyle(style.copy(translationResourceId = id, translationMode = "ayah", translationEnabled = true)); choosing = false },
        onDismiss = { choosing = false })
}

/** Language is selected first; resource IDs are never conflated across language groups. */
@Composable
internal fun LanguageTranslationPicker(resources: List<QuranTranslationResource>, selectedId: Int?, loading: Boolean,
    error: String?, onRetry: () -> Unit, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val languages = remember(resources) { resources.map { it.language }.distinct().sortedBy { translationLanguageName(it) } }
    val shownLanguages = languages.filter { name ->
        query.isBlank() || name.contains(query,true) || translationLanguageName(name).contains(query,true) || resources.any { it.language == name && it.name.contains(query,true) }
    }
    Dialog(onDismissRequest = { if (language != null) { language = null; query = "" } else onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(.94f).fillMaxHeight(.84f)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(language?.let(::translationLanguageName) ?: "اختيار لغة الترجمة", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (language != null) IconButton(onClick = { language = null; query = "" }, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "العودة إلى اللغات") }
                }
                Text(if (language == null) "اختر اللغة ثم مورد الترجمة من Quran.com" else "ترجمات Quran.com المتاحة لهذه اللغة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { query = it }, label = { Text(if (language == null) "البحث باللغة أو المترجم" else "البحث باسم المترجم") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("translation-search"))
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("translation-picker-loading"))
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onRetry, modifier = Modifier.testTag("translation-picker-retry")) { Text("إعادة المحاولة") }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag(if (language == null) "translation-language-list" else "translation-picker-list")) {
                    if (language == null) {
                        items(shownLanguages, key = { it }) { item ->
                            Surface(onClick = { language = item; query = "" }, modifier = Modifier.fillMaxWidth().testTag("translation-language-$item"), color = MaterialTheme.colorScheme.surface) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) { Text(translationLanguageName(item), style = MaterialTheme.typography.bodyLarge); if (translationLanguageName(item) != item) Text(item, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                    Text("${arabic(resources.count { it.language == item })}", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (resources.isNotEmpty() && shownLanguages.isEmpty()) item { Text("لا توجد لغة مطابقة لهذا البحث.", Modifier.padding(vertical = 20.dp)) }
                    } else {
                        val filtered = resources.filter { it.language == language && it.name.contains(query,true) }
                        items(filtered, key = { it.id }) { resource ->
                            TextButton(onClick = { onSelect(resource.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("translation-resource-${resource.id}")) {
                                Text(resource.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                if (resource.id == selectedId) Text("محددة", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (filtered.isEmpty()) item { Text("لا توجد ترجمة مطابقة لهذا البحث.", Modifier.padding(vertical = 20.dp)) }
                    }
                    if (resources.isEmpty() && !loading) item { Text("لم تتوفر موارد الترجمة. أعد المحاولة مع اتصال بالإنترنت.", Modifier.padding(vertical = 20.dp)) }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) { Text("إغلاق") }
            }
        }
    }
}

private fun translationLanguageName(language: String): String = when (language.lowercase()) {
    "arabic" -> "العربية"; "english" -> "الإنجليزية"; "french" -> "الفرنسية"; "urdu" -> "الأردية"
    "turkish" -> "التركية"; "indonesian" -> "الإندونيسية"; "bengali" -> "البنغالية"; "german" -> "الألمانية"
    "russian" -> "الروسية"; "persian" -> "الفارسية"; "spanish" -> "الإسبانية"; "malay" -> "الملايوية"
    "hindi" -> "الهندية"; "tamil" -> "التاميلية"; "swahili" -> "السواحيلية"; "chinese" -> "الصينية"
    else -> language
}

@Composable
internal fun EditorScopeHeading(vm: BayanViewModel, title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Text(if (vm.selectedEffectAyah == 0) "التعديل على البسملة المحددة" else "التعديل على الآية ${arabic(vm.selectedEffectAyah)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun EditorApplyAll(label: String, property: String, vm: BayanViewModel) {
    TextButton(onClick = { vm.applySelectedStyleToAll(property) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("apply-$property-to-all")) {
        Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("تطبيق $label على الكل")
    }
}

@Composable
private fun EditorApplyEffectAll(label: String, property: String, vm: BayanViewModel) {
    TextButton(onClick = { vm.applySelectedEffectToAll(property) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("apply-effect-$property-to-all")) {
        Icon(Icons.Outlined.ContentCopy, null); Spacer(Modifier.width(8.dp)); Text("تطبيق $label على الكل")
    }
}

@Composable
internal fun EditorToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String = label, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked, onChange, enabled = enabled, modifier = Modifier.testTag(tag).semantics { contentDescription = label })
    }
}

@Composable
internal fun EditorValueSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: String, onCommit: (Float) -> Unit, tag: String) {
    var draft by remember(value) { mutableFloatStateOf(value.coerceIn(range)) }
    var input by remember(value) { mutableStateOf(formatNumber(value)) }
    Text("$label · ${formatNumber(draft)} $unit", style = MaterialTheme.typography.titleSmall)
    Slider(draft, { draft = it; input = formatNumber(it) }, valueRange = range,
        onValueChangeFinished = { onCommit(draft) }, modifier = Modifier.testTag(tag).semantics { contentDescription = label })
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorNumberField("$label ($unit)", input, { input = it }, Modifier.weight(1f), "$tag-input")
        OutlinedButton(onClick = { decimal(input)?.takeIf { it in range }?.let(onCommit) }, enabled = decimal(input)?.let { it in range } == true, modifier = Modifier.testTag("apply-$tag")) { Text("تطبيق") }
    }
}

@Composable
internal fun EditorColorChoice(label: String, selected: Long, tag: String = label, onSelect: (Long) -> Unit) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(listOf(0xFF000000L to "أسود", 0xFFFFFFFFL to "أبيض", 0xFFF8F3E8L to "عاجي", 0xFFE7CC87L to "ذهبي")) { (color, name) ->
            FilterChip(selected == color, { onSelect(color) }, { Text(name) }, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-${color.toString(16)}"))
        }
    }
}

@Composable
private fun EditorNumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, tag: String = label) {
    OutlinedTextField(value, onChange, label = { Text(label) }, modifier = modifier.testTag(tag), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
private fun decimal(value: String): Float? = value.map { if (it in '٠'..'٩') '0' + (it - '٠') else if (it == '٫') '.' else it }.joinToString("").toFloatOrNull()?.takeIf { it.isFinite() }
private fun percent(value: Float) = formatNumber(value * 100)
private fun formatNumber(value: Float) = String.format(Locale.US, "%.1f", value).removeSuffix(".0")
private fun seconds(ms: Long) = String.format(Locale.US, "%.3f", ms / 1000.0).trimEnd('0').trimEnd('.')
