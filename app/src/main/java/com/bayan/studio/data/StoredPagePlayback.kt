package com.bayan.studio.data

import android.net.Uri
import androidx.media3.common.MediaItem
import com.bayan.studio.ui.listening.ListeningAyahRange
import com.bayan.studio.ui.listening.ListeningSyncedVerse
import com.bayan.studio.ui.listening.ListeningTrackId
import com.bayan.studio.ui.listening.ListeningVerseTiming

internal data class StoredPageCoverage(val trackId: ListeningTrackId, val readerName: String?, val bytes: Long)

internal data class StoredPagePart(
    val uri: Uri,
    val startMs: Long,
    val endMs: Long,
    val verses: List<ListeningSyncedVerse>,
    val sourceWords: List<TimedWord> = emptyList(),
    val wordTimedAyahs: Set<Int> = emptySet(),
)

internal data class StoredPagePlayback(val parts: List<StoredPagePart>) {
    val verses = parts.flatMap(StoredPagePart::verses)

    fun mediaItems(mediaId: String) = parts.map { part ->
        MediaItem.Builder().setMediaId(mediaId).setUri(part.uri)
            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(part.startMs).setEndPositionMs(part.endMs).build())
            .build()
    }
}

internal data class StoredPageReference(
    val key: String,
    val sourceId: String,
    val editionKey: String,
    val readerId: String?,
    val readerName: String?,
    val chapter: Int,
    val range: IntRange,
    val bytes: Long,
    val projectOwned: Boolean = false,
    val pinned: Boolean = false,
    val currentClocks: Boolean = false,
)

internal fun storedPageCoverage(pages: List<StoredPageReference>): List<StoredPageCoverage> = buildList {
    pages.filter { it.readerId != null }.groupBy { Triple(it.sourceId, it.readerId!!, it.chapter) }
        .forEach { (edition, saved) ->
            val (sourceId, readerId, chapter) = edition
            val name = saved.firstNotNullOfOrNull { it.readerName }
            val sorted = saved.sortedWith(compareBy({ it.range.first }, { -it.range.last }))
            var start = sorted.first().range.first
            var end = start - 1
            var bytes = 0L

            fun appendRange() {
                val ayahs = if (start == 1 && end == QuranStructure.ayahCount(chapter)) null else ListeningAyahRange(start, end)
                add(StoredPageCoverage(ListeningTrackId(sourceId, readerId, chapter.toString(), ayahs), name, bytes))
            }
            for (page in sorted) {
                if (page.range.first > end + 1) {
                    appendRange()
                    start = page.range.first
                    end = start - 1
                    bytes = 0L
                }
                if (page.range.last > end) {
                    end = page.range.last
                    bytes += page.bytes
                }
            }
            appendRange()
        }
}

/** Word occurrences belong to the local page clock, including repeated recitation of the same word. */
internal fun PreparedQuranAudioPage.listeningPart(range: IntRange, item: Int, boundaries: Map<Int, Long>,
    clipStartMs: Long? = null): StoredPagePart? {
    val page = timing
    val duration = page.durationMs
    if (range.first < spec.startAyah || range.last > spec.endAyah || range.isEmpty() || duration <= 0) return null
    val groups = page.words.groupBy { it.ayahNumber }
    if (page.words.any { it.surahId != spec.surahId || it.startMs !in 0 until duration ||
            it.endMs <= it.startMs || it.endMs > duration + 250 || it.wordIndex < 1 || it.text.isBlank() }) return null
    val spans = (spec.startAyah..spec.endAyah).associateWith { ayah ->
        val words = groups[ayah] ?: return null
        val firstWord = words.minOf { it.startMs }
        val start = boundaries[ayah]?.takeIf { it in 0..firstWord } ?: firstWord
        start..minOf(duration, words.maxOf { it.endMs })
    }
    val sourcePage = timing.sourcePages.singleOrNull()
    val start = clipStartMs ?: if (range.first == spec.startAyah && (0 !in groups || range.first == 1 && sourcePage != null)) 0L
        else spans.getValue(range.first).first
    val end = if (range.last == spec.endAyah) duration else spans.getValue(range.last + 1).first
    if (start >= end) return null
    val verses = range.map { ayah ->
        val words = groups.getValue(ayah)
        val span = spans.getValue(ayah)
        if (span.first < start || span.last > end || span.first >= span.last) return null
        val ordered = words.distinctBy { it.wordIndex }.sortedBy { it.wordIndex }
        if (!ordered.last().isVerseEnd || ordered.withIndex().any { (index, word) -> word.wordIndex != index + 1 } ||
            words.any { it.text != ordered[it.wordIndex - 1].text }) return null
        val text = ordered.map(TimedWord::text)
        val clocks = if (ayah in wordTimedAyahs) words.map {
            QuranWordAudioTiming(it.wordIndex, it.startMs - start, minOf(end, it.endMs) - start)
        }.takeIf { independentWordClocks(text, it) }.orEmpty() else emptyList()
        val opening = if (ayah == 1 && start == 0L && sourcePage != null &&
            (sourcePage.preludeEndMs > 0 || 0 in groups || containsBasmalah != null && clocks.isNotEmpty())) {
            val prefix = groups[0].orEmpty()
            val firstWord = clocks.firstOrNull()?.startMs ?: span.first
            val isiEnd = sourcePage.istiadhaEndMs.takeIf { it > sourcePage.istiadhaStartMs && it <= firstWord }
            val basmClocks = prefix.map { QuranWordAudioTiming(it.wordIndex, it.startMs, it.endMs) }
                .takeIf { 0 in wordTimedAyahs && it.size == 4 && it.last().endMs <= firstWord && it.zipWithNext().all { (a,b) -> a.endMs <= b.startMs } }.orEmpty()
            RecitationOpening(firstWord, hasBasmalah = if (prefix.isNotEmpty()) true else containsBasmalah,
                istiadhaStartMs = sourcePage.istiadhaStartMs, istiadhaEndMs = isiEnd, basmalahWords = basmClocks,
                basmalahStartMs = prefix.minOfOrNull { it.startMs }?.takeIf { it < firstWord })
        } else null
        val timing = ListeningVerseTiming(ayah, span.first - start, span.last - start, item, clocks, page.usesQuaTiming, recordingOpening = opening)
        ListeningSyncedVerse(timing, text.joinToString(" "), text)
    }
    return StoredPagePart(Uri.parse(page.audioUri), start, end, verses, page.words.filter { it.ayahNumber in range },
        wordTimedAyahs.filterTo(mutableSetOf()) { it in range })
}
