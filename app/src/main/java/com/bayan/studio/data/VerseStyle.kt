package com.bayan.studio.data

/** Rendering preferences, never source strings or translated Quran content. */
data class VerseStyle(
    val fontId: String = "amiri", val fontSize: Float = 30f, val textColor: Long = 0xFFF8F3E8,
    val textX: Float = 0f, val textY: Float = 0f, val textScale: Float = 1f,
    val maxLines: Int = 0, val autoFitText: Boolean = true, val verseNumberStyle: String = "auto",
    val translationEnabled: Boolean = false, val translationResourceId: Int? = null,
    val translationFontSize: Float = 18f, val translationColor: Long = 0xFFE6E9E3,
    val translationMode: String = "ayah", val wordLimitEnabled: Boolean = true,
    val maxWordsPerFrame: Int = 6, val mergeVerses: Boolean = false,
)

data class QuranGlyphWord(val codeV1: String = "", val codeV2: String = "", val pageV1: Int = 0,
    val pageV2: Int = 0, val qpcHafs: String = "", val indopak: String = "")

fun StudioProject.defaultVerseStyle() = VerseStyle(fontId,fontSize,textColor,textX,textY,textScale,maxLines,
    autoFitText,verseNumberStyle,translationEnabled,translationResourceId,translationFontSize,translationColor,
    translationMode,wordLimitEnabled,maxWordsPerFrame,mergeVerses)
fun StudioProject.styleForAyah(ayah: Int): VerseStyle = verseStyles[ayah] ?: defaultVerseStyle()
fun StudioProject.withVerseStyle(s: VerseStyle): StudioProject = copy(fontId=s.fontId,fontSize=s.fontSize,
    textColor=s.textColor,textX=s.textX,textY=s.textY,textScale=s.textScale,maxLines=s.maxLines,
    autoFitText=s.autoFitText,verseNumberStyle=s.verseNumberStyle,translationEnabled=s.translationEnabled,
    translationResourceId=s.translationResourceId,translationFontSize=s.translationFontSize,
    translationColor=s.translationColor,translationMode=s.translationMode,wordLimitEnabled=s.wordLimitEnabled,
    maxWordsPerFrame=s.maxWordsPerFrame,mergeVerses=s.mergeVerses)

fun VerseStyle.valid(): Boolean = fontId.isNotBlank() && fontId.length<=64 && fontSize.isFinite() && fontSize in 12f..120f &&
    textColor in 0..0xFFFFFFFFL && textX.isFinite() && textX in -4f..4f && textY.isFinite() && textY in -4f..4f &&
    textScale.isFinite() && textScale in .1f..8f && maxLines in 0..12 &&
    verseNumberStyle in setOf("auto","ornament","plain","parentheses","none") &&
    (translationResourceId==null || translationResourceId>0) && translationFontSize.isFinite() && translationFontSize in 10f..40f &&
    translationColor in 0..0xFFFFFFFFL && translationMode in setOf("ayah","words") && maxWordsPerFrame in 1..100

/** Shift source frames without modifying the publisher's audio offsets. */
fun shiftFrames(frames: List<StudioFrame>, delta: Long): List<StudioFrame> = frames.map { f ->
    f.copy(startMs=f.startMs+delta,endMs=f.endMs+delta,words=f.words.map { it.copy(startMs=it.startMs+delta,endMs=it.endMs+delta) })
}

fun shiftSilenceGaps(gaps:List<SourceSilenceGap>,delta:Long):List<SourceSilenceGap> =
    gaps.map { it.copy(startMs=it.startMs+delta,endMs=it.endMs+delta) }

/** Published gaps and separately measured quiet audio both select existing occurrence boundaries. */
fun projectSilenceGaps(project:StudioProject,words:List<TimedWord>):List<SourceSilenceGap> {
    if(words.isEmpty())return emptyList()
    val published=sourceSilenceGaps(words,project.silenceGapMs)
    val full=project.frames.flatMap { it.words }
    fun key(word:TimedWord)=Triple(word.surahId,word.ayahNumber,word.wordIndex)
    fun sameClock(word:TimedWord,next:TimedWord)=
        (word.startMs==next.startMs && word.endMs==next.endMs) ||
            (word.startMs+project.leadInMs==next.startMs && word.endMs+project.leadInMs==next.endMs)
    val sameOccurrences=full.isEmpty() || (words.size==full.size && words.zip(full).all { (word,next) -> key(word)==key(next) && sameClock(word,next) })
    val measured=project.measuredSilenceGaps.mapNotNull { gap ->
        if(sameOccurrences)return@mapNotNull gap
        val next=full.getOrNull(gap.beforeWordIndex) ?: return@mapNotNull null
        val index=words.indexOfFirst { word -> key(word)==key(next) && sameClock(word,next) }
        gap.takeIf { index>0 }?.copy(beforeWordIndex=index)
    }.filter { gap ->
        val index=gap.beforeWordIndex
        index in 1..words.lastIndex && gap.startMs>=0 && gap.durationMs>=project.silenceGapMs &&
            words[index-1].let { previous -> words[index].let { next ->
                !(previous.surahId==next.surahId && previous.ayahNumber==next.ayahNumber &&
                    previous.startMs==next.startMs && previous.endMs==next.endMs)
            } }
    }
    return (published+measured).groupBy { it.beforeWordIndex }.values.map { gaps -> gaps.maxBy { it.durationMs } }.sortedBy { it.beforeWordIndex }
}

fun framesWithProjectRules(project: StudioProject, source: List<TimedWord>): List<StudioFrame> {
    if(source.isEmpty()) return emptyList()
    val silenceBoundaries=if(project.splitAtSilence)projectSilenceGaps(project,source).map { it.beforeWordIndex }.toSet() else emptySet()
    val result=mutableListOf<StudioFrame>()
    val global=project.defaultVerseStyle()
    fun style(ayah:Int)=project.verseStyles[ayah] ?: global
    var pending=mutableListOf<TimedWord>()
    fun flush() {
        if(pending.isEmpty())return
        val s=style(pending.first().ayahNumber)
        result += if(s.wordLimitEnabled) rebuildFrames(pending,s.maxWordsPerFrame,s.mergeVerses)
            else listOf(StudioFrame(words=pending.toList(),startMs=pending.first().startMs,endMs=pending.maxOf { it.endMs }))
        pending=mutableListOf()
    }
    source.forEachIndexed { index,word ->
        val prior=pending.lastOrNull()
        val currentStyle=style(word.ayahNumber)
        val previousStyle=style(prior?.ayahNumber ?: word.ayahNumber)
        if(prior!=null && (((prior.surahId!=word.surahId || prior.ayahNumber!=word.ayahNumber) &&
            (!currentStyle.mergeVerses || !previousStyle.mergeVerses || !currentStyle.wordLimitEnabled || !previousStyle.wordLimitEnabled || currentStyle.maxWordsPerFrame!=previousStyle.maxWordsPerFrame)) ||
            index in silenceBoundaries)) flush()
        pending+=word
    }
    flush(); return result
}
