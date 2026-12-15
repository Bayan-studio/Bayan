package com.bayan.studio.data

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** The source opening occupies its own audio samples; scripture words stay on the publisher's clock. */
internal suspend fun prepareOpeningInputs(body: List<AyahInput>, spec: QuranAudioPageSpec, include: Boolean,
    strict: Boolean, basmalahVerse: Verse?, sameEditionBasmalah: suspend () -> AyahInput): List<AyahInput> {
    val head = body.first()
    val trimmed = head.afterOpening()
    val base = head.record.optLong("sourceOpeningStart", 0L)
    val info = head.opening
    // Verse zero may contain the refuge, the basmalah, or both. TV keeps it unlabelled.
    // In Al-Fatihah and At-Tawbah no separate canonical basmalah needs to be inserted.
    if (head.publisherPrelude != null && (!strict || !spec.hasSeparateOpening)) return listOf(head.publisherPrelude) + body
    if (info?.separateVerseFile == true) {
        // The leading samples belong to the ayah recording, including any consonant attack.
        // The separate publisher item establishes the file boundary; only canonical 1:1 supplies a labeled basmalah.
        if (!include || !spec.hasSeparateOpening) return body
        val prefix = try {
            val original = sameEditionBasmalah()
            if (original.opening?.separateVerseFile == true) original else original.afterOpening()
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { if (strict) throw error else null }
        if (prefix == null && strict) throw IOException(missingStudioWords)
        return listOfNotNull(prefix?.copy(basmalah = true)) + body
    }
    if (trimmed == null) {
        if (strict && spec.hasSeparateOpening) throw IOException(missingStudioWords)
        // Ayah-only publishers can supply the original audio without identifying what precedes ayah one.
        return listOf(head.copy(offsetMs = base)) + body.drop(1)
    }
    val cut = trimmed.offsetMs
    val original = if (spec.hasSeparateOpening) info?.hasBasmalah else false
    val replacement = info.basmalahReplacement(cut)
    var remainder = trimmed
    val result = mutableListOf<AyahInput>()
    fun keepPrelude(until: Long) {
        if (until <= base) return
        val record = JSONObject().put("source", "opening-prelude").put("start", base).put("end", until)
            .put("recordingOpening", info?.toJson()).put("origin", head.record.optString("url"))
        result += head.copy(record = record, offsetMs = base, endMs = until, words = emptyList())
    }
    when {
        !spec.hasSeparateOpening -> keepPrelude(cut)
        !include -> {
            // Only cut a basmalah whose boundary the recording actually identifies. An
            // unclassified lead can contain the refuge or the attack of the first word.
            if (original == true && replacement != null) {
                keepPrelude(replacement.first)
                remainder = trimmed.copy(offsetMs = replacement.last)
            } else keepPrelude(cut)
        }
        info != null && original == true && cut > base && (info.basmalahWords.isNotEmpty() || !strict && info.basmalahStartMs != null) -> {
            val first = info.basmalahWords.firstOrNull()?.startMs ?: requireNotNull(info.basmalahStartMs)
            keepPrelude(first)
            val verse = requireNotNull(basmalahVerse)
            val text = verse.publisherTokens()
            val clocks = info.basmalahWords
            val words = if (clocks.size == text.size && clocks.isNotEmpty()) clocks.map { word ->
                TimedWord(1, 1, word.wordIndex, text[word.wordIndex - 1], word.startMs, word.endMs, false)
            } else text.mapIndexed { index, word -> TimedWord(1, 1, index + 1, word, first, cut, false) }
            val record = JSONObject().put("source", "embedded-basmalah").put("url", head.record.optString("url"))
                .put("start", first).put("end", cut).put("recordingOpening", info.toJson())
                .put("wordTimedAyahs", JSONArray(if (clocks.isEmpty()) emptyList<Int>() else listOf(1)))
            result += AyahInput(verse, record, head.file, first, cut, words, basmalah = true)
        }
        original != false && cut > base && !strict -> keepPrelude(cut)
        else -> {
            if (replacement == null) {
                if (strict) throw IOException("لم ينشر المصدر فاصلًا يسمح بإرفاق البسملة دون قطع صوت المقدمة. عطّل إرفاق البسملة لهذا التسجيل.")
                keepPrelude(cut)
                return result + trimmed + body.drop(1)
            }
            keepPrelude(replacement.first)
            remainder = trimmed.copy(offsetMs = replacement.last)
            try {
                val prefix = sameEditionBasmalah()
                val clean = prefix.afterOpening() ?: throw IOException("تعذّر التحقق من بداية بسملة هذا الإصدار.")
                result += clean.copy(basmalah = true)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { if (strict) throw error }
        }
    }
    return result + remainder + body.drop(1)
}

internal data class AyahInput(val verse:Verse,val record:JSONObject,val file:File,val offsetMs:Long,val endMs:Long,
    val words:List<TimedWord>, val basmalah: Boolean = false, val publisherPrelude: AyahInput? = null) {
    val opening get() = RecitationOpening.read(record.optJSONObject("recordingOpening"))
    val isChapterSlice get() = record.has("openingCut") || record.optString("source") in
        setOf("retained-chapter", "external-chapter", "stored-page", "opening-prelude", "embedded-basmalah")
    fun afterOpening(): AyahInput? {
        val first = words.filter { it.ayahNumber == 1 }.minWithOrNull(compareBy({ it.startMs }, { it.wordIndex })) ?: return null
        val cut = if (first.wordIndex == 1 && hasFullWordTiming(listOf(verse))) first.startMs
            else record.optLong("openingBoundary", -1).takeIf { it >= 0 } ?: return null
        if (cut !in offsetMs until endMs) return null
        val marked = JSONObject(record.toString()).put("openingCut", cut)
        if (!isChapterSlice) marked.put("clocks", JSONArray().put(JSONObject().put("ayah", 1).put("startMs", cut)))
        // A publisher may identify the first word but only provide an ayah-wide clock for the rest.
        // Keep that complete verse on the portion of its own clock that follows the verified opening.
        if (words.any { it.ayahNumber == 1 && it.endMs <= cut }) return null
        val bodyWords = words.map { word -> if (word.ayahNumber == 1 && word.startMs < cut)
            word.copy(startMs = cut) else word }
        return copy(record = marked, offsetMs = cut, words = bodyWords)
    }
    fun hasFullWordTiming(verses: List<Verse>, actual: List<TimedWord> = words, duration: Long = endMs - offsetMs): Boolean =
        verses.all { source ->
            val count = source.publisherTokens().size
            val clocks = actual.filter { it.ayahNumber == source.number }.map { QuranWordAudioTiming(it.wordIndex, it.startMs, it.endMs) }
            independentWordClocks(source.publisherTokens(), clocks) && sourceRecordHasWordClocks(record, source.surahId, source.number, count) &&
                (isChapterSlice || independentAyahSegments(source, record, duration + 250L))
        }
}
