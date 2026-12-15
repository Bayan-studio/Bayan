package com.bayan.studio.data

import java.util.UUID

data class TimedWord(
    val surahId: Int,
    val ayahNumber: Int,
    val wordIndex: Int,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isVerseEnd: Boolean = false,
)

data class StudioFrame(
    val id: String = UUID.randomUUID().toString(),
    val words: List<TimedWord>,
    val startMs: Long,
    val endMs: Long,
) {
    val text: String get() = words.joinToString(" ") {
        it.text + if (it.isVerseEnd) " ﴿${arabicNumber(it.ayahNumber)}﴾" else ""
    }
    val reference: String get() = words.firstOrNull()?.let { first ->
        val last = words.last()
        if (first.ayahNumber == 0 && last.ayahNumber == 0) "البسملة"
        else if (first.surahId == last.surahId && first.ayahNumber == last.ayahNumber)
            "${first.surahId}:${first.ayahNumber}"
        else "${first.surahId}:${first.ayahNumber}–${last.surahId}:${last.ayahNumber}"
    }.orEmpty()
    val wordCount: Int get() = words.size
}

data class StudioMedia(
    val id: String = UUID.randomUUID().toString(),
    val uri: String,
    val kind: String,
    val name: String,
    val startMs: Long = 0,
    val endMs: Long = 10_000,
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val needsRelink: Boolean = false,
    val endAtProjectEnd: Boolean = false,
)

data class TimedChapter(
    val words: List<TimedWord>,
    val audioUri: String,
    val offsetMs: Long,
    val durationMs: Long,
    val source: String = "quran-api",
    val measuredSilenceGaps: List<SourceSilenceGap> = emptyList(),
    val measuredSilenceAnalyzed: Boolean = false,
    val sourcePages: List<SourceAudioPage> = emptyList(),
    val manifestKey: String? = null,
    val usesQuaTiming: Boolean = false,
)

/** A published or measured quiet interval mapped to a source occurrence; it never changes word clocks. */
data class SourceSilenceGap(val beforeWordIndex:Int,val startMs:Long,val endMs:Long) {
    val durationMs:Long get()=endMs-startMs
}

fun sourceSilenceGaps(words:List<TimedWord>,minimumGapMs:Long):List<SourceSilenceGap> {
    require(minimumGapMs>0)
    if(words.isEmpty())return emptyList()
    require(words.all { it.startMs>=0 && it.endMs>it.startMs })
    require(words.zipWithNext().all { (a,b) -> b.startMs>=a.startMs })
    var coveredEnd=words.first().endMs
    val gaps=mutableListOf<SourceSilenceGap>()
    for(index in 1 until words.size) {
        val word=words[index]
        if(word.startMs-coveredEnd>=minimumGapMs)gaps+=SourceSilenceGap(index,coveredEnd,word.startMs)
        coveredEnd=maxOf(coveredEnd,word.endMs)
    }
    return gaps
}

/** Whole-ayah source timing has no independent word boundaries and must remain atomic. */
fun isAyahTimedFrame(frame: StudioFrame): Boolean = frame.words.size > 1 && frame.words.all {
    it.surahId == frame.words.first().surahId && it.ayahNumber == frame.words.first().ayahNumber &&
        it.startMs == frame.words.first().startMs && it.endMs == frame.words.first().endMs
}

