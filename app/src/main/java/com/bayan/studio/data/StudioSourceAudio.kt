package com.bayan.studio.data

import android.content.Context
import android.net.Uri
import com.bayan.studio.ui.listening.ListeningAyahRange
import com.bayan.studio.ui.listening.ListeningTrackId
import com.bayan.studio.ui.listening.ListeningVerseTiming
import com.bayan.studio.ui.listening.ListeningDownloadStore
import com.bayan.studio.ui.listening.LocalListeningRecording
import com.bayan.studio.ui.listening.everyAyahPublishedTiming
import com.bayan.studio.ui.listening.everyAyahOpeningFile
import com.bayan.studio.ui.listening.httpsListeningUrl
import com.bayan.studio.ui.listening.ListeningSourceDirectory
import com.bayan.studio.ui.listening.ListeningSource
import com.bayan.studio.ui.listening.parseListeningVerseTimings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest

internal sealed interface StudioSourceAudio {
    data class VerseFiles(val files: List<Uri>, val origins: List<Uri>, val timings: List<ListeningVerseTiming>,
        val openingFile: Uri? = null) : StudioSourceAudio
    data class ChapterFile(val recording: Uri, val origin: String, val timings: List<ListeningVerseTiming>,
        val revision: String = "", val fileSize: Long = 0L, val media: PublishedRecordingAsset? = null,
        val publishedDuration: Long = 0L) : StudioSourceAudio
}

private fun sourceDigest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
    .joinToString("") { "%02x".format(it) }

internal fun StudioSourceAudio.proof(): String = when (this) {
    is StudioSourceAudio.ChapterFile -> revision
    is StudioSourceAudio.VerseFiles -> sourceDigest(origins.joinToString("\n") + "\n" + timings.joinToString("\n") + "\n" + openingFile)
}

internal data class PublisherChapterRecording(val origin: String, val revision: String, val bytes: Long,
    val timings: List<ListeningVerseTiming>, val durationMs: Long, val audioId: Long?)

/** The audio identity and all clocks must occur in the very same publisher response. */
internal fun confirmedChapterRecording(reader: Int, chapter: Int, wordCounts: Map<Int, Int>, audio: JSONObject): PublisherChapterRecording? {
    if (wordCounts.isEmpty() || audio.optInt("chapter_id") != chapter) return null
    if (!audio.isNull("reciter_id") && audio.optInt("reciter_id") != reader) return null
    val url = audio.optString("audio_url").takeIf { it.isNotBlank() }?.let { runCatching { resolveQuranAudioUrl(it) }.getOrNull() } ?: return null
    val rows = audio.optJSONArray("timestamps") ?: return null
    val selected = JSONArray()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: return null
        val ref = row.optString("verse_key")
        val ayah = ref.substringAfter(':', "").toIntOrNull()
        if ((ref == "$chapter:0" && 1 in wordCounts) || (ayah in wordCounts.keys && ref == "$chapter:$ayah")) selected.put(row)
    }
    val clocks = parseListeningVerseTimings(chapter, selected, { row -> row.optString("verse_key").substringAfter(':').toIntOrNull() },
        "timestamp_from", "timestamp_to", includesWords = true)
    if (clocks.map { it.number } != wordCounts.keys.sorted()) return null
    val rowsByKey = (0 until selected.length()).associate { index ->
        val row = selected.getJSONObject(index)
        row.getString("verse_key") to row
    }
    if (clocks.any { timing ->
            val raw = rowsByKey.getValue("$chapter:${timing.number}").optJSONArray("segments")
            raw?.length() != timing.words.size || !completeWordClocks(wordCounts.getValue(timing.number), timing.words)
        }) return null
    if (clocks.zipWithNext().any { (a, b) -> a.words.last().startMs > b.words.first().startMs }) return null
    val bytes = audio.optLong("file_size", 0L)
    val revision = sourceDigest("$reader/$chapter/$url/${audio.opt("id")}/$bytes/${audio.opt("duration")}/$rows")
    return PublisherChapterRecording(url, revision, bytes, clocks, audio.optLong("duration", 0L),
        (audio.opt("id") as? Number)?.toLong())
}

/** Playback's segment arrays can exist for a recording whose public content release has no word timings. */
internal fun PublisherChapterRecording.forPlayback(reader: Int, chapter: Int, playback: JSONObject): PublisherChapterRecording? {
    if (playback.optInt("chapter_id") != chapter || !playback.isNull("reciter_id") && playback.optInt("reciter_id") != reader) return null
    if (audioId != null && !playback.isNull("id") && playback.optLong("id") != audioId) return null
    val playbackUrl = runCatching { resolveQuranAudioUrl(playback.getString("audio_url")) }.getOrNull()
    if (origin != playbackUrl) return null
    val duration = playback.optLong("duration").takeIf { it > 0 } ?: durationMs
    val size = bytes.takeIf { it > 0 } ?: playback.optLong("file_size")
    return copy(revision = sourceDigest("$revision\n$duration\n$size"), bytes = size, durationMs = duration)
}

internal class StudioSourceAudioResolver(context: Context) {
    private val application = context.applicationContext
    private val cache = PublicAssetCache.from(application)
    private val quran = QuranAudioRepository(application)
    private val directory = ListeningSourceDirectory.from(application)
    val sources: Map<String, ListeningSource> get() = directory.current()
    internal val pageStore by lazy { QuranPageAudioRepository(context.applicationContext) }
    private val downloaded = ListeningDownloadStore(context)

