package com.bayan.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.AppLegalDocument
import com.bayan.studio.data.AppSupport

@Composable
fun LegalDocumentScreen(document: AppLegalDocument, onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag(document.tag)) {
        ReferenceHeader(document.title, onBack = onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            itemsIndexed(document.sections) { index, section ->
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("${document.tag}-section-$index")) {
                        Text(section.title, style = MaterialTheme.typography.titleMedium, color = Green, modifier = Modifier.semantics { heading() })
                        section.paragraphs.forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    }
                }
            }
            item {
                TextButton(onClick = { SupportActions.open(context, AppSupport.DISCORD).onFailure { onMessage("تعذّر فتح مجتمع الدعم. تأكد من وجود متصفح أو تطبيق مناسب.") } },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("legal-contact-support")) { Text("التواصل عبر Discord ↗") }
            }
        }
    }
}
