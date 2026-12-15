package com.bayan.studio.ui.listening

import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.QuranStructure
import com.bayan.studio.data.QuranWordAudioTiming
import com.bayan.studio.data.RecitationOpening
import com.bayan.studio.data.PublicAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

// Bind a refreshed publisher index and its clocks to the same immutable dataset revision.
internal const val Mp3QuranWordDataset = "https://huggingface.co/datasets/voltarostudio/quran-word-timings-mp3quran"
private suspend fun PublicAssetCache.mp3WordRoot() =
    "$Mp3QuranWordDataset/resolve/${datasetRevision("voltarostudio/quran-word-timings-mp3quran")}"
private val legacyMp3QuranHost = Regex("server[0-9]+\\.mp3quran\\.net")
private val mp3QuranCdnPath = Regex("/audio/[a-z0-9/_-]+/[0-9]{3}\\.mp3")
private val hafsWordEdition = Regex("^([a-z0-9_-]{1,100}),[0-9]*,hafs,.*,(https://cdn\\.mp3quran\\.net/[a-z0-9/_-]+/)$")

internal suspend fun PublicAssetCache.mp3QuranWordFolders(): Map<String, Int> =
    catalog("${mp3WordRoot()}/reciters.csv", 128 * 1024) { csv ->
        csv.lineSequence().mapNotNull { line ->
            val folder = hafsWordEdition.matchEntire(line.trimEnd())?.groupValues?.get(2) ?: return@mapNotNull null
            val chapters = line.substringBeforeLast(',').substringAfterLast(',').toIntOrNull()?.takeIf { it in 1..114 }
            chapters?.let { folder to it }
        }.toMap()
    }

/** A legacy server is an alias only when MP3Quran itself advertises a permanent redirect. */
internal suspend fun PublicAssetCache.mp3QuranTimingUrl(track: ListeningTrackId, original: String): String {
    val chapter = track.chapterId.chapterOrdinal() ?: return original
    val recording = httpsListeningUrl(original)?.let(::URI) ?: return original
    if (!legacyMp3QuranHost.matches(recording.host) || recording.rawQuery != null || recording.rawFragment != null ||
        recording.port != -1 || !recording.path.endsWith("/${chapter.toString().padStart(3, '0')}.mp3")
    ) return original
    return try {
        val alias = rememberJson(
            "$original#mp3quran-permanent-redirect",
            validate = { check(mp3QuranCdnRecording(it.getString("recording"), chapter) != null) },
        ) {
            withContext(Dispatchers.IO) {
                val connection = recording.toURL().openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.requestMethod = "HEAD"
                connection.connectTimeout = 3_000
                connection.readTimeout = 4_000
                try {
                    check(connection.responseCode == HttpURLConnection.HTTP_MOVED_PERM || connection.responseCode == 308)
                    val target = connection.getHeaderField("Location") ?: error("Missing recording redirect.")
                    JSONObject().put("recording", recording.resolve(target).toString())
                } finally {
                    connection.disconnect()
                }
            }
        }
        alias.getString("recording")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        original
    }
}

internal data class Mp3QuranAlignment(val root: String, val edition: String, val chapter: Int)

internal suspend fun PublicAssetCache.mp3QuranAlignment(track: ListeningTrackId, recordingUrl: String): Mp3QuranAlignment? {
    if (track.ayahs != null) return null
    val chapter = track.chapterId.chapterOrdinal() ?: return null
    val recording = mp3QuranCdnRecording(recordingUrl, chapter) ?: return null
    val root = mp3WordRoot()
    val edition = catalog("$root/reciters.csv", 128 * 1024) { csv ->
        findMp3QuranWordEdition(csv, chapter, recording).orEmpty()
    }.ifEmpty { return null }
    return Mp3QuranAlignment(root, edition, chapter)
}