/** Chunk source words, never substring Arabic or count decorative verse markers. */
fun rebuildFrames(words: List<TimedWord>, maxWords: Int, mergeVerses: Boolean): List<StudioFrame> {
    require(maxWords in 1..100) { "عدد كلمات الإطار يجب أن يكون بين 1 و100." }
    if (words.isEmpty()) return emptyList()
    require(words.all { it.text.isNotBlank() && it.startMs >= 0 && it.endMs > it.startMs })
    require(words.zipWithNext().all { (a, b) -> b.startMs >= a.startMs })
    val groups = mutableListOf<List<TimedWord>>()
    var pending = mutableListOf<TimedWord>()
    fun flush() { if (pending.isNotEmpty()) { groups += pending.toList(); pending.clear() } }
    var index = 0
    while (index < words.size) {
        val current = words[index]
        var atomicEnd = index + 1
        while (atomicEnd < words.size && words[atomicEnd].let { it.surahId == current.surahId &&
            it.ayahNumber == current.ayahNumber && it.startMs == current.startMs && it.endMs == current.endMs }) atomicEnd++
        if (atomicEnd > index + 1) {
            flush(); groups += words.subList(index, atomicEnd); index = atomicEnd; continue
        }
        // A complete opening basmalah remains its own scene, even with a three-word limit.
        val opening = words.subList(index, minOf(index + 4, words.size))
        val isBasmalah = current.wordIndex == 1 && opening.size == 4 &&
            opening.all { it.surahId == current.surahId && it.ayahNumber == current.ayahNumber } &&
            opening.map { normalizeQuranWord(it.text) } == listOf("بسم", "الله", "الرحمن", "الرحيم")
        if (isBasmalah) {
            flush(); groups += opening; index += 4; continue
        }
        if (!mergeVerses && pending.lastOrNull()?.let {
                it.surahId != current.surahId || it.ayahNumber != current.ayahNumber
            } == true) flush()
        pending += current
        if (pending.size == maxWords) flush()
        index++
    }
    flush()
    return groups.map { StudioFrame(words = it, startMs = it.first().startMs, endMs = it.maxOf { word -> word.endMs }) }
}

fun splitFrameAtWord(frames: List<StudioFrame>, frameId: String, wordCount: Int): List<StudioFrame> =
    frames.flatMap { frame ->
        if (frame.id != frameId) listOf(frame) else {
            require(wordCount in 1 until frame.words.size) { "اختر كلمة داخل الإطار لتقسيمه." }
            val before = frame.words.take(wordCount)
            val after = frame.words.drop(wordCount)
            require(before.last().let { a -> after.first().let { b -> a.ayahNumber != b.ayahNumber ||
                a.surahId != b.surahId || a.startMs != b.startMs || a.endMs != b.endMs } }) {
                "هذه الآية متزامنة بتوقيت الآية الكامل؛ لا يتوفر توقيت مستقل لكلماتها في المصدر."
            }
            listOf(frame.copy(words = before, endMs = before.maxOf { it.endMs }),
                StudioFrame(words = after, startMs = after.first().startMs, endMs = after.maxOf { it.endMs }))
        }
    }

fun mergeWithNext(frames: List<StudioFrame>, frameId: String): List<StudioFrame> {
    val index = frames.indexOfFirst { it.id == frameId }
    if (index < 0 || index == frames.lastIndex) return frames
    val first = frames[index]
    val second = frames[index + 1]
    return frames.take(index) + first.copy(words = first.words + second.words, endMs = maxOf(first.endMs, second.endMs)) +
        frames.drop(index + 2)
}

/** Rebind existing word groups to source timings, adding/removing only a separate opening basmalah. */
fun retimeFramesPreservingSplits(
    previous: List<StudioFrame>,
    timedWords: List<TimedWord>,
    maxWords: Int,
    mergeVerses: Boolean,
): List<StudioFrame> = retimeSourceFrames(previous, timedWords, null, { emptySet() }) {
    rebuildFrames(it, maxWords, mergeVerses)
}

/** Preserve custom groups when the source permits them; rebuild changed occurrences with per-ayah rules.
 * Source clocks exclude the project's leading silence, which callers apply separately. */
fun retimeFramesForProject(
    project: StudioProject,
    previous: List<StudioFrame>,
    timedWords: List<TimedWord>,
): List<StudioFrame> {
    if(timedWords.isEmpty())return emptyList()
    val sourceProject=project.copy(frames=listOf(StudioFrame(words=timedWords,startMs=timedWords.first().startMs,
        endMs=timedWords.maxOf { it.endMs })))
    return retimeSourceFrames(previous,timedWords,project.silenceGapMs.takeIf { project.splitAtSilence },
        { source -> projectSilenceGaps(sourceProject,source).map { it.beforeWordIndex }.toSet() }) {
        framesForProject(sourceProject.copy(frames=emptyList()),it)
    }
}

