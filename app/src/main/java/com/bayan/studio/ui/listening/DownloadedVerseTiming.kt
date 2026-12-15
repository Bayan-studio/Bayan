package com.bayan.studio.ui.listening

import com.bayan.studio.data.QuranWordAudioTiming
import com.bayan.studio.data.RecitationOpening
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import android.util.AtomicFile

/** Optional publisher clocks live alongside the exact media that they describe. */
internal fun saveDownloadedVerseTiming(folder: File, timings: List<ListeningVerseTiming>) {
    if (timings.isEmpty()) return
    val rows = JSONArray()
    timings.forEach { verse ->
        val words = JSONArray()
        verse.words.forEach { word -> words.put(JSONArray(listOf(word.wordIndex, word.startMs, word.endMs))) }
        rows.put(JSONObject().put("ayah", verse.number).put("start", verse.startMs)
            .put("end", verse.endMs).put("part", verse.mediaItemIndex)
            .put("qua", verse.usesQuaTiming).put("opening", verse.openingBoundaryMs).put("openingText", verse.embeddedOpeningText)
            .put("recordingOpening", verse.recordingOpening?.toJson()).put("words", words))
    }
    val target = AtomicFile(File(folder, "timing.json"))
    val out = target.startWrite()
    try {
        out.write(JSONObject().put("version", 2).put("verses", rows).toString().toByteArray(Charsets.UTF_8))
        target.finishWrite(out)
    } catch (error: Exception) { target.failWrite(out); throw error }
}

internal fun downloadedVerseTiming(folder: File, sourceId: String): List<ListeningVerseTiming> {
    val file = File(folder, "timing.json")
    if (file.length() !in 1..2_000_000L) return emptyList()
    return runCatching {
        val raw = AtomicFile(file).openRead().bufferedReader().use { it.readText() }
        val rows = if (raw.trimStart().startsWith("[")) {
            // Early downloads could pair website-only clocks with a different performance.
            // The body is still the complete recording; recheck its saved origin on playback.
            if (sourceId == "quran.com") return emptyList()
            JSONArray(raw)
        } else JSONObject(raw).also { require(it.getInt("version") == 2) }.getJSONArray("verses")
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val words = row.getJSONArray("words")
            val start = row.getLong("start").also { require(it in 0 until 86_400_000L) }
            val end = if (row.isNull("end")) null else row.getLong("end").also { require(it in start + 1..86_400_000L) }
            ListeningVerseTiming(row.getInt("ayah"), start, end, row.getInt("part"),
                List(words.length()) { i -> words.getJSONArray(i).let {
                    QuranWordAudioTiming(it.getInt(0), it.getLong(1), it.getLong(2)).also { word ->
                        require(word.wordIndex in 1..1_000 && word.startMs >= 0 && word.endMs in word.startMs + 1..86_400_000L)
                    }
                } }, row.optBoolean("qua"), row.optLong("opening", -1).takeIf { it > 0 }, row.text("openingText"),
                RecitationOpening.read(row.optJSONObject("recordingOpening")))
        }
    }.getOrDefault(emptyList())
}
