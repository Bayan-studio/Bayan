package com.bayan.studio.ui.listening

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.FastRewind
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bayan.studio.ui.BayanViewModel
import java.util.Locale

internal val listeningPlayerBackground: Color
    @Composable get() {
        val background = MaterialTheme.colorScheme.background
        return if (background.luminance() < .5f) Color(0xFF0C1114) else background
    }

@Composable
internal fun ListeningNowPlaying(
    model: ListeningViewModel,
    settings: BayanViewModel,
    onBack: () -> Unit,
    onAdd: (ListeningTrack) -> Unit,
    onAddReader: (ListeningTrack) -> Unit,
) {
    val state = model.playback
    val track = state.track ?: return
    val fontResource = settings.listeningAyahFont.resource
    val verseFont = remember(fontResource) { FontFamily(Font(fontResource)) }
    var chooseVerse by rememberSaveable(track.id.toString()) { mutableStateOf(false) }
    var showQueue by rememberSaveable(track.id.toString()) { mutableStateOf(false) }
    DisposableEffect(model) {
        model.synchronizedTextVisible = true
        onDispose { model.synchronizedTextVisible = false }
    }
    val synchronizationIdle = model.synchronizedText == ListeningLoad.Idle
    LaunchedEffect(track.id, state.canReadVerseTiming, synchronizationIdle) {
        if (state.canReadVerseTiming && synchronizationIdle) model.loadVersePositions()
    }

    val synchronization = model.synchronizedText
    val verses = (synchronization as? ListeningLoad.Ready)?.value.orEmpty()
    val hasSynchronization = verses.isNotEmpty()
    val openingCaption = model.openingText
    val currentVerse = if (state.inOpening || openingCaption != null) null else verses.activeAt(state)
    val notice = if (track.id.chapterId.chapterOrdinal() == null) null else when (synchronization) {
        ListeningLoad.Idle, ListeningLoad.Loading ->
            if (state.awaitingResume) "متابعة من الموضع المحفوظ"
            else "جارٍ التحقّق من المزامنة…".takeUnless { state.phase == ListeningPhase.ERROR }
        is ListeningLoad.Error -> "تعذّر تحميل المزامنة"
        is ListeningLoad.Ready -> when {
            !hasSynchronization -> "لا تتوفر مزامنة الكلمات بالوقت"
            currentVerse != null -> remember(currentVerse) {
                when {
                    !currentVerse.hasWordTiming -> "تتوفر مزامنة الآية فقط"
                    currentVerse.timing.words.distinctBy { it.wordIndex }.size < currentVerse.words.size ->
                        "توقيت بعض الكلمات غير متاح"
                    else -> null
                }
            }
            verses.none(ListeningSyncedVerse::hasWordTiming) -> "تتوفر مزامنة الآيات فقط"
            else -> null
        }
    }
    val error = synchronization is ListeningLoad.Error

    val program: @Composable () -> Unit = {
        if (openingCaption != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (openingCaption == com.bayan.studio.data.istiadhaText) "الاستعاذة" else "البسملة",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(openingCaption, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = verseFont),
                    textAlign = TextAlign.Center, modifier = Modifier.testTag("listening-opening"))
            }
        } else if (hasSynchronization && !state.inOpening) {
            ListeningSynchronizedText(
                currentVerse, state.positionMs, verseFont, settings.listeningWordHighlight,
                verses = verses, underline = settings.underlineListeningWord,
                nativeVerseDigits = settings.listeningAyahFont.id == "uthmanic",
            )
        }
        val status = state.failure ?: state.shortStatus()
        if (status != null) {
            Text(
                status,
                Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("listening-playback-status"),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                color = if (state.failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.openingBlocked && (model.canPickSourceTime ||
                (model.versePositions as? ListeningLoad.Ready)?.value?.any { it.number > 1 } == true)) {
            TextButton(onClick = { chooseVerse = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("اختيار موضع داخل التسجيل")
            }
        }
        if (notice != null) ListeningSynchronizationNotice(
            notice, if (error) model::loadVersePositions else null,
            showUnavailableIcon = synchronization is ListeningLoad.Ready && !hasSynchronization,
        )
    }
    val transport: @Composable () -> Unit = {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ListeningScrubber(state, model::seek)
        ListeningControls(state, model, onQueue = { showQueue = true }, onSettings = { chooseVerse = true })
    }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("listening-now-playing"), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 840.dp || maxWidth >= 600.dp && maxWidth > maxHeight
        val short = maxHeight < 520.dp || LocalDensity.current.fontScale > 1.3f
        val headerIdentity = !wide && short && (hasSynchronization || openingCaption != null)
        val compactInfo = !wide && (hasSynchronization || short)
        val portraitSize = if (compactInfo) 64.dp else minOf(maxHeight * .33f, maxWidth * .38f, 196.dp).coerceAtLeast(64.dp)
        val info: @Composable () -> Unit = {
            ListeningRecordingInfo(track, model.portraitFor(track), portraitSize, compactInfo)
        }
        val actions: @Composable () -> Unit = {
            if (track.id.chapterId.chapterOrdinal() != null) {
                IconButton(onClick = { onAddReader(track) }, modifier = Modifier.size(48.dp).testTag("listening-add-reader-from-player")) {
                    Icon(Icons.Outlined.LibraryAdd, "إضافة قائمة القارئ كاملة")
                }
            }
            IconButton(onClick = { onAdd(track) }, modifier = Modifier.size(48.dp).testTag("listening-add-to-playlist")) {
                Icon(Icons.Outlined.Add, "إضافة إلى قائمة")
            }
        }
        Column(Modifier.widthIn(max = if (wide) 1200.dp else 600.dp).fillMaxSize()) {
            if (headerIdentity) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onBack, Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "رجوع") }
                    ListeningReciterAvatar(model.portraitFor(track), Modifier.size(40.dp).testTag("listening-player-portrait"), track.id.hashCode())
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Text(track.surahTitle, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.readerName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    actions()
                }
            } else ListeningPageTitle("المشغّل", onBack, trailing = actions)
            if (wide) {
                Row(
                    Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(
                        Modifier.weight(.4f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                    ) { info() }
                    VerticalDivider()
                    Column(Modifier.weight(.6f).fillMaxHeight()) {
                        Column(
                            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) { program() }
                        transport()
                    }
                }
            } else {
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (headerIdentity) {
                        program()
                        Text(listOfNotNull(track.ayahLabel, track.readerDetail, "\u2068${track.sourceName}\u2069").joinToString(" · "),
                            modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    } else if (short && state.failure != null) {
                        program()
                        info()
                    } else {
                        info()
                        program()
                    }
                }
                transport()
            }
        }
    }
    if (chooseVerse) {
        ListeningPlaybackSettings(
            track, state, model, settings, currentVerse?.timing?.number,
            onDismiss = { chooseVerse = false },
        )
    }
    if (showQueue) ListeningQueueDialog(model, onDismiss = { showQueue = false })
}