    suspend fun localChapter(reciter: Int, chapter: Int): LocalListeningRecording? =
        downloaded.findRecording(ListeningTrackId("quran.com", reciter.toString(), chapter.toString()))

    suspend fun resolve(reciter: StudioReciter, chapter: Int, range: IntRange, wordCounts: Map<Int, Int>? = null): StudioSourceAudio {
        val provider = sources[reciter.sourceId] ?: throw IOException("مصدر التلاوة المحدد غير متاح.")
        val track = ListeningTrackId(provider.id, reciter.editionId, chapter.toString())
        val liveProof = wordCounts != null && cache.isOnline()
        if (provider.id == "quran.com" && wordCounts != null) {
            val reader = reciter.editionId.toInt()
            val release = cache.publishedStudioTiming(reader, chapter)
            val words = withContext(Dispatchers.Default) { confirmedChapterRecording(reader, chapter, wordCounts, release) }
                ?: throw IOException(missingStudioWords)
            val playback = quran.updatedChapterTiming("/chapter_recitations/$reader/$chapter?segments=true").getJSONObject("audio_file")
            val published = words.forPlayback(reader, chapter, playback) ?: throw IOException(missingStudioWords)
            val media = cache.recordingAsset(published.origin)
            // The catalog's file_size can describe an earlier encoding of the same rendition.
            // A different CDN length needs its own HTTP validator and a matching decoded duration.
            val resized = media?.takeIf { published.bytes > 0 && it.bytes != published.bytes }
            if (resized != null && (published.durationMs <= 0 || resized.etag.isEmpty() && resized.modified.isEmpty())) throw IOException(missingStudioWords)
            val local = if (liveProof) null else localChapter(reader, chapter)?.takeIf { it.origin == published.origin }?.parts?.singleOrNull()
            val revision = if (media == null) published.revision else sourceDigest(published.revision + "\n" + media)
            return StudioSourceAudio.ChapterFile(local ?: Uri.parse(media?.url ?: published.origin), published.origin, published.timings,
                revision, media?.bytes ?: published.bytes, media, published.durationMs.takeIf { resized != null } ?: 0L)
        }
        fun usableLocal(clocks: List<ListeningVerseTiming>): Boolean = clocks.isNotEmpty() &&
            (wordCounts == null || range.all { ayah -> clocks.firstOrNull { it.number == ayah }?.let {
                completeWordClocks(wordCounts[ayah] ?: 0, it.words)
            } == true })
        if (provider.id in setOf("everyayah.com", "alquran.cloud")) {
            if (!provider.usesCanonicalText(track)) throw IOException("رواية هذا الإصدار غير متوافقة مع نص الاستوديو.")
            val verseTrack = track.copy(ayahs = ListeningAyahRange(range.first, range.last))
            val local = if (liveProof) null else downloaded.findRecording(verseTrack)?.takeIf { it.parts.size == range.count() }
            val verseFiles = local?.parts ?: provider.studioVerseFiles(verseTrack)
            if (verseFiles != null) {
                if (verseFiles.size != range.count()) throw IOException("ملفات الآيات المطلوبة غير مكتملة.")
                val origins = local?.partOrigins ?: verseFiles
                val timings = if (wordCounts != null) cache.everyAyahPublishedTiming(verseTrack, origins)
                    else local?.timings.orEmpty().takeIf(::usableLocal) ?: cache.everyAyahPublishedTiming(verseTrack, origins)
                if (wordCounts == null || usableLocal(timings)) {
                    val opening = local?.opening?.takeIf { it.publisherPrelude }?.uri ?: cache.everyAyahOpeningFile(verseTrack, origins.firstOrNull())
                    return StudioSourceAudio.VerseFiles(verseFiles, origins, timings, opening)
                }
            }
        }
        val local = if (liveProof) null else downloaded.findRecording(track)?.takeIf { it.parts.size == 1 && it.origin != null }
        val recording = local?.parts?.single() ?: provider.recording(track)
        val origin = local?.origin ?: provider.recordingOrigin(track, recording)
        if (origin == null || httpsListeningUrl(origin) == null) throw IOException("رابط أصل تسجيل السورة غير متاح.")
        val retainedClocks = if (wordCounts != null) null else local?.timings.orEmpty().takeIf(::usableLocal)
        val complete = retainedClocks ?: provider.synchronizedVerses(track, origin)
        val clocks = complete.filter { it.number in range }
        if (clocks.map { it.number } != range.toList() || clocks.any { it.endMs == null }) {
            throw IOException("لم ينشر المصدر توقيتًا لكل الآيات المطلوبة لهذا التسجيل.")
        }
        if (retainedClocks == null && !clocks.all { it.usesQuaTiming } && !provider.usesCanonicalText(track)) {
            throw IOException("رواية هذا الإصدار غير متوافقة مع نص الاستوديو.")
        }
        if (local != null && retainedClocks == null) downloaded.retainVerseTiming(track, local, complete)
        val revision = if (wordCounts == null) "" else withContext(Dispatchers.Default) { sourceDigest(origin + "\n" + complete.joinToString("\n")) }
        return StudioSourceAudio.ChapterFile(recording, origin, clocks, revision)
    }
}
