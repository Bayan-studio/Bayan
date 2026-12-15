package com.bayan.studio.ui.listening

import android.content.Context
import android.net.Uri
import com.bayan.studio.data.QuranAudioRepository
import com.bayan.studio.data.QuranDataset
import com.bayan.studio.data.QuranOfflineStore
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.completeVerseClocks
import com.bayan.studio.data.chapterReciterPresentations
import com.bayan.studio.data.offlineQuranRecordingOriginPath
import com.bayan.studio.data.requireCompatibleChapterReciter
import com.bayan.studio.data.resolveQuranAudioUrl
import com.bayan.studio.ui.arabic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** A numeric chapter ID names a canonical surah. Archive recording IDs belong to the source and edition. */
internal data class ListeningTrackId(
    val sourceId: String,
    val readerId: String,
    val chapterId: String,
    val ayahs: ListeningAyahRange? = null,
)

internal data class ListeningAyahRange(val first: Int, val last: Int) {
    init { require(first > 0 && last >= first) }
}

internal data class ListeningTrack(
    val id: ListeningTrackId,
    val title: String,
    val readerName: String,
    val readerDetail: String?,
    val sourceName: String,
    val portraitUrl: String? = null,
    val personKey: String? = null,
)

internal val ListeningTrack.surahTitle: String get() = if (id.chapterId.chapterOrdinal() != null) "سورة $title" else title
internal val ListeningTrack.ayahLabel: String? get() = id.ayahs?.let {
    if (it.first == it.last) "الآية ${arabic(it.first)}" else "الآيات ${arabic(it.first)} إلى ${arabic(it.last)}"
}
internal fun ListeningTrack.displayTitle(): String = listOfNotNull(surahTitle, ayahLabel).joinToString(" · ")

internal data class ListeningChapter(val id: String, val title: String, val searchName: String, val ayahCount: Int)

internal enum class ReaderTiming(val label: String) {
    PUBLISHED("متزامن"), AYAH("مزامنة الآيات"), WORD("مزامنة الكلمات")
}

internal data class ListeningReader(
    val sourceId: String,
    val sourceName: String,
    val id: String,
    val name: String,
    val detail: String?,
    val searchName: String,
    val portraitUrl: String? = null,
    val chapterIds: Set<String>? = null,
    val needsEditions: Boolean = false,
    val personKey: String = listeningPersonKey(name),
    val timing: ReaderTiming? = null,
    val timedChapterIds: Set<String>? = null,
    val isArchive: Boolean = false,
    val publishedNames: Set<String> = emptySet(),
    val publisherPersonId: PublishedPersonId? = null,
) {
    val key: String get() = "$sourceId:$id"
    val nameIndex by lazy {
        com.bayan.studio.data.ReciterNameSearch((listOf(name, searchName, sourceName) + publishedNames).joinToString(" "))
    }

    fun supportsChapter(id: String): Boolean = !isArchive && chapterIds?.contains(id) != false
    fun ownsEditionKey(editionKey: String): Boolean = needsEditions && editionKey.startsWith("$key|")

    fun track(chapter: ListeningChapter) = ListeningTrack(ListeningTrackId(sourceId, id, chapter.id),
        chapter.title, name, detail, sourceName, portraitUrl, personKey)
}

internal data class ListeningCatalog(val chapters: List<ListeningChapter>, val readers: List<ListeningReader>)

internal data class ListeningArchivePage(val tracks: List<ListeningTrack>, val nextCursor: String? = null)
internal class StaleListeningArchiveCursor : IOException("تغيّر فهرس الأرشيف لدى المصدر. أعد تحميل التسجيلات.")

/** Source-specific IDs and availability stay separate from playlists and the playback queue. */
internal interface ListeningSource {
    val id: String
    val name: String
    val publishesChapterIndex: Boolean get() = false
    suspend fun catalog(): ListeningCatalog
    suspend fun editions(reader: ListeningReader): List<ListeningReader> = listOf(reader)
    suspend fun archivePage(reader: ListeningReader, cursor: String?): ListeningArchivePage? = null
    suspend fun availableChapterIds(readerId: String): Set<String>
    suspend fun timedChapterIds(reader: ListeningReader): Set<String>? = reader.timedChapterIds
    suspend fun randomExcerpt(readerId: String, chapterIds: Set<String>, random: Random): ListeningTrackId? = null
    suspend fun recording(track: ListeningTrackId): Uri
    suspend fun recordingOrigin(track: ListeningTrackId, recording: Uri): String? = httpsListeningUrl(recording.toString())
    suspend fun usesCanonicalText(track: ListeningTrackId): Boolean = false
    suspend fun synchronizedVerses(track: ListeningTrackId, recordingUrl: String): List<ListeningVerseTiming> = emptyList()
    suspend fun versePositions(track: ListeningTrackId, recordingUrl: String): List<ListeningVersePosition> =
        synchronizedVerses(track, recordingUrl).map(ListeningVerseTiming::seekPosition)
    suspend fun studioVerseFiles(track: ListeningTrackId): List<Uri>? = null
    suspend fun recordingParts(track: ListeningTrackId): List<Uri> {
        require(track.ayahs == null) { "هذا المصدر لا يوفّر المقطع المحفوظ." }
        return listOf(recording(track))
    }
}

