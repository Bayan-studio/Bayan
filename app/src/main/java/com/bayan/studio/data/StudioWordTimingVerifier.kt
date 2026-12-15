package com.bayan.studio.data

import com.bayan.studio.ui.listening.ListeningReader
import com.bayan.studio.ui.listening.ListeningVerseTiming
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import kotlin.math.abs

internal const val missingStudioWords = "لا يحتوي هذا الإصدار على صوت وتوقيت مستقل لكل كلمة في الآيات المختارة."

/** Every canonical position has its own published interval. Repeated occurrences of a word remain valid. */
internal fun completeWordClocks(count: Int, clocks: List<QuranWordAudioTiming>): Boolean {
    if (count <= 0 || clocks.size < count || clocks.any { it.wordIndex !in 1..count ||
            it.startMs < 0 || it.endMs <= it.startMs || it.endMs > QuranStructure.MAX_TIMELINE_MS }) return false
    if (clocks.map { it.wordIndex }.distinct() != (1..count).toList()) return false
    // Each articulation must actually advance the clock. Giving every word the ayah's
    // start (or end) is still one ayah boundary, even when the other endpoint differs.
    val starts = mutableMapOf<Long, Int>()
    val ends = mutableMapOf<Long, Int>()
    var previousStart = -1L
    return clocks.all { word ->
        val inOrder = word.startMs >= previousStart
        previousStart = word.startMs
        val startOwner = starts.put(word.startMs, word.wordIndex)
        val endOwner = ends.put(word.endMs, word.wordIndex)
        inOrder && (startOwner == null || startOwner == word.wordIndex) && (endOwner == null || endOwner == word.wordIndex)
    }
}

internal fun completeVerseClocks(verses: List<Verse>, timings: List<ListeningVerseTiming>): Boolean =
    verses.isNotEmpty() && timings.map { it.number } == verses.map { it.number } && verses.zip(timings).all { (verse, timing) ->
        val tokens = verse.publisherTokens()
        independentWordClocks(tokens, timing.words) && timing.words.all { word ->
            word.startMs >= (timing.startMs - 750L).coerceAtLeast(0L) &&
                (timing.endMs == null || word.endMs <= timing.endMs + 750L)
        }
    }

internal fun independentWordClocks(tokens: List<String>, clocks: List<QuranWordAudioTiming>): Boolean =
    completeWordClocks(tokens.size, clocks) && !isAllocatedTiming(tokens, clocks)

/** Whole-utterance interpolation gives unique rows but puts every internal boundary on the same formula. */
private fun isAllocatedTiming(tokens: List<String>, words: List<QuranWordAudioTiming>): Boolean {
    // A single internal boundary can coincide with a midpoint in a real recitation.
    if (tokens.size < 3 || words.size != tokens.size ||
        words.zipWithNext().any { (before, after) -> before.endMs != after.startMs }) return false
    val start = words.first().startMs
    val duration = words.last().endMs - start
    fun followsWeights(weights: List<Int>): Boolean {
        if (weights.any { it <= 0 }) return false
        val total = weights.sum().toLong()
        var cumulative = 0L
        return (0 until words.lastIndex).all { index ->
            cumulative += weights[index]
            // Published milliseconds may be rounded or truncated at each division.
            abs((words[index].endMs - start) * total - duration * cumulative) < total
        }
    }
    return followsWeights(List(tokens.size) { 1 }) ||
        followsWeights(tokens.map { it.count(Char::isLetter) })
}

internal fun independentAyahSegments(verse: Verse, row: JSONObject, maximumEndMs: Long): Boolean {
    val raw = row.optJSONArray("segments") ?: return false
    return try {
        val clocks = (0 until raw.length()).map { index ->
            val item = raw.getJSONArray(index)
            if (item.length() != 4) return false
            fun integer(position: Int): Long? = (item.opt(position) as? Number)?.let { number ->
                number.toLong().takeIf { number.toDouble().isFinite() && it.toDouble() == number.toDouble() }
            }
            val first = integer(0) ?: return false
            val last = integer(1) ?: return false
            val from = integer(2) ?: return false
            val to = integer(3) ?: return false
            if (first !in 0L..1_000L || last != first + 1 || to > maximumEndMs) return false
            QuranWordAudioTiming(last.toInt(), from, to)
        }
        completeWordClocks(verse.publisherTokens().size, clocks)
    } catch (_: Exception) { false }
}

