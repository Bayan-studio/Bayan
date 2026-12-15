package com.bayan.studio.ui.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.bayan.studio.data.ListeningExitBehavior
import com.bayan.studio.data.ListeningWordHighlight
import com.bayan.studio.ui.BayanViewModel
import com.bayan.studio.ui.arabic

@Composable
internal fun ListeningPlaybackSettings(
    track: ListeningTrack, state: ListeningPlayback, model: ListeningViewModel, settings: BayanViewModel,
    currentAyah: Int?, onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إعدادات التشغيل") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackSwitch("متابعة التلاوة عند مغادرة المشغّل", settings.listeningExitBehavior == ListeningExitBehavior.CONTINUE) {
                    settings.setListeningExitBehavior(if (it) ListeningExitBehavior.CONTINUE else ListeningExitBehavior.STOP)
                }
                if (track.id.chapterId.chapterOrdinal() == null) return@Column
                ListeningAyahFontSetting(settings.listeningAyahFont, settings::setListeningAyahFont)
                Text("تمييز الكلمة المقروءة", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ListeningWordHighlight.entries.forEach { mode ->
                        val chosen = settings.listeningWordHighlight == mode
                        Row(
                            Modifier.weight(1f).heightIn(min = 48.dp)
                                .selectable(chosen, role = Role.RadioButton, onClick = { settings.changeListeningWordHighlight(mode) })
                                .testTag("listening-highlight-${mode.storedValue}"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(chosen, onClick = null)
                            Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                PlaybackSwitch("وضع خط تحت الكلمة المقروءة", settings.underlineListeningWord, settings::changeUnderlineListeningWord)
                Text("تحديد آية", style = MaterialTheme.typography.titleMedium)
                ListeningTrackTitle(track, MaterialTheme.typography.titleSmall)
                PlaybackSwitch("إبقاء الآية الجارية ظاهرة أثناء التصفّح", settings.forceListeningVerseFollow,
                    settings::changeForceListeningVerseFollow)
                if (model.canPickSourceTime) {
                    var seconds by rememberSaveable(track.id.toString()) { mutableStateOf("") }
                    OutlinedTextField(seconds, { raw -> seconds = raw.mapNotNull { it.digitToIntOrNull()?.digitToChar() }.joinToString("").take(5) },
                        label = { Text("البدء من داخل التسجيل (بالثواني)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    val value = seconds.toLongOrNull()
                    TextButton(onClick = { value?.let { model.playFromSourceTime(track.id, it); onDismiss() } },
                        enabled = value != null && value in 1 until 86_400 && (state.durationMs == 0L || value * 1_000 < state.durationMs)) {
                        Text("تشغيل من الوقت المحدد")
                    }
                }
                if (state.phase == ListeningPhase.ERROR && !state.openingBlocked) {
                    Text("تعذّر متابعة التلاوة. أعد تشغيلها لاختيار آية.")
                } else if (!state.canChooseVerse) {
                    Text("يتاح تحديد الآية عند بدء التلاوة.")
                } else when (val result = model.versePositions) {
                    ListeningLoad.Idle, ListeningLoad.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("جارٍ تحميل مواضع الآيات…")
                    }
                    is ListeningLoad.Error -> ListeningStatus(result.message, model::loadVersePositions)
                    is ListeningLoad.Ready -> if (result.value.isEmpty()) {
                        Text("لا يتوفر توقيت موثوق للآيات لهذا التسجيل.")
                    } else ListeningVerseSelection(
                        if (state.openingBlocked) result.value.filter { it.number > 1 } else result.value,
                        if (state.inOpening || state.openingBlocked) null else currentAyah ?: result.value.currentAt(state)?.number,
                        showTime = state.partCount == null, forceFollow = settings.forceListeningVerseFollow,
                        onSelect = { model.seekVerse(track.id, it); onDismiss() },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("إغلاق") } },
    )
}

@Composable
private fun PlaybackSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun ListeningVerseSelection(
    positions: List<ListeningVersePosition>, current: Int?, showTime: Boolean, forceFollow: Boolean,
    onSelect: (ListeningVersePosition) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var browsing by rememberSaveable { mutableStateOf(false) }
    val matches = remember(positions, query) {
        if (query.isBlank()) positions else positions.filter { it.number == query.toIntOrNull() }
    }
    val currentIndex = remember(matches, current) { matches.indexOfFirst { it.number == current } }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val dragged by list.interactionSource.collectIsDraggedAsState()
    val manualScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) browsing = true
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(currentIndex, query, browsing, forceFollow, dragged) {
        if (dragged || query.isNotBlank() || currentIndex < 0 || browsing && !forceFollow) return@LaunchedEffect
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.any {
            it.index == currentIndex && it.offset >= layout.viewportStartOffset && it.offset + it.size <= layout.viewportEndOffset
        }
        if (!visible) list.animateScrollToItem(currentIndex)
    }

    if (positions.size > 8) OutlinedTextField(
        query, { value -> query = value.mapNotNull { it.digitToIntOrNull()?.digitToChar() }.joinToString("").take(3) },
        modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("رقم الآية") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    if (current != null && (query.isNotEmpty() || browsing && !forceFollow)) {
        TextButton(onClick = { query = ""; browsing = false }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("العودة إلى الآية الجارية · ${arabic(current)}")
        }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 224.dp).nestedScroll(manualScroll).testTag("listening-verse-list"),
        state = list, contentPadding = PaddingValues(vertical = 4.dp)) {
        items(matches, key = { it.number }) { verse ->
            val active = verse.number == current
            val colors = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .background(if (active) colors.secondaryContainer else Color.Transparent, MaterialTheme.shapes.small)
                    .semantics { selected = active }.clickable(onClickLabel = "الانتقال إلى الآية") { onSelect(verse) }
                    .testTag("listening-verse-${verse.number}").padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("الآية ${arabic(verse.number)}", style = MaterialTheme.typography.titleSmall)
                    if (active) Text("قيد التلاوة", style = MaterialTheme.typography.bodySmall, color = colors.primary)
                }
                if (showTime) Text(timecode(verse.positionMs), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (matches.isEmpty()) item { Text("لا يتوفر موضع لهذه الآية.") }
    }
}

