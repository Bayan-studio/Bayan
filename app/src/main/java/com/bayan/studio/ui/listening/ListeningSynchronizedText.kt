package com.bayan.studio.ui.listening

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bayan.studio.data.ListeningWordHighlight
import com.bayan.studio.ui.arabic
import com.bayan.studio.ui.quranGlyphRuns
import androidx.compose.ui.text.AnnotatedString
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private data class PageWord(val ayah: Int, val position: Int, val text: String, val endMark: String) {
    val display = text + endMark
}

private data class PageLine(val words: List<PageWord>, val section: Int) {
    val text = words.joinToString(" ") { it.display }
}

@Composable
internal fun ListeningSynchronizedText(
    verse: ListeningSyncedVerse?,
    positionMs: Long,
    fontFamily: FontFamily,
    highlight: ListeningWordHighlight = ListeningWordHighlight.COLOR,
    verses: List<ListeningSyncedVerse> = listOfNotNull(verse),
    underline: Boolean = true,
    nativeVerseDigits: Boolean = true,
    motion: Boolean = if (android.os.Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled() else
        android.provider.Settings.Global.getFloat(androidx.compose.ui.platform.LocalContext.current.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f,
) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontFamily = fontFamily, fontSize = 22.sp, lineHeight = 32.sp,
        textAlign = TextAlign.Center, textDirection = TextDirection.Rtl, lineBreak = LineBreak.Simple,
    )
    val contextStyle = style.copy(fontSize = 19.sp)
    val measure = rememberTextMeasurer()
    var manualLine by rememberSaveable(verse?.timing?.number) { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val density = LocalDensity.current
        val width = with(density) { (maxWidth - 24.dp).roundToPx().coerceAtLeast(1) }
        val lineHeight = with(density) {
            val height = remember(measure, style, nativeVerseDigits) {
                // Amiri's ascenders and descenders also contribute when one full word switches face.
                val sample = quranGlyphRuns(AnnotatedString("رَءُوفٌۢ دُونَ ۩ أُو۟لَـٰٓئِكَ"), nativeVerseDigits)
                val metrics = measure.measure(sample, style, softWrap = false)
                metrics.size.height
            }
            maxOf(style.lineHeight.toDp(), height.toDp())
        }
        val rows = remember(verses, measure, style, width, nativeVerseDigits) {
            pageLines(verses, measure, style, width, nativeVerseDigits)
        }
        val ayah = verse?.timing?.number
        val verseRows = remember(rows, ayah) {
            rows.indices.filter { i -> rows[i].words.any { it.ayah == ayah } }
        }
        val timing = verse?.timing?.words.orEmpty()
        val active = timing.lastOrNull { positionMs in it.startMs until it.endMs }
        val anchor = active ?: timing.lastOrNull { it.startMs <= positionMs }
        val word = anchor?.wordIndex
        val center = remember(rows, verseRows, ayah, word, manualLine) {
            if (word == null) verseRows.getOrNull(manualLine) ?: verseRows.firstOrNull()
            else verseRows.firstOrNull { i -> rows[i].words.any { it.ayah == ayah && it.position == word } } ?: verseRows.firstOrNull()
        }
        Column {
            Surface(
                modifier = Modifier.fillMaxWidth().testTag("listening-synchronized-text"),
                color = colors.surface.copy(alpha = .55f), contentColor = colors.onSurface,
                shape = MaterialTheme.shapes.small, border = BorderStroke(1.dp, colors.outline.copy(alpha = .75f)),
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(lineHeight * 3).clipToBounds(), contentAlignment = Alignment.Center) {
                    if (center == null) {
                        Text("بانتظار بدء الآية", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    } else {
                        val scroll = remember(rows) { Animatable(center.toFloat()) }
                        LaunchedEffect(scroll, center, motion) {
                            if (!motion || abs(scroll.value - center) > 1.01f) scroll.snapTo(center.toFloat())
                            else scroll.animateTo(center.toFloat(), tween(230))
                        }
                        val visibleCenter = if (motion) scroll.value else center.toFloat()
                        val centerWidth = remember(center, rows, style, measure, width) {
                            minOf(width, measure.measure(quranGlyphRuns(AnnotatedString(rows[center].text), nativeVerseDigits), style, softWrap = false).size.width)
                        }
                        for (i in maxOf(0, floor(visibleCenter).toInt() - 1)..minOf(rows.lastIndex, ceil(visibleCenter).toInt() + 1)) {
                            if (rows[i].section != rows[center].section) continue
                            key(i) {
                                val row = rows[i]
                                val shown = remember(row, centerWidth, i - center, contextStyle, measure) {
                                    if (i == center) row.words else contextWords(row, i < center, centerWidth, contextStyle, measure, nativeVerseDigits)
                                }
                                if (shown.isNotEmpty()) {
                                    val main = i == center
                                    val relative = i - visibleCenter
                                    val prominence = (1f - abs(relative)).coerceIn(0f, 1f)
                                    val base = lerp(colors.onSurfaceVariant, colors.onSurface, prominence)
                                    val lineStyle = style.copy(fontSize = (19f + 3f * prominence).sp)
                                    val tag = when {
                                        main -> "listening-synchronized-verse-page"
                                        i < center -> "listening-verse-previous-line"
                                        else -> "listening-verse-next-line"
                                    }
                                    Box(Modifier.fillMaxWidth().height(lineHeight)
                                        .offset { IntOffset(0, (relative * lineHeight.toPx()).roundToInt()) },
                                        contentAlignment = Alignment.Center) {
                                        ListeningVerseLine(shown, ayah, active?.wordIndex, highlight, underline, motion,
                                            base, lineStyle, measure, width, tag, nativeVerseDigits)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                if (ayah != null) Text("رقم الآية: ${arabic(ayah)}",
                    Modifier.align(AbsoluteAlignment.TopLeft).testTag("listening-verse-number"),
                    style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Rtl), color = colors.onSurfaceVariant)
                if (timing.isEmpty() && verseRows.size > 1) {
                    Row(Modifier.align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = { manualLine-- }, enabled = manualLine > 0, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "السطر السابق")
                        }
                        IconButton(onClick = { manualLine++ }, enabled = manualLine < verseRows.lastIndex, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "السطر التالي")
                        }
                    }
                }
            }
        }
    }
}

/** Lay out consecutive ayahs together. Measure in bounded paragraphs and carry the unfinished line forward. */
private fun pageLines(verses: List<ListeningSyncedVerse>, measure: TextMeasurer, style: TextStyle, width: Int, nativeDigits: Boolean): List<PageLine> = buildList {
    val sections = mutableListOf<MutableList<PageWord>>()
    var previous = -1
    for (verse in verses) {
        val ayah = verse.timing.number
        if (sections.isEmpty() || ayah != previous + 1) sections.add(mutableListOf())
        val section = sections.last()
        val digits = arabic(ayah)
        val marker = if (nativeDigits) digits else "﴿$digits﴾"
        verse.words.forEachIndexed { index, text ->
            section += PageWord(ayah, index + 1, text, if (index == verse.words.lastIndex) "\u00a0$marker" else "")
        }
        previous = ayah
    }
    sections.forEachIndexed { section, words ->
        var start = 0
        while (start < words.size) {
            val until = minOf(start + 180, words.size)
            val ends = IntArray(until - start)
            val paragraph = buildString {
                for (i in start until until) {
                    if (i > start) append(' ')
                    // Layout glue keeps an internal pause sign, a compound word and an end marker with their publisher position.
                    append(words[i].display.replace(' ', '\u00a0'))
                    ends[i - start] = length
                }
            }
            val layout = measure.measure(quranGlyphRuns(AnnotatedString(paragraph), nativeDigits), style,
                constraints = Constraints.fixedWidth(width), skipCache = true)
            var first = 0
            while (first < ends.size) {
                val offset = if (first == 0) 0 else ends[first - 1] + 1
                val endOffset = layout.getLineEnd(layout.getLineForOffset(offset), visibleEnd = true)
                var last = first
                while (last + 1 < ends.size && ends[last + 1] <= endOffset) last++
                if (last + 1 == ends.size && until < words.size && first > 0) break
                add(PageLine(words.subList(start + first, start + last + 1), section))
                first = last + 1
            }
            start += first
        }
    }
}

/** Choose the nearest complete words that fit beside the longer line. Never split an ayah's end mark or a Quranic word. */
private fun contextWords(line: PageLine, preceding: Boolean, centerWidth: Int, style: TextStyle, measure: TextMeasurer, nativeDigits: Boolean): List<PageWord> {
    val limit = (centerWidth * .94f).toInt()
    fun take(count: Int) = if (preceding) line.words.takeLast(count) else line.words.take(count)
    var low = 0
    var high = line.words.size
    while (low < high) {
        val mid = (low + high + 1) / 2
        val text = take(mid).joinToString(" ") { it.display }
        if (measure.measure(quranGlyphRuns(AnnotatedString(text), nativeDigits), style, softWrap = false).size.width <= limit) low = mid else high = mid - 1
    }
    return take(low)
}

@Composable
private fun ListeningVerseLine(
    words: List<PageWord>, ayah: Int?, activeWord: Int?, highlight: ListeningWordHighlight, underline: Boolean, motion: Boolean,
    base: Color, style: TextStyle, measure: TextMeasurer, width: Int, tag: String, nativeDigits: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val foreground = if (highlight == ListeningWordHighlight.BACKGROUND) colors.onPrimary else colors.secondary
    val fill = if (highlight == ListeningWordHighlight.BACKGROUND) colors.primary else Color.Transparent
    val weights = words.map { word -> key(word.ayah, word.position) {
        val value = if (word.ayah == ayah && word.position == activeWord) 1f else 0f
        val strength by animateFloatAsState(value, tween(if (motion) 140 else 0), label = "تمييز الكلمة")
        if (motion) strength else value
    } }
    val display = buildAnnotatedString {
        words.forEachIndexed { index, word ->
            if (index > 0) append(' ')
            val strength = weights[index]
            if (strength == 0f) append(word.text) else withStyle(SpanStyle(
                color = if (strength == 1f) foreground else lerp(base, foreground, strength),
                background = fill.copy(alpha = fill.alpha * strength),
                textDecoration = if (underline && strength >= .5f) TextDecoration.Underline else null,
            )) { append(word.text) }
            append(word.endMark)
        }
    }
    val fitted = remember(words, measure, width, style) {
        val natural = measure.measure(quranGlyphRuns(AnnotatedString(words.joinToString(" ") { it.display }), nativeDigits), style, softWrap = false).size.width
        if (natural <= width) style else style.copy(fontSize = style.fontSize * (width.toFloat() / natural))
    }
    Text(quranGlyphRuns(display, nativeDigits), Modifier.fillMaxWidth().testTag(tag), color = base, style = fitted, maxLines = 1, softWrap = false)
}
