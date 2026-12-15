package com.bayan.studio.ui.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.QuranFontOption
import com.bayan.studio.data.QuranFonts

@Composable
internal fun ListeningAyahFontSetting(
    font: QuranFontOption,
    onChange: (QuranFontOption) -> Unit,
) {
    var chooseFont by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button) { chooseFont = true }
            .testTag("listening-ayah-font")
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("خط الآيات الافتراضي", style = MaterialTheme.typography.bodyMedium)
            Text(font.label, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Outlined.ExpandMore, contentDescription = null)
    }
    if (chooseFont) {
        AlertDialog(
            onDismissRequest = { chooseFont = false },
            title = { Text("خط الآيات الافتراضي") },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                    QuranFonts.bundledOptions.forEach { option ->
                        val selected = option == font
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onChange(option); chooseFont = false },
                            ).testTag("listening-ayah-font-${option.id}"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Text(option.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { chooseFont = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("إغلاق") }
            },
        )
    }
}
