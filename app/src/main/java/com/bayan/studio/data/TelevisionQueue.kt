package com.bayan.studio.data

/** A local listening sequence of complete source chapters, never a broadcast destination. */
data class TelevisionQueue(
    val reciterId: Int,
    val startChapter: Int = 1,
    val endChapter: Int = 114,
    val reverse: Boolean = false,
    val repeat: Boolean = true,
    val portrait: Boolean = false,
    val studioReciter: StudioReciter? = null,
    /** A recording queue contains only chapters actually published by this edition, in canonical order. */
    val recordedChapters: List<Int>? = null,
) {
    init {
        require(reciterId > 0 || reciterId == 0 && studioReciter != null) { "اختر قارئ التلفاز." }
        require(studioReciter?.isValid() != false) { "إصدار تلاوة التلفاز غير صالح." }
        require(startChapter in 1..114 && endChapter in startChapter..114) { "اختر نطاق سور صحيحًا." }
        require(recordedChapters == null || recordedChapters.isNotEmpty() &&
            recordedChapters.all { it in startChapter..endChapter } && recordedChapters.zipWithNext().all { (a, b) -> a < b })
    }

    val firstChapter: Int get() = if (reverse) recordedChapters?.last() ?: endChapter else recordedChapters?.first() ?: startChapter
    val chapterCount: Int get() = recordedChapters?.size ?: (endChapter - startChapter + 1)

    fun nextChapter(current: Int): Int? {
        require(current in startChapter..endChapter)
        recordedChapters?.let { chapters ->
            val following = if (reverse) chapters.lastOrNull { it < current } else chapters.firstOrNull { it > current }
            return following ?: firstChapter.takeIf { repeat }
        }
        val next = current + if (reverse) -1 else 1
        return if (next in startChapter..endChapter) next else firstChapter.takeIf { repeat }
    }
}
