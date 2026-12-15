package com.bayan.studio.data

import android.os.SystemClock
import android.util.LruCache
import com.bayan.studio.ui.listening.ListeningAyahRange
import com.bayan.studio.ui.listening.ListeningReader
import com.bayan.studio.ui.listening.ListeningSource
import com.bayan.studio.ui.listening.ListeningTrackId
import com.bayan.studio.ui.listening.ReaderTiming
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Check the exact edition and requested ayahs. A slow, long TV cycle gets a deadline per chapter. */
internal suspend fun StudioSourceAudioResolver.validateStudioRanges(reciter: StudioReciter, ranges: Map<Int, IntRange>) {
    if (ranges.isEmpty()) return
    val local = pageStore.listeningInventory().map { it.trackId }.filter { it.sourceId == reciter.sourceId && it.readerId == reciter.editionId }
    val needed = ranges.filter { (chapter, range) ->
        local.none { it.chapterId == chapter.toString() &&
            (it.ayahs == null || range.first >= it.ayahs.first && range.last <= it.ayahs.last) } &&
            !(chapter == 1 && range == 1..1 && pageStore.listeningRecording(
                ListeningTrackId(reciter.sourceId, reciter.editionId, "1", ListeningAyahRange(1, 1))) != null)
    }
    if (needed.isEmpty()) return
    val source = sources[reciter.sourceId] ?: throw IOException("مصدر التلاوة غير متاح.")
    if (needed.size > 2) {
        val complete = try {
            when (reciter.sourceId) {
                "everyayah.com" -> source.availableChapterIds(reciter.editionId)
                "audio.qud.dev", "mp3quran.net", "tvquran.com" ->
                    source.catalog().readers.firstOrNull { it.id == reciter.editionId }?.timedChapterIds
                else -> null
            }
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
        if (complete != null && needed.keys.all { it.toString() in complete }) {
            // A complete publisher manifest establishes range coverage. Verify the selected
            // edition's actual timing format before accepting it for a whole cycle.
            val first = needed.entries.first()
            resolve(reciter, first.key, first.value)
            return
        }
    }
    coroutineScope {
        val permits = Semaphore(3)
        needed.map { (chapter, range) -> async {
            permits.withPermit {
                withTimeoutOrNull(40_000) { resolve(reciter, chapter, range) }
                    ?: throw IOException("انتهت مهلة التحقق من توقيت السورة $chapter.")
            }
        } }.awaitAll()
    }
}

/** The same publisher recording and its verified Hafs text are required for a synchronization badge. */
private suspend fun ListeningSource.probeStudioTiming(reader: ListeningReader, requestedChapter: Int?): ReaderTiming? {
    if (requestedChapter == null || requestedChapter.toString() in reader.timedChapterIds.orEmpty()) reader.timing?.let { return it }
    if (reader.needsEditions) return null
    val chapter = requestedChapter?.toString() ?: (reader.chapterIds ?: availableChapterIds(reader.id))
        .mapNotNull(String::toIntOrNull).minOrNull()?.toString() ?: return null
    if (!reader.supportsChapter(chapter)) return null
    val track = ListeningTrackId(id, reader.id, chapter)
    if (id == "everyayah.com" || id == "alquran.cloud") {
        if (!usesCanonicalText(track)) return null
        val count = QuranStructure.ayahCount(chapter.toInt())
        val files = studioVerseFiles(track.copy(ayahs = ListeningAyahRange(1, count)))
        return (reader.timing ?: ReaderTiming.AYAH).takeIf { files?.size == count }
    }
    val uri = recording(track)
    val origin = recordingOrigin(track, uri) ?: return null
    val clocks = synchronizedVerses(track, origin)
    if (clocks.size != QuranStructure.ayahCount(chapter.toInt()) ||
        clocks.withIndex().any { (index, clock) -> clock.number != index + 1 || clock.endMs == null } ||
        !(clocks.all { it.usesQuaTiming } || usesCanonicalText(track))) return null
    return if (clocks.any { it.words.isNotEmpty() }) ReaderTiming.WORD else ReaderTiming.AYAH
}

internal object ReaderTimingLookup {
    private data class Key(val source: ListeningSource, val edition: String, val chapter: Int?, val window: Long)
    private data class Entry(val value: ReaderTiming?, val expiresAt: Long)
    private val cache = LruCache<Key, Entry>(1024)
    private val locks = Array(32) { Mutex() }
    private val permits = Semaphore(3)

    suspend fun forRanges(source: ListeningSource, reader: ListeningReader, ranges: Map<Int, IntRange>): ReaderTiming? {
        if (ranges.isEmpty()) return timing(source, reader)
        if (ranges.keys.any { !reader.supportsChapter(it.toString()) }) return null
        return try {
            if (reader.needsEditions) {
                return source.editions(reader).firstNotNullOfOrNull { forRanges(source, it, ranges) }
            }
            val covered = if (reader.timing != null && (ranges.size > 2 || source.id == "everyayah.com"))
                source.timedChapterIds(reader) else reader.timedChapterIds
            if (covered != null && ranges.keys.all { it.toString() in covered }) return reader.timing
            var level = reader.timing.takeIf { ranges.keys.any { it.toString() in covered.orEmpty() } }
            for ((chapter, range) in ranges) {
                if (covered?.contains(chapter.toString()) == true) continue
                val checked = if (source.id in setOf("everyayah.com", "alquran.cloud") && range.count() < QuranStructure.ayahCount(chapter)) {
                    val track = ListeningTrackId(source.id, reader.id, chapter.toString(), ListeningAyahRange(range.first, range.last))
                    reader.timing?.takeIf { source.usesCanonicalText(track) && source.studioVerseFiles(track)?.size == range.count() }
                } else timing(source, reader, chapter)
                if (checked == null) return null
                level = level?.let { minOf(it, checked) } ?: checked
            }
            level
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
    }

    suspend fun timing(source: ListeningSource, reader: ListeningReader, chapter: Int? = null): ReaderTiming? {
        if (chapter != null && !reader.supportsChapter(chapter.toString())) return null
        if (chapter == null || chapter.toString() in reader.timedChapterIds.orEmpty()) reader.timing?.let { return it }
        val key = Key(source, reader.id, chapter, System.currentTimeMillis() / PUBLISHER_METADATA_AGE_MS)
        return locks[key.hashCode() and (locks.size - 1)].withLock {
            val now = SystemClock.elapsedRealtime()
            cache.get(key)?.takeIf { now < it.expiresAt }?.let { return@withLock it.value }
            val result = try {
                permits.withPermit {
                    withTimeoutOrNull(30_000) {
                        if (reader.needsEditions) source.editions(reader).maxOfOrNull { edition ->
                            source.probeStudioTiming(edition, chapter)?.ordinal ?: -1
                        }?.let { ReaderTiming.entries.getOrNull(it) } else source.probeStudioTiming(reader, chapter)
                    }
                }
            } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
            cache.put(key, Entry(result, now + if (result == null) 300_000L else 86_400_000L))
            result
        }
    }
}