internal fun StudioProject.requiredStudioRanges(): Map<Int, IntRange> = buildMap {
    put(surahId, startAyah..endAyah)
    if (includeBasmalah && startAyah == 1 && surahId !in setOf(1, 9)) put(1, 1..1)
}

internal class StudioWordTimingVerifier(private val resolver: StudioSourceAudioResolver) {
    private val locks = Array(32) { Mutex() }

    suspend fun externalReader(reader: ListeningReader, ranges: Map<Int, IntRange>, quran: QuranRepository): Boolean {
        if (ranges.isEmpty() || ranges.keys.any { !reader.supportsChapter(it.toString()) }) return false
        val source = resolver.sources[reader.sourceId] ?: return false
        return if (reader.needsEditions) source.editions(reader).any { variant ->
            try { externalReader(variant, ranges, quran) }
            catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
        }
        else verify(null, StudioReciter(reader.sourceId, reader.id, reader.name), ranges, quran)
    }

    suspend fun verify(native: QuranChapterReciter?, edition: StudioReciter?, ranges: Map<Int, IntRange>, quran: QuranRepository): Boolean {
        if ((native == null) == (edition == null) || ranges.isEmpty()) return false
        if (edition == null && native?.riwayah != "حفص عن عاصم") return false
        val publisher = edition?.sourceId ?: "quran.com"
        val id = edition?.editionId ?: native!!.id.toString()
        for ((chapter, range) in ranges) {
            if (range.isEmpty() || range.first < 1 || range.last > QuranStructure.ayahCount(chapter)) return false
            val key = "$publisher\n$id\n$chapter:${range.first}-${range.last}"
            val complete = locks[key.hashCode() and (locks.size - 1)].withLock {
                quran.ensureChapter(chapter)
                val verses = quran.verses(chapter).filter { it.number in range }
                if (verses.map { it.number } != range.toList()) return@withLock false
                // New selections always consult the latest publisher snapshot, including the
                // last verified response offline. A page saved by a project is not a catalog.
                val reciter = edition ?: StudioReciter("quran.com", id, native!!.name)
                val resolved = try { resolver.resolve(reciter, chapter, range, verses.associate { it.number to it.publisherTokens().size }) }
                catch (cancel: CancellationException) { throw cancel } catch (_: IOException) { return@withLock false }
                val clocks = when (resolved) {
                    is StudioSourceAudio.VerseFiles -> resolved.timings
                    is StudioSourceAudio.ChapterFile -> resolved.timings
                }
                val needsBasmalah = chapter !in setOf(1, 9) && range.first == 1 && ranges[1] == 1..1
                withContext(Dispatchers.Default) {
                    completeVerseClocks(verses, clocks) && (!needsBasmalah || clocks.first().let { timing ->
                        timing.recordingOpening.basmalahReplacement(timing.words.first().startMs) != null
                    })
                }
            }
            if (!complete) return false
        }
        return true
    }

}

internal fun sourceRecordHasWordClocks(record: JSONObject, chapter: Int, ayah: Int, count: Int): Boolean {
    val declared = record.optJSONArray("wordTimedAyahs")
    if (declared != null) return (0 until declared.length()).any { declared.optInt(it) == ayah }
    val reference = "$chapter:$ayah"
    if (record.optString("verse_key") == reference && record.has("segments")) {
        val segments = record.optJSONArray("segments") ?: return false
        val positions = (0 until segments.length()).mapNotNull { index ->
            val row = segments.optJSONArray(index) ?: return@mapNotNull null
            val word = row.optInt(0, -1)
            if (row.length() != 4 || row.optInt(1, -1) != word + 1) return@mapNotNull null
            QuranWordAudioTiming(word + 1, row.optLong(2, -1), row.optLong(3, -1))
        }
        return positions.size == segments.length() && completeWordClocks(count, positions)
    }
    val rows = record.optJSONArray("timestamps") ?: return false
    val matching = (0 until rows.length()).mapNotNull(rows::optJSONObject).firstOrNull { it.optString("verse_key") == reference }
    val segments = matching?.optJSONArray("segments") ?: return false
    val clocks = (0 until segments.length()).mapNotNull { index ->
        val row = segments.optJSONArray(index)?.takeIf { it.length() == 3 } ?: return@mapNotNull null
        QuranWordAudioTiming(row.optInt(0, -1), row.optLong(1, -1), row.optLong(2, -1))
    }
    return completeWordClocks(count, clocks)
}
