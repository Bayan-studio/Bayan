package com.bayan.studio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.DefaultSetting
import com.bayan.studio.data.QuranFonts
import com.bayan.studio.data.StudioDefaults
import com.bayan.studio.studio.ExportQuality

/** Every override can be canceled independently; existing projects are never rewritten. */
@Composable
fun DefaultSettingsScreen(vm: BayanViewModel, onBack: () -> Unit) {
    val settings = vm.defaultSettings
    val values = settings.effective()
    var choosingTranslation by rememberSaveable { mutableStateOf(false) }
    var choosingFont by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableStateOf(false) }
    fun change(setting: DefaultSetting, update: (StudioDefaults) -> StudioDefaults) {
        vm.setDefaultSettings(settings.withOverride(setting, update))
    }
    fun cancel(setting: DefaultSetting) { vm.setDefaultSettings(settings.cancelOverride(setting)) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("default-settings-screen")) {
        ReferenceHeader("الإعدادات الافتراضية", onBack = onBack)
        LazyColumn(Modifier.weight(1f).imePadding().testTag("default-settings-list"),
            contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            item { Text("تخص المشاريع الجديدة فقط. ألغِ تخصيص أي إعداد للعودة إلى قيمة التطبيق، أو أعد ضبطها جميعًا.", style = MaterialTheme.typography.bodySmall, color = Muted) }
            item {
                DefaultProperty(settings, DefaultSetting.RECITER, ::cancel) {
                    StudioProjectReciterButton(vm, values.reciterId, values.studioReciter) { id, edition ->
                        change(DefaultSetting.RECITER) { s -> s.copy(reciterId = id, studioReciter = edition) }
                    }
                    if (values.reciterId == null && values.studioReciter == null) {
                        Text("يُختار القارئ عند إنشاء كل مشروع.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    } else {
                        Text("يُتحقّق من توقيت كل كلمة في النطاق عند إنشاء المشروع.", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.BASMALAH, ::cancel) {
                    DefaultsToggle("إضافة البسملة في بداية السورة", values.includeBasmalah, "default-basmalah") {
                        change(DefaultSetting.BASMALAH) { s -> s.copy(includeBasmalah = it) }
                    }
                    Text("تُضاف بإطار وتلاوة مستقلين عند البدء من الآية الأولى، باستثناء الفاتحة والتوبة.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            item { Text("الترجمة", style = MaterialTheme.typography.titleMedium) }
            item {
                DefaultProperty(settings, DefaultSetting.TRANSLATION_ENABLED, ::cancel) {
                    DefaultsToggle("إظهار الترجمة في المشاريع الجديدة", values.translationEnabled, "default-translation-enabled") {
                        change(DefaultSetting.TRANSLATION_ENABLED) { s -> s.copy(translationEnabled = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.TRANSLATION_MODE, ::cancel) {
                    ChoiceDefaults(listOf("ayah" to "ترجمة الآية كاملة", "words" to "معاني الكلمات الظاهرة"), values.translationMode, "default-translation-mode") {
                        change(DefaultSetting.TRANSLATION_MODE) { s -> s.copy(translationMode = it) }
                    }
                    if (values.translationMode == "words") Text("يعرض المصدر معاني الكلمات الإنجليزية المرتبطة بمواضعها فقط.", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.TRANSLATION_RESOURCE, ::cancel) {
                    OutlinedButton(onClick = { choosingTranslation = true; if (vm.translationResources.isEmpty()) vm.loadTranslationResources() },
                        enabled = values.translationMode == "ayah", modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("default-translation")) {
                        Text(vm.translationResources.firstOrNull { it.id == values.translationResourceId }?.name ?: "اختيار اللغة والترجمة", Modifier.weight(1f))
                        Icon(Icons.Outlined.ExpandMore, null)
                    }
                }
            }
            item { Text("النص والتقسيم", style = MaterialTheme.typography.titleMedium) }
            item {
                DefaultProperty(settings, DefaultSetting.FONT, ::cancel) {
                    OutlinedButton(onClick = { choosingFont = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("default-font")) {
                        Text(QuranFonts.options.firstOrNull { it.id == values.fontId }?.label ?: "اختيار الخط", Modifier.weight(1f))
                        Icon(Icons.Outlined.ExpandMore, null)
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.FONT_SIZE, ::cancel) {
                    DefaultNumber("حجم النص", values.fontSize.toInt(), 12..120, "sp", "default-font-size") {
                        change(DefaultSetting.FONT_SIZE) { s -> s.copy(fontSize = it.toFloat()) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.WORD_LIMIT, ::cancel) {
                    DefaultsToggle("تفعيل حد الكلمات", values.wordLimitEnabled, "default-word-limit") {
                        change(DefaultSetting.WORD_LIMIT) { s -> s.copy(wordLimitEnabled = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.MAX_WORDS, ::cancel) {
                    DefaultNumber("الكلمات لكل إطار", values.maxWordsPerFrame, 1..100, "كلمة", "default-max-words", enabled = values.wordLimitEnabled) {
                        change(DefaultSetting.MAX_WORDS) { s -> s.copy(maxWordsPerFrame = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.MAX_LINES, ::cancel) {
                    DefaultNumber("حد الأسطر · ٠ بلا حد", values.maxLines, 0..12, "سطر", "default-max-lines") {
                        change(DefaultSetting.MAX_LINES) { s -> s.copy(maxLines = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.AUTO_FIT, ::cancel) {
                    DefaultsToggle("تصغير النص تلقائيًا ليلائم حد الأسطر", values.autoFitText, "default-auto-fit") {
                        change(DefaultSetting.AUTO_FIT) { s -> s.copy(autoFitText = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.VERSE_NUMBER, ::cancel) {
                    ChoiceDefaults(listOf("auto" to "تلقائي", "ornament" to "مزخرف", "plain" to "بسيط", "parentheses" to "قوسان", "none" to "بلا رقم"),
                        values.verseNumberStyle, "default-verse-number") { change(DefaultSetting.VERSE_NUMBER) { s -> s.copy(verseNumberStyle = it) } }
                }
            }
            item { Text("التوقيت والجودة", style = MaterialTheme.typography.titleMedium) }
            item {
                DefaultProperty(settings, DefaultSetting.SILENCE, ::cancel) {
                    DefaultsToggle("احترام مواضع السكوت من المصدر", values.splitAtSilence, "default-source-silence") {
                        change(DefaultSetting.SILENCE) { s -> s.copy(splitAtSilence = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.PREVIEW_RESOLUTION, ::cancel) {
                    ResolutionDefaults(listOf(360, 720, 1080), values.previewResolution, "default-preview-resolution") {
                        change(DefaultSetting.PREVIEW_RESOLUTION) { s -> s.copy(previewResolution = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.EXPORT_RESOLUTION, ::cancel) {
                    ResolutionDefaults(ExportQuality.resolutions, values.exportResolution, "default-export-resolution") {
                        change(DefaultSetting.EXPORT_RESOLUTION) { s -> s.copy(exportResolution = it) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.EXPORT_FRAME_RATE, ::cancel) {
                    ResolutionDefaults(ExportQuality.frameRates, values.exportFrameRate, "default-export-frame-rate", frameRate = true) {
                        change(DefaultSetting.EXPORT_FRAME_RATE) { s -> s.copy(exportFrameRate = it) }
                    }
                }
            }
            item { Text("الحجم المتوقع يعتمد على مدة الفيديو والدقة ومعدل الإطارات والصوت. يتوقف التصدير على دعم الجهاز ويظهر تقديره في إعدادات المشروع.", style = MaterialTheme.typography.bodySmall, color = Muted) }
            item {
                DefaultProperty(settings, DefaultSetting.LEAD_IN, ::cancel) {
                    DefaultNumber("قبل بداية التلاوة", (values.leadInMs / 1000).toInt(), 0..10, "ث", "default-lead-in") {
                        change(DefaultSetting.LEAD_IN) { s -> s.copy(leadInMs = it * 1000L) }
                    }
                }
            }
            item {
                DefaultProperty(settings, DefaultSetting.TAIL_OUT, ::cancel) {
                    DefaultNumber("بعد نهاية التلاوة", (values.tailOutMs / 1000).toInt(), 0..10, "ث", "default-tail-out") {
                        change(DefaultSetting.TAIL_OUT) { s -> s.copy(tailOutMs = it * 1000L) }
                    }
                }
            }
            item {
                OutlinedButton(onClick = { reset = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reset-default-settings")) { Text("إعادة الإعدادات الافتراضية") }
            }
        }
    }
    if (choosingTranslation) LanguageTranslationPicker(vm.translationResources, values.translationResourceId, vm.translationsLoading, vm.translationError, vm::loadTranslationResources,
        onSelect = { resource ->
            vm.setDefaultSettings(settings.withOverride(DefaultSetting.TRANSLATION_RESOURCE) { it.copy(translationResourceId = resource) }
                .withOverride(DefaultSetting.TRANSLATION_ENABLED) { it.copy(translationEnabled = true) })
            choosingTranslation = false
        }, onDismiss = { choosingTranslation = false })
    if (choosingFont) AlertDialog(onDismissRequest = { choosingFont = false }, title = { Text("الخط الافتراضي") }, text = {
        LazyColumn {
            items(QuranFonts.options, key = { it.id }) { option ->
                TextButton(onClick = { change(DefaultSetting.FONT) { it.copy(fontId = option.id) }; choosingFont = false },
                    enabled = QuranFonts.unavailableReason(option.id) == null, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(option.label)
                        QuranFonts.unavailableReason(option.id)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { choosingFont = false }) { Text("إغلاق") } })
    if (reset) AlertDialog(onDismissRequest = { reset = false }, title = { Text("إعادة الإعدادات؟") },
        text = { Text("تُلغى جميع التخصيصات للمشاريع الجديدة. لا تتغير المشاريع المحفوظة.") },
        confirmButton = { TextButton(onClick = { vm.setDefaultSettings(StudioDefaults()); reset = false }) { Text("إعادة الضبط") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("إلغاء") } })
}

@Composable
private fun DefaultProperty(settings: StudioDefaults, setting: DefaultSetting, onCancel: (DefaultSetting) -> Unit, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(setting.label, style = MaterialTheme.typography.titleSmall)
                Text(if (settings.isActive(setting)) "تخصيص للمشاريع الجديدة" else "قيمة التطبيق", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
            TextButton(onClick = { onCancel(setting) }, enabled = settings.isActive(setting),
                modifier = Modifier.heightIn(min = 48.dp).testTag("cancel-default-${setting.storageKey}")
                    .semantics { contentDescription = "إلغاء تخصيص ${setting.label} الافتراضي" }) { Text("إلغاء التخصيص") }
        }
        content()
    }
}

@Composable
private fun DefaultsToggle(label: String, value: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(value, onChange, modifier = Modifier.testTag(tag).semantics { contentDescription = label })
    }
}

@Composable
private fun DefaultNumber(label: String, value: Int, range: IntRange, unit: String, tag: String, enabled: Boolean = true, onApply: (Int) -> Unit) {
    var input by remember(value) { mutableStateOf(value.toString()) }
    val parsed = input.map { if (it in '٠'..'٩') '0' + (it - '٠') else it }.joinToString("").toIntOrNull()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(input, { input = it }, label = { Text("$label ($unit)") }, enabled = enabled, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f).testTag(tag))
        OutlinedButton(onClick = { parsed?.takeIf { it in range }?.let(onApply) }, enabled = enabled && parsed != null && parsed in range,
            modifier = Modifier.heightIn(min = 48.dp).testTag("apply-$tag")) { Text("تطبيق") }
    }
}

@Composable
private fun ResolutionDefaults(values: List<Int>, selected: Int, tag: String, frameRate: Boolean = false, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag(tag)) {
            items(values) { value ->
                FilterChip(selected == value, { onSelect(value) }, { Text(if (frameRate) "${arabic(value)} إطار/ث" else ExportQuality.resolutionLabel(value)) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-$value"))
            }
        }
        if (selected !in values) Text("الاختيار المحفوظ: ${ExportQuality.resolutionLabel(selected)}", style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun ChoiceDefaults(values: List<Pair<String, String>>, selected: String, tag: String, onSelect: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag(tag)) {
        items(values) { (value, label) ->
            FilterChip(selected == value, { onSelect(value) }, { Text(label) }, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-$value"))
        }
    }
}
