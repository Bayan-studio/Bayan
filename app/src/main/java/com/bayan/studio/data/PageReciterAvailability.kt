package com.bayan.studio.data

data class PageReciterAvailability(val available: Boolean, val reason: String? = null)

/** A chapter ID is never reused as an ayah ID. Explicit local whole-recording packages remain usable. */
fun pageReciterAvailability(reciter: QuranChapterReciter, requiredChapters: Set<Int> = emptySet(),
    packages: List<OfflinePackage> = emptyList()): PageReciterAvailability {
    if (reciter.pageRecitationId != null) return PageReciterAvailability(true)
    if (reciter.riwayah != "حفص عن عاصم") {
        return PageReciterAvailability(false, "رواية هذا المورد غير متوافقة مع نص حفص؛ لن تُستبدل الرواية تلقائيًا.")
    }
    val localWholeRecordings = requiredChapters.isNotEmpty() && requiredChapters.all { chapter ->
        packages.any { it.kind == "audio" && it.reciterId == reciter.id && it.surahId == chapter } &&
            packages.any { it.kind == "timing" && it.reciterId == reciter.id && it.surahId == chapter }
    }
    if (localWholeRecordings) return PageReciterAvailability(true)
    reciter.chapterAudioChapters?.let { chapters ->
        if (chapters.isEmpty()) return PageReciterAvailability(false, reciter.chapterAudioUnavailableReason
            ?: "لم يوفّر اتصال Quran.com الحالي تسجيلًا مع توقيت آيات لهذا القارئ.")
        val missing = requiredChapters - chapters
        if (missing.isNotEmpty()) return PageReciterAvailability(false,
            "لا يوفّر هذا المورد تسجيل السور المطلوبة كلها. السور غير المتاحة: ${missing.sorted().joinToString("، ")}.")
        return PageReciterAvailability(true)
    }
    return PageReciterAvailability(false, reciter.chapterAudioUnavailableReason
        ?: "لم يُتحقق من تسجيلات السور لهذا القارئ. أعد تحميل القرّاء.")
}

/** Usable groups come first, while each source variant keeps its exact catalog identity. */
fun pageReciterPresentations(reciters: List<QuranChapterReciter>, selectedId: Int? = null,
    requiredChapters: Set<Int> = emptySet(), packages: List<OfflinePackage> = emptyList()): List<ReciterPresentation> {
    val byId = reciters.associateBy { it.id }
    return byId.values.map { it.presentation() }.map { option ->
        val availability = pageReciterAvailability(byId.getValue(option.id), requiredChapters, packages)
        option.copy(available = availability.available, unavailableReason = availability.reason)
    }.groupBy { it.name }.values.sortedByDescending { variants -> variants.any { it.available } }
        .flatMap { variants -> variants.sortedByDescending { it.available } }
}