internal fun findMp3QuranWordEdition(csv: String, chapter: Int, recordingUrl: String): String? {
    val recording = mp3QuranCdnRecording(recordingUrl, chapter) ?: return null
    val filename = "${chapter.toString().padStart(3, '0')}.mp3"
    return csv.lineSequence().mapNotNull { line ->
        val match = hafsWordEdition.matchEntire(line.trimEnd()) ?: return@mapNotNull null
        match.groupValues[1].takeIf { match.groupValues[2] + filename == recording }
    }.distinct().singleOrNull()
}

internal suspend fun PublicAssetCache.mp3QuranPublishedWords(alignment: Mp3QuranAlignment): List<ListeningVerseTiming> {
    val (root, edition, chapter) = alignment
    val filename = chapter.toString().padStart(3, '0')
    return catalog("$root/timings/$edition/$filename.json", 1024 * 1024) {
        parseMp3QuranPublishedWords(chapter, JSONObject(it))
    }
}

private fun mp3QuranCdnRecording(value: String, chapter: Int): String? {
    val valid = httpsListeningUrl(value) ?: return null
    val uri = URI(valid)
    return valid.takeIf {
        uri.host == "cdn.mp3quran.net" && uri.rawQuery == null && uri.rawFragment == null && uri.port == -1 &&
            mp3QuranCdnPath.matches(uri.rawPath) && uri.rawPath.endsWith("/${chapter.toString().padStart(3, '0')}.mp3")
    }
}

internal fun parseMp3QuranPublishedWords(chapter: Int, data: JSONObject): List<ListeningVerseTiming> {
    val count = QuranStructure.ayahCount(chapter)
    val result = ArrayList<ListeningVerseTiming>(count)
    for (ayah in 1..count) {
        val entries = data.optJSONArray(ayah.toString()) ?: return emptyList()
        if (entries.length() !in 1..1_000) return emptyList()
        val words = ArrayList<QuranWordAudioTiming>(entries.length())
        var allWordsReliable = true
        var highestWord = 0
        var lastStart = -1L
        for (index in 0 until entries.length()) {
            val row = entries.optJSONArray(index)?.takeIf { it.length() == 4 } ?: return emptyList()
            val word = mp3WordInteger(row.opt(0))?.takeIf { it in 1L..(highestWord + 1).toLong() }?.toInt()
                ?: return emptyList()
            val start = mp3WordInteger(row.opt(1))?.takeIf { it in lastStart + 1 until QuranStructure.MAX_TIMELINE_MS }
                ?: return emptyList()
            val end = mp3WordInteger(row.opt(2))?.takeIf { it in start + 1..QuranStructure.MAX_TIMELINE_MS }
                ?: return emptyList()
            val confidence = (row.opt(3) as? Number)?.toDouble()?.takeIf { it in 0.0..1.0 } ?: return emptyList()
            if (confidence < 0.5) allWordsReliable = false
            words += QuranWordAudioTiming(word, start, end)
            highestWord = maxOf(highestWord, word)
            lastStart = start
        }
        result += ListeningVerseTiming(
            number = ayah,
            startMs = words.first().startMs,
            endMs = words.maxOf(QuranWordAudioTiming::endMs),
            words = if (allWordsReliable) words else emptyList(),
        )
    }
    if (result.zipWithNext().any { (current, next) -> current.startMs >= next.startMs }) return emptyList()
    return result.mapIndexed { index, timing ->
        val nextStart = result.getOrNull(index + 1)?.startMs ?: return@mapIndexed timing
        val end = checkNotNull(timing.endMs)
        if (end <= nextStart) return@mapIndexed timing
        // Adjacent spoken sounds can overlap briefly. A late word starting inside the next
        // ayah is a conflicting alignment; retain the published next start as a verse boundary.
        if (timing.words.isNotEmpty() && timing.words.last().startMs < nextStart && end - nextStart <= 250L) timing
        else timing.copy(endMs = nextStart, words = emptyList())
    }
}

private fun mp3WordInteger(value: Any?): Long? = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}

