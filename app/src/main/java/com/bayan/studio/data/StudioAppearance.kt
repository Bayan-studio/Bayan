package com.bayan.studio.data

data class TextEffects(
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
    val strokeWidth: Float = 0f,
    val strokeColor: Long = 0xFF000000,
    val shadowRadius: Float = 0f,
    val shadowDx: Float = 2f,
    val shadowDy: Float = 2f,
    val shadowColor: Long = 0xCC000000,
    val entrance: String = "none",
    val entranceDurationMs: Long = 350,
)

/** Crop coordinates address the original media, independent of RTL interface direction. */
data class BackgroundSettings(
    val cropLeft: Float = 0f, val cropTop: Float = 0f,
    val cropRight: Float = 1f, val cropBottom: Float = 1f,
    val scale: Float = 1f, val offsetX: Float = 0f, val offsetY: Float = 0f,
    val rotationDegrees: Int = 0, val mirrorX: Boolean = false,
    val fit: String = "cover",
    val videoStartMs: Long = 0, val videoEndMs: Long? = null,
    val videoMuted: Boolean = true, val videoVolume: Float = 1f,
    val videoLoop: Boolean = true,
)

data class MetadataDisplay(
    val showSurah: Boolean = true, val showAyah: Boolean = true,
    val showPage: Boolean = false, val showJuz: Boolean = false,
    val showHizb: Boolean = false, val showRub: Boolean = false,
    val showRuku: Boolean = false, val showManzil: Boolean = false,
    val showTranslationReference: Boolean = true,
    val showReciter: Boolean = false,
    val reciterPosition: String = "with-metadata",
    val reciterX: Float = .5f, val reciterY: Float = .1f,
    val reciterFontSize: Float = 14f,
    val keepVisible: Boolean = false,
    val metadataX: Float = .5f, val metadataY: Float = .86f,
    val metadataFontSize: Float = 14f,
    val metadataColor: Long = 0xFFF8F3E8,
)

/** API content is session-only and deliberately omitted from the project codec. */
data class VerseAnnotation(
    val page: Int = 0, val juz: Int = 0, val hizb: Int = 0,
    val rub: Int = 0, val ruku: Int = 0, val manzil: Int = 0,
    val translation: String = "",
    val wordTranslations: Map<Int, String> = emptyMap(),
    val wordTranslationLanguage: String = "english",
    val wordGlyphs: Map<Int, QuranGlyphWord> = emptyMap(),
)

fun framesForProject(project: StudioProject, words: List<TimedWord>): List<StudioFrame> {
    return framesWithProjectRules(project, words)
}
