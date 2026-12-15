package com.bayan.studio.ui.listening

import com.bayan.studio.data.PublicAsset
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.QuranStructure
import com.bayan.studio.data.QuranWordAudioTiming
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

// Snapshot the publisher's release tag so an index update cannot switch archives mid-request.
internal suspend fun PublicAssetCache.quaRelease(): String {
    val tag = catalog("https://api.github.com/repos/QUD-Technologies/quranic-universal-audio/releases/latest", 1024 * 1024) {
        JSONObject(it).getString("tag_name").also { name -> require(name.matches(Regex("[A-Za-z0-9_.-]{1,80}")) && ".." !in name) }
    }
    return "https://github.com/QUD-Technologies/quranic-universal-audio/releases/download/$tag"
}
private const val QuaArchiveLimit = 4 * 1024 * 1024
private const val QuaEntryLimit = 2 * 1024 * 1024
private val quaSlug = Regex("[a-z0-9][a-z0-9_-]{0,127}")

internal suspend fun PublicAssetCache.quaPublishedTiming(
    track: ListeningTrackId,
    recordingUrl: String,
): List<ListeningVerseTiming> {
    if (track.ayahs != null) return emptyList()
    val chapter = track.chapterId.chapterOrdinal() ?: return emptyList()
    val recording = httpsListeningUrl(recordingUrl) ?: return emptyList()
    if (!URI(recording).path.orEmpty().endsWith(".mp3", ignoreCase = true)) return emptyList()
    return try {
        val release = quaRelease()
        val (edition, offset) = catalog("$release/catalog.json", QuaArchiveLimit) { raw ->
            val catalog = JSONObject(raw)
            check(catalog.optInt("schema_version") == 3)
            catalog.getJSONArray("recitations").objects().mapNotNull { entry ->
                if (!entry.matchesQuaRecording(chapter, recording)) return@mapNotNull null
                val slug = entry.text("slug")?.takeIf(quaSlug::matches) ?: return@mapNotNull null
                slug to entry.quaChapterOffset(chapter)
            }
        }.singleOrNull() ?: return emptyList()
        get("$release/$edition.zip", PublicAsset.CATALOG, QuaArchiveLimit, refreshable = false) { archive ->
            val (metadata, verses, words) = readQuaArchive(archive)
            check(metadata.text("slug") == edition && metadata.matchesQuaRecording(chapter, recording) &&
                metadata.quaChapterOffset(chapter) == offset)
            val verseTiming = parseQuaVerseTimings(verses, edition, chapter, offsetMs = offset)
            if (verseTiming.isEmpty() || words == null) return@get verseTiming
            val wordTiming = runCatching {
                parseQuaVerseTimings(readQuaJson(words, QuaArchiveLimit), edition, chapter, offset, includeWords = true)
            }.getOrDefault(emptyList())
            wordTiming.takeIf { rows -> rows.map { it.copy(words = emptyList()) } == verseTiming } ?: verseTiming
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }
}

private fun JSONObject.matchesQuaRecording(chapter: Int, recording: String): Boolean =
    optInt("schema_version") == 3 && text("audio_category") == "by_surah" &&
        text("quality") == "verified" && text("riwayah") == "hafs_an_asim" &&
        optJSONObject("audio")?.optJSONObject("chapter_urls")?.text(chapter.toString()) == recording

private fun JSONObject.quaChapterOffset(chapter: Int): Long {
    val offset = getJSONObject("audio").optJSONObject("chapter_offsets_ms")?.opt(chapter.toString()) ?: return 0L
    return checkNotNull(quaTime(offset)).also { check(it in 0 until QuranStructure.MAX_TIMELINE_MS) }
}

private data class QuaArchive(val catalog: JSONObject, val verses: JSONObject, val words: ByteArray?)

private fun readQuaArchive(archive: ByteArray): QuaArchive {
    var catalog: ByteArray? = null
    var compressedVerses: ByteArray? = null
    var compressedWords: ByteArray? = null
    try {
        ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
            repeat(12) {
                val entry = zip.nextEntry ?: return@use
                when (entry.name) {
                    "catalog.json" -> catalog = zip.readQuaEntry(64 * 1024)
                    "verse_timestamps.json.gz" -> compressedVerses = zip.readQuaEntry(QuaEntryLimit)
                    "word_timestamps.json.gz" -> compressedWords = zip.readQuaEntry(QuaEntryLimit)
                    else -> zip.readQuaEntry(QuaEntryLimit, keep = false)
                }
                if (catalog != null && compressedVerses != null && compressedWords != null) return@use
            }
        }
    } catch (error: IOException) {
        if (catalog == null || compressedVerses == null) throw error
    }
    val metadata = JSONObject(checkNotNull(catalog).toString(Charsets.UTF_8))
    return QuaArchive(metadata, readQuaJson(checkNotNull(compressedVerses), QuaEntryLimit), compressedWords)
}

