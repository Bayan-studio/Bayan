package com.bayan.studio.ui.listening

import android.net.Uri
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.QuranStructure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Preserve each actual ayah file and its position. A chapter is eligible only if all ayahs exist. */
internal class EveryAyahListeningSource(private val cache: PublicAssetCache) : ListeningSource {
    override val id = "everyayah.com"
    override val name = "EveryAyah.com"
    private val root = "https://everyayah.com/data"
    private val ayahsByReader = ConcurrentHashMap<String, Map<String, Set<Int>>>()

    override suspend fun catalog(): ListeningCatalog = withContext(Dispatchers.IO) {
        val timed = try { cache.everyAyahTimings().second.keys }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { emptySet() }
        val response = cache.catalog("$root/recitations.js") { JSONObject(it).apply { check(length() > 0) } }
        val entries = response.keys().asSequence().mapNotNull { key ->
            val reciter = response.optJSONObject(key) ?: return@mapNotNull null
            val folder = reciter.text("subfolder")?.takeIf(::validFolder) ?: return@mapNotNull null
            val raw = reciter.text("name") ?: return@mapNotNull null
            // These entries include spoken translation, partial snippets or separate word files.
            if (excludedVariant.containsMatchIn(raw) || excludedVariant.containsMatchIn(folder)) return@mapNotNull null
            val styleMatch = variants.find(raw)
            val name = variants.replace(raw, "").trim()
            val detail = listOfNotNull(listeningStyle(styleMatch?.value), reciter.text("bitrate")).joinToString(" · ")
            val reader = ListeningReader(id, this@EveryAyahListeningSource.name, folder, name, detail, "$raw $name $detail",
                timing = if (folder in timed) ReaderTiming.WORD else ReaderTiming.AYAH)
            reader to reciter.text("bitrate")?.filter(Char::isDigit)?.toIntOrNull().orZero()
        }.toList()
        val selected = entries.sortedByDescending { it.second }
            .distinctBy { (reader, _) -> reader.id }
            .map { it.first }
        ListeningCatalog(emptyList(), selected)
    }

    override suspend fun availableChapterIds(readerId: String): Set<String> =
        availableAyahs(readerId).filter { (id, ayahs) ->
            ayahs.size == QuranStructure.ayahCount(id.toInt())
        }.keys

    override suspend fun timedChapterIds(reader: ListeningReader): Set<String> = availableChapterIds(reader.id)

    override suspend fun randomExcerpt(readerId: String, chapterIds: Set<String>, random: Random): ListeningTrackId? {
        val availability = availableAyahs(readerId)
        val chapter = availability.keys.filter(chapterIds::contains).randomOrNull(random) ?: return null
        val ayahs = availability.getValue(chapter)
        val range = randomListeningAyahs(ayahs, QuranStructure.ayahCount(chapter.toInt()), random) ?: return null
        return ListeningTrackId(id, readerId, chapter, range)
    }

    private suspend fun availableAyahs(readerId: String): Map<String, Set<Int>> {
        require(validFolder(readerId))
        ayahsByReader[readerId]?.let { return it }
        return cache.catalog("$root/$readerId/", 6 * 1024 * 1024) {
            parseEveryAyahAvailability(it).also { chapters -> check(chapters.isNotEmpty()) }
        }
            .also { ayahsByReader[readerId] = it }
    }

    override suspend fun recording(track: ListeningTrackId): Uri =
        throw IOException("هذا المصدر يقدّم ملفًا لكل آية.")

    // The top-level recitation folders use Kufan ayah numbering, separate from /warsh/.
    override suspend fun usesCanonicalText(track: ListeningTrackId): Boolean =
        track.sourceId == id && validFolder(track.readerId) &&
            !excludedVariant.containsMatchIn(track.readerId)

    override suspend fun studioVerseFiles(track: ListeningTrackId): List<Uri> = recordingParts(track)

    override suspend fun recordingParts(track: ListeningTrackId): List<Uri> {
        require(track.sourceId == id && validFolder(track.readerId))
        val chapter = track.chapterId.chapterOrdinal() ?: throw IOException("مرجع السورة غير صالح.")
        val count = QuranStructure.ayahCount(chapter)
        val range = track.ayahs?.let { it.first..it.last } ?: (1..count)
        val available = availableAyahs(track.readerId)[track.chapterId].orEmpty()
        if (range.last > count || !available.containsAll(range.toList())) {
            throw IOException("بعض ملفات الآيات المطلوبة غير متاحة من EveryAyah.")
        }
        val prefix = track.chapterId.padStart(3, '0')
        return range.map { ayah ->
            Uri.parse("$root/${track.readerId}/$prefix${ayah.toString().padStart(3, '0')}.mp3")
        }
    }

    private fun validFolder(value: String): Boolean = value.length in 1..180 && value.all {
        it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_."
    } && !value.contains("..")

    private fun Int?.orZero() = this ?: 0

    private companion object {
        val variants = Regex("""(?:Murattal|Mujawwad|Muallim)""", RegexOption.IGNORE_CASE)
        val excludedVariant = Regex("""translation|translat|partial|word.?by.?word|quranexplorer|ketaballah""", RegexOption.IGNORE_CASE)
    }
}

private val verseFilename = Regex("""href="(?:[^"]*/)?(\d{3})(\d{3})\.mp3"""")

internal fun parseEveryAyahAvailability(page: String): Map<String, Set<Int>> {
    val result = mutableMapOf<String, MutableSet<Int>>()
    for (match in verseFilename.findAll(page)) {
        val chapter = match.groupValues[1].toInt()
        val ayah = match.groupValues[2].toInt()
        if (ayah in 1..QuranStructure.ayahCount(chapter)) {
            result.getOrPut(chapter.toString()) { mutableSetOf() }.add(ayah)
        }
    }
    return result
}