/** These CSVs have numeric fields and a slug. Match their named columns within one published revision. */
internal fun openingCsvRows(csv: String, edition: String, chapter: Int): List<Map<String, String>> {
    val lines = csv.lineSequence().iterator()
    if (!lines.hasNext()) return emptyList()
    val header = lines.next().trimEnd().split(',')
    if (header.distinct().size != header.size) return emptyList()
    val reader = header.indexOf("reciter")
    val surah = header.indexOf("surah")
    if (reader < 0 || surah < 0) return emptyList()
    return buildList {
        for (line in lines) {
            if (reader == 0 && !line.startsWith("$edition,")) continue
            val values = line.trimEnd().split(',')
            if (values.size == header.size && values[reader] == edition && values[surah].toIntOrNull() == chapter)
                add(header.zip(values).toMap())
        }
    }
}

internal fun mp3RecordingOpening(chapter: Int, row: Map<String, String>, phrase: Map<String, String>?,
    basmalah: List<Map<String, String>>): RecitationOpening? {
    val first = row["first_word_ms"]?.toLongOrNull()?.takeIf { it in 0..QuranStructure.MAX_TIMELINE_MS } ?: return null
    if (listOf("has_istiadha", "has_basmala").any { row[it] !in setOf("", "0", "1") }) return null
    val hasIsti = row["has_istiadha"] == "1"
    val istiEnd = row["istiadha_end_ms"]?.toLongOrNull()?.takeIf { hasIsti && it in 1..first }
    val istiStart = phrase?.get("start_ms")?.toLongOrNull()?.takeIf { start -> istiEnd != null && start in 0 until istiEnd &&
        phrase["end_ms"]?.toLongOrNull() == istiEnd && phrase["confidence"]?.toDoubleOrNull()?.let { it in 0.5..1.0 } == true } ?: 0L
    // In Hafs the basmalah of Al-Fatihah is ayah 1 itself, already present on the verse clock.
    val hasBasm = if (chapter == 1) false else when (row["has_basmala"]) { "0" -> false; "1" -> true; else -> null }
    val clocks = basmalah.mapNotNull { word ->
        val index = word["word"]?.toIntOrNull() ?: return@mapNotNull null
        val start = word["start_ms"]?.toLongOrNull() ?: return@mapNotNull null
        val end = word["end_ms"]?.toLongOrNull() ?: return@mapNotNull null
        if (word["confidence"]?.toDoubleOrNull()?.let { it in 0.5..1.0 } != true) null else QuranWordAudioTiming(index, start, end)
    }
    val basmStart = if (hasBasm == true) (if (row["has_istiadha"] == "0") 0L else istiEnd)?.takeIf { it < first } else null
    val bare = RecitationOpening(first, hasBasm, istiStart, istiEnd, basmalahStartMs = basmStart,
        hasIstiadha = when (row["has_istiadha"]) { "0" -> false; "1" -> true; else -> null })
    return if (basmalah.size == 4 && clocks.size == 4) runCatching { bare.copy(basmalahWords = clocks) }.getOrDefault(bare) else bare
}

internal suspend fun PublicAssetCache.mp3PublishedOpening(alignment: Mp3QuranAlignment): RecitationOpening? {
    val (root, edition, chapter) = alignment
    return try {
        suspend fun rows(file: String, limit: Int) = get("$root/$file", PublicAsset.CATALOG, limit, refreshable = false) {
            openingCsvRows(it.toString(Charsets.UTF_8), edition, chapter)
        }
        val row = rows("openings.csv", 2 * 1024 * 1024).singleOrNull() ?: return null
        suspend fun optional(file: String, limit: Int): List<Map<String, String>> = try { rows(file, limit) }
            catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { emptyList() }
        val phrase = if (row["has_istiadha"] == "1") optional("istiadha.csv", 128 * 1024).singleOrNull() else null
        val words = if (chapter != 1 && row["has_basmala"] == "1") optional("basmala_words.csv", 4 * 1024 * 1024) else emptyList()
        mp3RecordingOpening(chapter, row, phrase, words)
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
}