@Composable
private fun ListeningRecordingInfo(track: ListeningTrack, portrait: String?, size: Dp, compact: Boolean) {
    val identity: @Composable () -> Unit = {
        ListeningTrackTitle(track, if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            centered = !compact)
        Text(track.readerName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
            textAlign = if (compact) TextAlign.Start else TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(track.readerDetail, "\u2068${track.sourceName}\u2069").joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (compact) TextAlign.Start else TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val artwork: @Composable () -> Unit = {
        ListeningReciterAvatar(portrait, Modifier.size(size).testTag("listening-player-portrait"), variant = track.id.hashCode())
    }
    if (compact) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            artwork()
            Column(Modifier.weight(1f)) { identity() }
        }
    } else {
        Column(Modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            artwork()
            identity()
        }
    }
}

@Composable
private fun ListeningSynchronizationNotice(
    message: String, onRetry: (() -> Unit)?, showUnavailableIcon: Boolean,
) {
    if (onRetry != null) {
        TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("$message · إعادة المحاولة", textAlign = TextAlign.Center)
        }
        return
    }
    val color = if (showUnavailableIcon) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = Modifier.padding(vertical = 2.dp).testTag("listening-sync-notice"),
        color = Color.Transparent, contentColor = color, shape = CircleShape,
        border = if (showUnavailableIcon) BorderStroke(1.dp, color) else null,
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showUnavailableIcon) Icon(Icons.Outlined.LinkOff, null, modifier = Modifier.size(14.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListeningScrubber(state: ListeningPlayback, onSeek: (Long) -> Unit) {
    var scrubbing by remember(state.track?.id, state.partNumber) { mutableStateOf(false) }
    var draggedPosition by remember(state.track?.id, state.partNumber) { mutableFloatStateOf(0f) }
    val position = if (scrubbing) draggedPosition.toLong() else state.positionMs
    val scheme = MaterialTheme.colorScheme
    val colors = SliderDefaults.colors(
        inactiveTrackColor = if (scheme.background.luminance() < .5f) Color(0xFF1B4937) else scheme.primaryContainer,
    )
    val interactionSource = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.canSeek) IconButton(
                onClick = { onSeek(state.positionMs - 15_000) }, enabled = state.positionMs > 0,
                modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape),
            ) { Icon(Icons.Outlined.FastRewind, "رجوع ١٥ ثانية") }
            Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                Slider(
                    value = position.toFloat().coerceIn(0f, state.durationMs.coerceAtLeast(1).toFloat()),
                    onValueChange = { draggedPosition = it; scrubbing = true },
                    onValueChangeFinished = {
                        if (scrubbing) onSeek(draggedPosition.toLong())
                        scrubbing = false
                    },
                    valueRange = 0f..state.durationMs.coerceAtLeast(1).toFloat(), enabled = state.canSeek,
                    colors = colors,
                    interactionSource = interactionSource,
                    thumb = { SliderDefaults.Thumb(interactionSource, colors = colors, enabled = state.canSeek, thumbSize = DpSize(4.dp, 24.dp)) },
                    track = { SliderDefaults.Track(it, Modifier.height(11.dp), enabled = state.canSeek, colors = colors, drawStopIndicator = {
                        drawCircle(if (state.canSeek) colors.thumbColor else colors.disabledThumbColor, radius = 1.6.dp.toPx(), center = it)
                    }) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("listening-seek").semantics {
                        contentDescription = "موضع التشغيل"
                    },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    val timeStyle = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr)
                    Text(timecode(position), style = timeStyle, color = scheme.onSurface)
                    Text(if (state.durationMs == 0L) "–:–" else timecode(state.durationMs), style = timeStyle, color = scheme.onSurface)
                }
            }
            if (state.canSeek) IconButton(
                onClick = { onSeek(state.positionMs + 15_000) }, enabled = state.positionMs < state.durationMs,
                modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape),
            ) { Icon(Icons.Outlined.FastForward, "تقديم ١٥ ثانية") }
        }
    }
}

