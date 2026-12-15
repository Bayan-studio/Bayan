package com.bayan.studio.ui.listening

import com.bayan.studio.data.QuranStructure
import com.bayan.studio.data.QuranWordAudioTiming
import com.bayan.studio.data.physicalPublishedAyahStart
import com.bayan.studio.data.normalizeQuranWord
import com.bayan.studio.data.RecitationOpening
import com.bayan.studio.data.istiadhaText
import com.bayan.studio.data.basmalahText
import org.json.JSONArray
import org.json.JSONObject

internal data class ListeningVersePosition(val number: Int, val positionMs: Long = 0, val mediaItemIndex: Int = 0)

internal fun List<ListeningVersePosition>.currentAt(state: ListeningPlayback): ListeningVersePosition? {
    val item = (state.partNumber ?: 1) - 1
    return lastOrNull { it.mediaItemIndex == item && it.positionMs <= state.positionMs }
}

internal data class ListeningVerseTiming(
    val number: Int,
    val startMs: Long,
    val endMs: Long?,
    val mediaItemIndex: Int = 0,
    val words: List<QuranWordAudioTiming> = emptyList(),
    val usesQuaTiming: Boolean = false,
    val openingBoundaryMs: Long? = null,
    val embeddedOpeningText: String? = null,
    val recordingOpening: RecitationOpening? = null,
) {
    fun seekPosition() = ListeningVersePosition(number, startMs, mediaItemIndex)
}

internal fun listeningVerseParts(track: ListeningTrackId, count: Int): List<ListeningVersePosition> {
    val chapter = track.chapterId.chapterOrdinal() ?: return emptyList()
    val chapterCount = QuranStructure.ayahCount(chapter)
    val range = track.ayahs ?: ListeningAyahRange(1, chapterCount)
    if (range.last > chapterCount || count != range.last - range.first + 1) return emptyList()
    return (range.first..range.last).mapIndexed { index, number ->
        ListeningVersePosition(number, mediaItemIndex = index)
    }
}

/** Only explicit, monotonically ordered publisher clocks are exposed as seek targets. */
internal fun parseListeningVersePositions(
    chapter: Int, rows: JSONArray, number: (JSONObject) -> Int?, startField: String, endField: String,
): List<ListeningVersePosition> =
    parseListeningVerseTimings(chapter, rows, number, startField, endField).map(ListeningVerseTiming::seekPosition)

internal fun parseListeningVerseTimings(
    chapter: Int,
    rows: JSONArray,
    number: (JSONObject) -> Int?,
    startField: String,
    endField: String,
    includesWords: Boolean = false,
): List<ListeningVerseTiming> {
    val count = QuranStructure.ayahCount(chapter)
    val records = rows.objects()
    val introductions = records.takeWhile { number(it) == 0 }
    val leading = introductions.mapNotNull { row ->
        val start = exactInteger(row.opt(startField)) ?: return@mapNotNull null
        val end = exactInteger(row.opt(endField))?.takeIf { it in start + 1..86_400_000L } ?: return@mapNotNull null
        Triple(start, end, row.text("text_uthmani") ?: row.text("text"))
    }.takeIf { it.size == introductions.size && it.firstOrNull()?.first == 0L &&
        it.zipWithNext().all { (a, b) -> a.second == b.first } }.orEmpty()
    val timings = records.mapNotNull { row ->
        val ayah = number(row)?.takeIf { it in 1..count } ?: return@mapNotNull null
        val publishedStart = row.opt(startField) ?: return@mapNotNull null
        val start = runCatching { physicalPublishedAyahStart(publishedStart, ayah) }.getOrNull()
            ?: return@mapNotNull null
        val end = exactInteger(row.opt(endField))?.takeIf { it in start + 1..86_400_000L } ?: return@mapNotNull null
        val words = if (includesWords) readListeningWordTimings(row.optJSONArray("segments"), start, end) else emptyList()
        val boundary = leading.lastOrNull()?.second?.takeIf { ayah == 1 && it == start }
        val istiadha = leading.singleOrNull { normalizeQuranWord(it.third.orEmpty()) == normalizeQuranWord(istiadhaText) }
        val basmalah = leading.singleOrNull { normalizeQuranWord(it.third.orEmpty()) == normalizeQuranWord(basmalahText) }
        val firstWord = words.firstOrNull()?.startMs ?: start
        val opening = if (boundary == null || boundary > firstWord) null else RecitationOpening(firstWord,
            hasBasmalah = if (basmalah != null) true else if (istiadha != null && leading.size == 1 && boundary == firstWord) false else null,
            istiadhaStartMs = istiadha?.first ?: 0, istiadhaEndMs = istiadha?.second,
            basmalahStartMs = basmalah?.first, basmalahEndMs = basmalah?.second)
        ListeningVerseTiming(ayah, start, end, words = words, openingBoundaryMs = boundary,
            embeddedOpeningText = basmalah?.third?.takeIf { boundary != null }, recordingOpening = opening)
    }.sortedBy { it.number }
    if (timings.zipWithNext().any { (first, next) ->
            next.number <= first.number || next.startMs <= first.startMs
        }) return emptyList()
    return timings
}

private fun readListeningWordTimings(segments: JSONArray?, startMs: Long, endMs: Long): List<QuranWordAudioTiming> {
    if (segments == null) return emptyList()
    // Quran.com ayah summaries and their word segments use separate boundaries.
    val earliest = (startMs - 750).coerceAtLeast(0)
    val latest = (endMs + 750).coerceAtMost(86_400_000L)
    val words = buildList {
        for (index in 0 until segments.length()) {
            val row = segments.optJSONArray(index)?.takeIf { it.length() == 3 } ?: continue
            val word = exactInteger(row.opt(0))?.takeIf { it in 1..1_000 } ?: continue
            val start = exactInteger(row.opt(1))?.takeIf { it in earliest until latest } ?: continue
            val end = exactInteger(row.opt(2))?.takeIf { it in start + 1..latest } ?: continue
            add(QuranWordAudioTiming(word.toInt(), start, end))
        }
    }
    return words.distinct().sortedWith(compareBy({ it.startMs }, { it.endMs }))
}

private fun exactInteger(value: Any?): Long? {
    val number = value as? Number ?: return null
    return number.toLong().takeIf { number.toDouble() == it.toDouble() }
}

/** Retained chapter media uses the same labeled, contiguous publisher rows as streamed chapter media. */
internal fun chapterOpeningFromTimestamps(audio: JSONObject, chapter: Int): RecitationOpening? {
    val rows = audio.optJSONArray("timestamps") ?: return null
    val openingRows = JSONArray()
    for (index in 0 until rows.length()) {
        val row = rows.optJSONObject(index) ?: return null
        val key = row.optString("verse_key")
        if (key != "$chapter:0" && key != "$chapter:1") break
        openingRows.put(row)
        if (key == "$chapter:1") break
    }
    return parseListeningVerseTimings(chapter, openingRows, { it.optString("verse_key").substringAfter(':').toIntOrNull() },
        "timestamp_from", "timestamp_to", includesWords = true).firstOrNull()?.recordingOpening
}
