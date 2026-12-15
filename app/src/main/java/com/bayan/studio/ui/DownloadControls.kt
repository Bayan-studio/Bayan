package com.bayan.studio.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.TextButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.DownloadTransferProgress
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.floor

@Composable
internal fun DownloadProgressDetails(
    transfer: DownloadTransferProgress,
    fraction: Float? = null,
    singleBody: Boolean = false,
) {
    val knownTotal = transfer.totalBytes ?: transfer.activeTotalBytes?.takeIf { singleBody }
    val byteProgress = transfer.fraction ?: knownTotal?.takeIf { it > 0 }?.let { transfer.activeBytes.toFloat() / it }
    val progress = byteProgress ?: fraction
    val percent = progress?.let(::downloadPercentage) ?: "النسبة غير متاحة"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        val transferred = "تم تنزيل ${downloadMegabytes(transfer.downloadedBytes)}"
        val label = if (byteProgress == null && knownTotal == null && fraction != null) "$percent من المراحل" else percent
        Text("$label · $transferred", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("download-transfer-progress"))
        Text(if (knownTotal != null) "الحجم الكلي ${downloadMegabytes(knownTotal)}"
            else "الحجم الكلي غير متاح بعد", style = MaterialTheme.typography.bodySmall, color = Muted)
        if (knownTotal == null) transfer.activeTotalBytes?.let {
            Text("الملفات قيد التنزيل ${downloadPercentage(transfer.activeBytes.toFloat() / it)} · ${downloadMegabytes(it)}",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
internal fun DeleteDownloadButton(name: String, enabled: Boolean, tag: String, label: String = "حذف", onRemove: () -> Unit) {
    TextButton(onClick = onRemove, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).testTag(tag).semantics { contentDescription = "حذف تنزيل $name" }) {
        Text(label, color = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
    }
}

@Composable
internal fun RemoveDownloadMenuItem(enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text("حذف التنزيل", color = if (enabled) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)) }, onClick = onClick, enabled = enabled)
}

internal fun storedDownloadSize(bytes: Long): String = when {
    bytes < 1_000 -> "${arabic(bytes.toInt())} بايت"
    bytes < 1_000_000 -> {
        val number = NumberFormat.getNumberInstance(Locale.forLanguageTag("ar-u-nu-arab")).apply {
            maximumFractionDigits = 1
        }
        "${number.format(bytes / 1_000.0)} كيلوبايت"
    }
    else -> downloadMegabytes(bytes)
}

internal fun downloadMegabytes(bytes: Long): String {
    if (bytes in 1..9_999) return "أقل من ٠٫٠١ م.ب"
    val number = NumberFormat.getNumberInstance(Locale.forLanguageTag("ar-u-nu-arab")).apply {
        maximumFractionDigits = 2
    }
    return "${number.format(bytes / 1_000_000.0)} م.ب"
}

private fun downloadPercentage(fraction: Float): String = "${arabic(floor(fraction.coerceIn(0f, 1f) * 100).toInt())}٪"