@Composable
private fun ListeningControls(
    state: ListeningPlayback, model: ListeningViewModel, onQueue: () -> Unit, onSettings: () -> Unit,
) {
    val playFocus = remember { FocusRequester() }
    val television = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(Unit) { if (television || keyboard) playFocus.requestFocus() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().focusGroup().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onQueue, modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape).testTag("listening-show-queue")) {
                Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, "قائمة التشغيل", modifier = Modifier.size(26.dp))
            }
            IconButton(
                onClick = model::previous,
                enabled = state.hasPrevious || (state.partNumber ?: 1) > 1 || state.canSeek && state.positionMs > 0,
                modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape).testTag("listening-previous"),
            ) { Icon(Icons.Outlined.SkipPrevious, "التسجيل السابق أو بداية التلاوة", modifier = Modifier.size(28.dp)) }
            val (icon, label) = state.action()
            FilledIconButton(
                onClick = model::playPause, shape = CircleShape,
                modifier = Modifier.size(56.dp).focusRequester(playFocus).listeningFocusOutline(CircleShape).testTag("listening-play-pause"),
            ) { Icon(icon, label, modifier = Modifier.size(30.dp)) }
            IconButton(onClick = model::next, enabled = state.hasNext, modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape).testTag("listening-next")) {
                Icon(Icons.Outlined.SkipNext, "التسجيل التالي", modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp).listeningFocusOutline(CircleShape).testTag("listening-choose-verse")) {
                Icon(Icons.Outlined.Settings, if (state.track?.id?.chapterId?.chapterOrdinal() != null) "إعدادات التشغيل وتحديد آية" else "إعدادات التشغيل", modifier = Modifier.size(26.dp))
            }
        }
    }
}

@Composable
private fun ListeningQueueDialog(model: ListeningViewModel, onDismiss: () -> Unit) {
    val queue = model.playbackQueue
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("قائمة التشغيل") },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(queue.size) { index ->
                    val track = queue[index]
                    val active = index == model.playbackQueueIndex
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = active }
                            .clickable(onClickLabel = if (active) "إغلاق قائمة التشغيل" else "تشغيل التلاوة") {
                                if (!active) model.playFromQueue(index)
                                onDismiss()
                            }.padding(vertical = 4.dp),
                    ) {
                        ListeningTrackTitle(track, MaterialTheme.typography.titleSmall,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        Text(track.readerName, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("إغلاق") } },
    )
}


internal fun timecode(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    return if (seconds < 3_600) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
}
