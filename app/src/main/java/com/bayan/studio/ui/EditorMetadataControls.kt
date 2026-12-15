package com.bayan.studio.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.MetadataDisplay
import com.bayan.studio.data.StudioProject

/** Source labels are read-only; visibility and layout are explicit project-wide rendering preferences. */
@Composable
internal fun EditorMetadataControls(vm: BayanViewModel, project: StudioProject) {
    val metadata = project.metadataDisplay
    fun update(value: MetadataDisplay) { vm.updateProject(project.copy(metadataDisplay = value)) }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("بيانات المشهد · المشروع كله", style = MaterialTheme.typography.titleMedium)
    listOf(
        Triple("اسم السورة", metadata.showSurah, { v: Boolean -> metadata.copy(showSurah = v) }),
        Triple("رقم الآية", metadata.showAyah, { v: Boolean -> metadata.copy(showAyah = v) }),
        Triple("الصفحة", metadata.showPage, { v: Boolean -> metadata.copy(showPage = v) }),
        Triple("الجزء", metadata.showJuz, { v: Boolean -> metadata.copy(showJuz = v) }),
        Triple("الحزب", metadata.showHizb, { v: Boolean -> metadata.copy(showHizb = v) }),
        Triple("ربع الحزب", metadata.showRub, { v: Boolean -> metadata.copy(showRub = v) }),
        Triple("الركوع", metadata.showRuku, { v: Boolean -> metadata.copy(showRuku = v) }),
        Triple("المنزل", metadata.showManzil, { v: Boolean -> metadata.copy(showManzil = v) }),
        Triple("مرجع الترجمة", metadata.showTranslationReference, { v: Boolean -> metadata.copy(showTranslationReference = v) }),
    ).forEach { (title, checked, change) -> EditorToggle(title, checked, { update(change(it)) }) }
    Text("تظهر بيانات المصدر المتاحة فقط. إعدادات هذا القسم مشتركة بين آيات المشروع.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

    EditorToggle("إظهار اسم القارئ", metadata.showReciter, { update(metadata.copy(showReciter = it)) }, "metadata-show-reciter")
    if (metadata.showReciter) {
        Text(project.reciterDisplayName.ifBlank { "اسم القارئ غير متاح بعد." }, style = MaterialTheme.typography.bodyLarge)
        if (project.reciterDisplayName.isBlank()) TextButton(onClick = vm::loadReciters, modifier = Modifier.heightIn(min = 48.dp)) { Text("إعادة تحميل أسماء القرّاء") }
        Text("موضع اسم القارئ", style = MaterialTheme.typography.titleSmall)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("reciter-position-options")) {
            items(listOf("with-metadata" to "مع بيانات المشهد", "top-left" to "أعلى اليسار", "top-right" to "أعلى اليمين",
                "bottom-left" to "أسفل اليسار", "bottom-right" to "أسفل اليمين", "custom" to "موضع مخصص")) { (key, label) ->
                FilterChip(metadata.reciterPosition == key, { update(metadata.copy(reciterPosition = key)) }, { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("reciter-position-$key"))
            }
        }
        if (metadata.reciterPosition == "custom") {
            ScenePositionHint()
            EditorValueSlider("موضع اسم القارئ أفقيًا", metadata.reciterX * 100, 0f..100f, "%", { update(metadata.copy(reciterX = it / 100)) }, "reciter-position-x")
            EditorValueSlider("موضع اسم القارئ رأسيًا", metadata.reciterY * 100, 0f..100f, "%", { update(metadata.copy(reciterY = it / 100)) }, "reciter-position-y")
        }
        EditorValueSlider("حجم اسم القارئ", metadata.reciterFontSize, 10f..40f, "sp", { update(metadata.copy(reciterFontSize = it)) }, "reciter-font-size")
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    EditorToggle("إبقاء بيانات المشهد ظاهرة", metadata.keepVisible, { update(metadata.copy(keepVisible = it)) }, "metadata-keep-visible")
    Text("فعّله لتبقى بيانات المشهد في موضع مستقل خلال تلاشي الآيات وحركة نصها.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (metadata.keepVisible) {
        ScenePositionHint()
        EditorValueSlider("موضع البيانات أفقيًا", metadata.metadataX * 100, 0f..100f, "%", { update(metadata.copy(metadataX = it / 100)) }, "metadata-position-x")
        EditorValueSlider("موضع البيانات رأسيًا", metadata.metadataY * 100, 0f..100f, "%", { update(metadata.copy(metadataY = it / 100)) }, "metadata-position-y")
        EditorValueSlider("حجم بيانات المشهد", metadata.metadataFontSize, 10f..40f, "sp", { update(metadata.copy(metadataFontSize = it)) }, "metadata-font-size")
    }
    EditorColorChoice("لون بيانات المشهد واسم القارئ", metadata.metadataColor, "metadata-color") { update(metadata.copy(metadataColor = it)) }
}

@Composable
private fun ScenePositionHint() {
    Text("الإحداثيات تخص إطار الفيديو: ٠٪ عند اليسار والأعلى، و١٠٠٪ عند اليمين والأسفل.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
