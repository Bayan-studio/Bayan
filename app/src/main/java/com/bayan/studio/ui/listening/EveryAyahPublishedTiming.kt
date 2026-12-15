package com.bayan.studio.ui.listening

import android.net.Uri
import com.bayan.studio.data.PublicAsset
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.QuranWordAudioTiming
import com.bayan.studio.data.RecitationOpening
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.net.URI
import java.util.zip.GZIPInputStream

private const val EveryAyahDataset = "enver/quran-letter-timing-v10-ctc-makhraj"
private const val EveryAyahDatasetRoot = "https://huggingface.co/datasets/$EveryAyahDataset/resolve"
private const val EveryAyahCompressedLimit = 1024 * 1024
private const val EveryAyahJsonLimit = 2 * 1024 * 1024

internal data class EveryAyahTimingDataset(val split: String, val sha256: String)

private val hafsSource = Regex("""(?m)^\s*["']([a-z0-9_-]{1,100})["']\s*:\s*\(\s*hafs_verses\s*,\s*["']https://everyayah\.com/data/([A-Za-z0-9_-]{1,180})/["']\s*,\s*False\s*\)\s*,?\s*$""")

/** Read the alignment inputs as data. A name or another bitrate is never an audio-file match. */
internal fun everyAyahTimingEditions(inputs: String, files: JSONArray): Map<String, EveryAyahTimingDataset> {
    val checksums = files.objects().mapNotNull { row ->
        val path = row.text("path") ?: return@mapNotNull null
        val sha = row.optJSONObject("lfs")?.text("oid")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return@mapNotNull null
        path to sha
    }.toMap()
    return hafsSource.findAll(inputs).mapNotNull { match ->
        val (split, folder) = match.destructured
        checksums["raw_json/word_timing_$split.json.gz"]?.let { folder to EveryAyahTimingDataset(split, it) }
    }.groupBy({ it.first }, { it.second }).mapNotNull { (folder, datasets) -> datasets.distinct().singleOrNull()?.let { folder to it } }.toMap()
}

internal suspend fun PublicAssetCache.everyAyahTimings(): Pair<String, Map<String, EveryAyahTimingDataset>> {
    val revision = datasetRevision(EveryAyahDataset)
    val inputs = catalog("$EveryAyahDatasetRoot/$revision/aligner/gpu_align_v10_quran_ctc.py", 512 * 1024) { it }
    val files = catalog("https://huggingface.co/api/datasets/$EveryAyahDataset/tree/$revision/raw_json", 512 * 1024, ::JSONArray)
    return revision to everyAyahTimingEditions(inputs, files)
}

internal suspend fun PublicAssetCache.everyAyahPublishedTiming(
    track: ListeningTrackId,
    parts: List<Uri>,
): List<ListeningVerseTiming> {
    if (track.sourceId != "everyayah.com") return emptyList()
    val (revision, editions) = try { everyAyahTimings() }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { return emptyList() }
    val dataset = editions[track.readerId] ?: return emptyList()
    val chapter = track.chapterId.chapterOrdinal() ?: return emptyList()
    val positions = listeningVerseParts(track, parts.size)
    if (positions.isEmpty()) return emptyList()
    val prefix = chapter.toString().padStart(3, '0')
    for (position in positions) {
        val ayah = position.number.toString().padStart(3, '0')
        val exactUrl = "https://everyayah.com/data/${track.readerId}/$prefix$ayah.mp3"
        if (parts[position.mediaItemIndex].toString() != exactUrl) return emptyList()
    }
    val separate = positions.first().number == 1 && everyAyahOpeningFile(track, parts.first()) != null
    return try {
        val url = "$EveryAyahDatasetRoot/$revision/raw_json/word_timing_${dataset.split}.json.gz"
        get(url, PublicAsset.CATALOG, EveryAyahCompressedLimit, refreshable = false) { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(digest == dataset.sha256)
            val timings = decodeEveryAyahTiming(bytes)
            positions.map { position ->
                val words = parseEveryAyahWords(timings.optJSONArray("$chapter:${position.number}"))
                ListeningVerseTiming(
                    position.number, startMs = 0, endMs = null, mediaItemIndex = position.mediaItemIndex,
                    words = words, recordingOpening = if (separate && position.number == 1 && words.isNotEmpty())
                        RecitationOpening(words.first().startMs, separateVerseFile = true) else null,
                )
            }.takeIf { verses -> verses.any { it.words.isNotEmpty() } }.orEmpty()
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        emptyList()
    }
}

private val everyAyahOpeningLink = Regex("""(?i)\bhref\s*=\s*["']([^"']*/?\d{3}00[01]\.mp3)["']""")

/** A publisher-listed verse zero is its own complete recording. Its filename does not identify its speech. */
internal suspend fun PublicAssetCache.everyAyahOpeningFile(track: ListeningTrackId, firstOrigin: Uri?): Uri? {
    if (track.sourceId != "everyayah.com" || !track.startsAtFirstAyah()) return null
    val chapter = track.chapterId.chapterOrdinal() ?: return null
    val directory = "https://everyayah.com/data/${track.readerId}/"
    val prefix = chapter.toString().padStart(3, '0')
    if (firstOrigin?.toString() != "$directory${prefix}001.mp3") return null
    return try {
        val listed = catalog(directory, 6 * 1024 * 1024) { everyAyahSeparateOpening(it, directory, chapter) }
        if (listed) Uri.parse("$directory${prefix}000.mp3") else null
    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
}

/** A separate file numbered zero precedes the verse in this exact edition. Its filename does not identify its speech. */
internal fun everyAyahSeparateOpening(page: String, directory: String, chapter: Int): Boolean {
    val root = URI(directory)
    val prefix = chapter.toString().padStart(3, '0')
    val required = mutableSetOf(root.resolve("${prefix}000.mp3"), root.resolve("${prefix}001.mp3"))
    for (link in everyAyahOpeningLink.findAll(page)) {
        val value = runCatching { root.resolve(link.groupValues[1]) }.getOrNull() ?: continue
        required.remove(value)
        if (required.isEmpty()) return true
    }
    return false
}

private fun decodeEveryAyahTiming(bytes: ByteArray): JSONObject =
    GZIPInputStream(ByteArrayInputStream(bytes)).bufferedReader(Charsets.UTF_8).use { input ->
        val text = StringBuilder()
        val buffer = CharArray(8 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            check(text.length + count <= EveryAyahJsonLimit)
            text.append(buffer, 0, count)
        }
        JSONObject(text.toString())
    }

private fun parseEveryAyahWords(rows: JSONArray?): List<QuranWordAudioTiming> {
    if (rows == null || rows.length() !in 1..1000) return emptyList()
    return buildList {
        var lastEnd = 0L
        for (index in 0 until rows.length()) {
            val row = rows.optJSONArray(index)?.takeIf { it.length() == 3 } ?: return emptyList()
            val word = row.releaseInteger(0)?.takeIf { it == index.toLong() + 1L } ?: return emptyList()
            val start = row.releaseInteger(1)?.takeIf { it in lastEnd..3_600_000L } ?: return emptyList()
            val end = row.releaseInteger(2)?.takeIf { it in start + 1..3_600_000L } ?: return emptyList()
            add(QuranWordAudioTiming(word.toInt(), start, end))
            lastEnd = end
        }
    }
}

private fun JSONArray.releaseInteger(index: Int): Long? = when (val value = opt(index)) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}
