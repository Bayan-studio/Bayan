package com.bayan.studio.data

import org.json.JSONArray
import org.json.JSONObject

internal const val istiadhaText = "أَعُوذُ بِاللَّهِ مِنَ الشَّيْطَانِ الرَّجِيمِ"
internal const val basmalahText = "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ"

/** All positions refer to the same recording as its first ayah. A null flag means unclassified. */
internal data class RecitationOpening(
    val firstWordMs: Long,
    val hasBasmalah: Boolean? = null,
    val istiadhaStartMs: Long = 0,
    val istiadhaEndMs: Long? = null,
    val basmalahWords: List<QuranWordAudioTiming> = emptyList(),
    val basmalahStartMs: Long? = null,
    val basmalahEndMs: Long? = null,
    val separateVerseFile: Boolean = false,
    val hasIstiadha: Boolean? = null,
) {
    init {
        require(firstWordMs in 0..QuranStructure.MAX_TIMELINE_MS && istiadhaStartMs >= 0)
        require(istiadhaEndMs == null || istiadhaEndMs in (istiadhaStartMs + 1)..firstWordMs)
        require(basmalahStartMs == null || hasBasmalah == true && basmalahStartMs in 0 until firstWordMs)
        require(basmalahEndMs == null || basmalahStartMs != null && basmalahEndMs in (basmalahStartMs + 1)..firstWordMs)
        require(basmalahWords.isEmpty() || hasBasmalah == true && completeWordClocks(4, basmalahWords) &&
            basmalahWords.size == 4 && basmalahWords.first().startMs >= (istiadhaEndMs ?: 0) &&
            basmalahWords.last().endMs <= firstWordMs && basmalahWords.zipWithNext().all { (a, b) -> a.endMs <= b.startMs })
    }

    fun caption(time: Long): String? = when {
        istiadhaEndMs != null && time in istiadhaStartMs until istiadhaEndMs -> istiadhaText
        hasBasmalah == true && time in (basmalahWords.firstOrNull()?.startMs ?: basmalahStartMs ?: firstWordMs) until
            (basmalahWords.lastOrNull()?.endMs ?: basmalahEndMs ?: firstWordMs) -> basmalahText
        else -> null
    }

    fun shift(ms: Long) = copy(firstWordMs = firstWordMs + ms, istiadhaStartMs = istiadhaStartMs + ms,
        istiadhaEndMs = istiadhaEndMs?.plus(ms), basmalahStartMs = basmalahStartMs?.plus(ms), basmalahEndMs = basmalahEndMs?.plus(ms),
        basmalahWords = basmalahWords.map { it.copy(startMs = it.startMs + ms, endMs = it.endMs + ms) })

    fun toJson() = JSONObject().put("first", firstWordMs).put("basmalah", hasBasmalah).put("separateVerseFile", separateVerseFile)
        .put("hasIstiadha", hasIstiadha)
        .put("istiStart", istiadhaStartMs).put("istiEnd", istiadhaEndMs).put("basmStart", basmalahStartMs).put("basmEnd", basmalahEndMs).put("words", JSONArray().apply {
            basmalahWords.forEach { put(JSONArray(listOf(it.wordIndex, it.startMs, it.endMs))) }
        })

    companion object {
        fun read(row: JSONObject?): RecitationOpening? = row?.let { runCatching {
            val words = it.getJSONArray("words")
            RecitationOpening(it.getLong("first"), if (it.isNull("basmalah")) null else it.getBoolean("basmalah"),
                it.optLong("istiStart", 0), if (it.isNull("istiEnd")) null else it.getLong("istiEnd"),
                List(words.length()) { index -> words.getJSONArray(index).let { word ->
                    QuranWordAudioTiming(word.getInt(0), word.getLong(1), word.getLong(2))
                } }, if (it.isNull("basmStart")) null else it.getLong("basmStart"), if (it.isNull("basmEnd")) null else it.getLong("basmEnd"),
                it.optBoolean("separateVerseFile"), if (it.isNull("hasIstiadha")) null else it.getBoolean("hasIstiadha"))
        }.getOrNull() }
    }
}

/** Times around which a same-edition 1:1 can be inserted without cutting unidentified speech. */
internal fun RecitationOpening?.basmalahReplacement(firstWord: Long): LongRange? {
    if (firstWord == 0L || this?.separateVerseFile == true) return 0L..0L
    if (this == null || firstWord != firstWordMs) return null
    return when (hasBasmalah) {
        false -> (istiadhaEndMs ?: 0L.takeIf { hasIstiadha == false })?.let { it..it }
        true -> {
            val start = basmalahWords.firstOrNull()?.startMs ?: basmalahStartMs ?: return null
            val end = basmalahWords.lastOrNull()?.endMs ?: basmalahEndMs ?: return null
            start..end
        }
        null -> null
    }
}