private fun retimeSourceFrames(
    previous: List<StudioFrame>,
    timedWords: List<TimedWord>,
    silenceGapMs: Long?,
    silenceBoundaries:(List<TimedWord>)->Set<Int>,
    rebuild: (List<TimedWord>) -> List<StudioFrame>,
): List<StudioFrame> {
    if (timedWords.isEmpty()) return emptyList()
    fun key(word: TimedWord) = Triple(word.surahId, word.ayahNumber, word.wordIndex)
    require(timedWords.all { it.text.isNotBlank() && it.startMs >= 0 && it.endMs > it.startMs })
    require(timedWords.zipWithNext().all { (first, next) -> next.startMs >= first.startMs })

    fun rebind(groups: List<StudioFrame>, source: List<TimedWord>): List<StudioFrame>? {
        if (groups.isEmpty() || groups.any { it.words.isEmpty() }) return null
        if (groups.flatMap { it.words }.map(::key) != source.map(::key)) return null
        var offset = 0
        val result = groups.map { frame ->
            // Bind by occurrence, not a map that collapses a reciter's repeated phrase.
            val words = source.subList(offset, offset + frame.words.size)
            offset += words.size
            frame.copy(words = words, startMs = words.first().startMs, endMs = words.maxOf { it.endMs })
        }
        if (result.zipWithNext().any { (a,b) -> a.words.last().let { x -> b.words.first().let { y ->
            x.surahId == y.surahId && x.ayahNumber == y.ayahNumber && x.startMs == y.startMs && x.endMs == y.endMs
        } } }) return null
        if(silenceGapMs!=null) {
            val boundaries=result.dropLast(1).runningFold(0) { count,frame -> count+frame.words.size }.drop(1).toSet()
            if(silenceBoundaries(source).any { it !in boundaries })return null
        }
        return result
    }

    // Includes intentionally split/mixed basmalah frames and real repeated source occurrences.
    rebind(previous, timedWords)?.let { return it }

    val verseGroups = previous.mapNotNull { frame ->
        frame.words.filter { it.ayahNumber != 0 }.takeIf { it.isNotEmpty() }?.let { frame.copy(words = it) }
    }
    val verseWords = timedWords.filter { it.ayahNumber != 0 }
    rebind(verseGroups, verseWords)?.let { rebound ->
            val opening = timedWords.filter { it.ayahNumber == 0 }
            return if (opening.isEmpty()) rebound else listOf(
                StudioFrame(words = opening, startMs = opening.first().startMs, endMs = opening.maxOf { it.endMs }),
            ) + rebound
    }
    return rebuild(timedWords)
}

/** Estimated timings are only for local/silent manual mode, never labeled Quran API. */
fun manualTimedWords(verses: List<Verse>, secondsPerVerse: Int): List<TimedWord> {
    require(secondsPerVerse in 1..60)
    val duration = secondsPerVerse * 1_000L
    return verses.flatMapIndexed { verseIndex, verse ->
        val parts = verse.publisherTokens()
        parts.mapIndexed { wordIndex, text ->
            TimedWord(verse.surahId, verse.number, wordIndex + 1, text,
                verseIndex * duration + wordIndex * duration / parts.size,
                verseIndex * duration + (wordIndex + 1) * duration / parts.size,
                isVerseEnd = wordIndex == parts.lastIndex)
        }
    }
}

/** Comparison only: display always retains the publisher's original Unicode text. */
internal fun normalizeQuranWord(text: String): String = text
    .replace('ٱ', 'ا').replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
    .filter { Character.isLetter(it) && it != 'ـ' && it != 'ۥ' && it != 'ۦ' }

/** Preserve standalone pause/sajdah marks without treating them as spoken words. */
internal fun quranWordTokens(text: String): List<String> {
    val result = mutableListOf<String>()
    var prefix = ""
    text.trim().split(Regex("\\s+")).forEach { token ->
        if (normalizeQuranWord(token).isEmpty()) {
            if (result.isNotEmpty()) result[result.lastIndex] = result.last() + " " + token
            else prefix += "$token "
        } else {
            result += prefix + token
            prefix = ""
        }
    }
    if (prefix.isNotEmpty()) {
        if (result.isNotEmpty()) result[result.lastIndex] = result.last() + " " + prefix.trimEnd()
        else if (text.isNotBlank()) result += text
    }
    return result
}

private fun arabicNumber(value: Int) = value.toString().map {
    if (it in '0'..'9') ('٠'.code + it.digitToInt()).toChar() else it
}.joinToString("")