internal class QuranComListeningSource(context: Context) : ListeningSource {
    override val publishesChapterIndex = true
    override val id = "quran.com"
    override val name = "Quran.com"
    private val api = QuranAudioRepository(context)
    private val offline = QuranOfflineStore(context)
    private val quran = QuranRepository(context)
    private val recordingsByReader = ConcurrentHashMap<Int, Map<Int, String>>()

    override suspend fun catalog(): ListeningCatalog = coroutineScope {
        val chapterResponse = async { api.requestJson("/chapters?language=en") }
        val readerResponse = async { api.publishedChapterReciters() }
        val chapters = withContext(Dispatchers.Default) { QuranDataset.chapters(chapterResponse.await()) }
            .map { ListeningChapter(it.id.toString(), it.name, it.englishName, it.ayahCount) }
        val readers = withContext(Dispatchers.Default) {
            val published = readerResponse.await()
            chapterReciterPresentations(published.map { it.copy(repeatsWords = false) })
        }.map { ListeningReader(id, name, it.id.toString(), it.name, it.detail, it.searchText, publishedNames = it.publishedNames) }
        ListeningCatalog(chapters, readers)
    }

    override suspend fun availableChapterIds(readerId: String): Set<String> =
        recordings(readerId.toInt()).keys.map(Int::toString).toSet()

    override suspend fun recording(track: ListeningTrackId): Uri {
        require(track.sourceId == id)
        val reader = track.readerId.toInt()
        val chapter = track.chapterId.toInt()
        require(reader > 0 && chapter in 1..114)
        offline.audioFile(reader, chapter)?.let { return Uri.fromFile(it) }
        val url = recordings(reader)[chapter]
            ?: throw IOException("لا يتوفر تسجيل لهذه السورة بصوت القارئ المحدد.")
        return Uri.parse(url)
    }

    override suspend fun recordingOrigin(track: ListeningTrackId, recording: Uri): String? {
        httpsListeningUrl(recording.toString())?.let { return it }
        val reader = track.readerId.toInt()
        val chapter = track.chapterId.toInt()
        val audio = offline.audioFile(reader, chapter) ?: return null
        if (Uri.fromFile(audio) != recording) return null
        return offline.readJson(offlineQuranRecordingOriginPath(reader, chapter))
            ?.optString("audio_url")?.takeIf(String::isNotBlank)
            ?.let { runCatching { resolveQuranAudioUrl(it) }.getOrNull() }
    }

    override suspend fun usesCanonicalText(track: ListeningTrackId): Boolean {
        val record = api.chapterReciterRecord(track.readerId.toInt())
        return try {
            requireCompatibleChapterReciter(record)
            true
        } catch (_: IOException) {
            false
        }
    }

    override suspend fun synchronizedVerses(track: ListeningTrackId, recordingUrl: String): List<ListeningVerseTiming> {
        require(track.sourceId == id && track.ayahs == null)
        val reader = track.readerId.toInt()
        val chapter = track.chapterId.toInt()
        val audio = api.playbackChapterAudio(reader, chapter)
        if (resolveQuranAudioUrl(audio.getString("audio_url")) != recordingUrl) return emptyList()
        quran.ensureChapter(chapter)
        val verses = quran.verses(chapter)
        return withContext(Dispatchers.Default) {
            val rows = audio.getJSONArray("timestamps")
            parseListeningVerseTimings(chapter, rows, { row ->
                val ref = row.optString("verse_key")
                ref.substringAfter(':', "").toIntOrNull()?.takeIf { ref.substringBefore(':') == track.chapterId }
            }, "timestamp_from", "timestamp_to", includesWords = true).map { timing ->
                val verse = verses.getOrNull(timing.number - 1)
                if (verse != null && completeVerseClocks(listOf(verse), listOf(timing))) timing else timing.copy(words = emptyList())
            }
        }
    }

    private suspend fun recordings(reader: Int): Map<Int, String> {
        require(reader > 0)
        recordingsByReader[reader]?.let { return it }
        val response = api.requestJson("/chapter_recitations/$reader")
        return withContext(Dispatchers.Default) { parseListeningRecordings(response) }
            .also { recordingsByReader[reader] = it }
    }
}

/** A finite chapter file can be listened to without the Studio's separate verse-clock requirement. */
internal fun parseListeningRecordings(response: JSONObject): Map<Int, String> {
    val files = response.optJSONArray("audio_files") ?: throw IOException("تعذّر قراءة تسجيلات القارئ من Quran.com.")
    val recordings = mutableMapOf<Int, String>()
    for (index in 0 until files.length()) {
        val audio = files.getJSONObject(index)
        if (audio.isNull("chapter_id") || audio.isNull("audio_url")) continue
        val chapter = audio.getInt("chapter_id")
        require(chapter in 1..114) { "مرجع سورة التسجيل غير صالح." }
        val url = resolveQuranAudioUrl(audio.getString("audio_url"))
        if (URI(url).path.endsWith(".m3u8", ignoreCase = true)) continue
        require(recordings.put(chapter, url) == null) { "توجد تسجيلات متعددة لرقم السورة نفسه." }
    }
    return recordings.toMap()
}