private fun readQuaJson(compressed: ByteArray, limit: Int): JSONObject =
    GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
        JSONObject(gzip.readQuaEntry(limit).toString(Charsets.UTF_8))
    }

private fun InputStream.readQuaEntry(limit: Int, keep: Boolean = true): ByteArray {
    val output = if (keep) ByteArrayOutputStream() else null
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val count = read(buffer)
        if (count < 0) return output?.toByteArray() ?: ByteArray(0)
        total += count
        if (total > limit) throw IOException("حجم ملف توقيت التلاوة أكبر من الحد المدعوم.")
        output?.write(buffer, 0, count)
    }
}

internal fun parseQuaVerseTimings(
    data: JSONObject,
    edition: String,
    chapter: Int,
    offsetMs: Long = 0,
    includeWords: Boolean = false,
): List<ListeningVerseTiming> {
    val metadata = data.getJSONObject("_meta")
    check(metadata.optInt("schema_version") == 3 && metadata.text("slug") == edition)
    check(metadata.text("audio_category") == "by_surah" && metadata.text("riwayah") == "hafs")
    check(metadata.text("tier") == if (includeWords) "word" else "verse")
    check(metadata.text("units") == "ms")
    val sourceRows = data.getJSONArray("rows")
    val chapterPrefix = "$chapter:"
    val verseCount = QuranStructure.ayahCount(chapter)
    val result = ArrayList<ListeningVerseTiming>(verseCount)
    val maximumRelativeTime = QuranStructure.MAX_TIMELINE_MS - offsetMs
    for (index in 0 until sourceRows.length()) {
        val row = sourceRows.optJSONArray(index) ?: return emptyList()
        val reference = row.optString(0)
        if (!reference.startsWith(chapterPrefix) || row.opt(3) == false) continue
        val number = result.size + 1
        if (reference != "$chapterPrefix$number" || number > verseCount || row.opt(3) != true) return emptyList()
        val start = row.quaTime(1)?.takeIf { it in 0 until maximumRelativeTime } ?: return emptyList()
        val end = row.quaTime(2)?.takeIf { it in start + 1..maximumRelativeTime } ?: return emptyList()
        if (start + offsetMs < (result.lastOrNull()?.endMs ?: 0)) return emptyList()
        val words = if (includeWords) readQuaWords(row.optJSONArray(5), start, end) else emptyList()
        result += ListeningVerseTiming(number, start + offsetMs, end + offsetMs, words = words.map {
            it.copy(startMs = it.startMs + offsetMs, endMs = it.endMs + offsetMs)
        })
    }
    return result.takeIf { it.size == verseCount }.orEmpty()
}

private fun readQuaWords(rows: JSONArray?, verseStart: Long, verseEnd: Long): List<QuranWordAudioTiming> {
    if (rows == null || rows.length() !in 1..1000) return emptyList()
    val words = ArrayList<QuranWordAudioTiming>(rows.length())
    var lastEnd = verseStart
    var highestWord = 0
    for (index in 0 until rows.length()) {
        val row = rows.optJSONArray(index)?.takeIf { it.length() == 3 } ?: return emptyList()
        val number = row.quaTime(0)?.takeIf { it in 1L..(highestWord + 1).toLong() }?.toInt() ?: return emptyList()
        val start = row.quaTime(1)?.takeIf { it in lastEnd until verseEnd } ?: return emptyList()
        val end = row.quaTime(2)?.takeIf { it in start + 1..verseEnd } ?: return emptyList()
        words += QuranWordAudioTiming(number, start, end)
        highestWord = maxOf(highestWord, number)
        lastEnd = end
    }
    return words
}

private fun JSONArray.quaTime(index: Int): Long? = quaTime(opt(index))

private fun quaTime(value: Any?): Long? = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}
