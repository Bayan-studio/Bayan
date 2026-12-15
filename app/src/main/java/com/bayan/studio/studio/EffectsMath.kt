package com.bayan.studio.studio

import com.bayan.studio.data.MetadataDisplay
import com.bayan.studio.data.StudioFrame
import com.bayan.studio.data.StudioProject
import com.bayan.studio.data.TextEffects
import com.bayan.studio.data.VerseAnnotation

internal data class TextEffectPose(val alpha: Float = 1f, val offsetY: Float = 0f, val scale: Float = 1f)
internal data class SourceInterval(val startMs: Long, val endMs: Long)
internal data class AnnotationLine(val ayah: Int, val text: String, val translation: Boolean,
    val sourceReference: String? = null)

/** All times are absolute timeline milliseconds, never inferred translation/word alignments. */
internal object EffectsMath {
    fun animated(effects: TextEffects): Boolean = effects.fadeInMs > 0 || effects.fadeOutMs > 0 ||
        (effects.entrance in setOf("slideUp", "zoomIn") && effects.entranceDurationMs > 0)

    fun interval(project: StudioProject, frame: StudioFrame, ayah: Int): SourceInterval {
        val first = frame.words.firstOrNull { it.ayahNumber == ayah }
        val position = (first?.startMs ?: frame.startMs) - project.leadInMs
        val page = project.sourceAudioPages.firstOrNull { position in it.startMs until it.startMs + it.durationMs }
        val source = project.frames.asSequence().flatMap { it.words.asSequence() }.filter { word ->
            word.ayahNumber == ayah && (page == null || word.startMs - project.leadInMs in page.startMs until page.startMs + page.durationMs)
        }.toList()
            .ifEmpty { frame.words.filter { it.ayahNumber == ayah } }
        return SourceInterval(source.minOfOrNull { it.startMs } ?: frame.startMs,
            source.maxOfOrNull { it.endMs } ?: frame.endMs)
    }

    fun pose(effects: TextEffects, interval: SourceInterval, timeMs: Long?, slideDistance: Float): TextEffectPose {
        if (timeMs == null || !animated(effects)) return TextEffectPose()
        val duration = (interval.endMs - interval.startMs).coerceAtLeast(1)
        val relative = timeMs - interval.startMs
        val fadeIn = effects.fadeInMs.coerceIn(0, duration)
        val fadeOut = effects.fadeOutMs.coerceIn(0, duration)
        val incoming = if (fadeIn > 0) (relative.toDouble() / fadeIn).coerceIn(0.0, 1.0).toFloat() else 1f
        val outgoing = if (fadeOut > 0) ((interval.endMs - timeMs).toDouble() / fadeOut).coerceIn(0.0, 1.0).toFloat() else 1f
        val alpha = if (relative < 0) 0f else minOf(incoming, outgoing)
        val progress = if (effects.entranceDurationMs <= 0) 1f else
            (relative.toDouble() / effects.entranceDurationMs).coerceIn(0.0, 1.0).toFloat()
        val eased = 1f - (1f - progress) * (1f - progress) * (1f - progress)
        return when (effects.entrance) {
            "slideUp" -> TextEffectPose(alpha, slideDistance * (1f - eased), 1f)
            "zoomIn" -> TextEffectPose(alpha, 0f, .86f + .14f * eased)
            else -> TextEffectPose(alpha)
        }
    }

    fun forAyah(project: StudioProject, ayah: Int): TextEffects = project.verseEffects[ayah] ?: project.textEffects

    fun frameAnimated(project: StudioProject, frame: StudioFrame): Boolean =
        frame.words.any { animated(forAyah(project, it.ayahNumber)) }

    fun metadata(display: MetadataDisplay, surahName: String, ayah: Int, annotation: VerseAnnotation?): String = buildList {
        if (display.showSurah) add("سورة $surahName")
        if (display.showAyah) add(if (ayah == 0) "البسملة" else digits(ayah))
        if (annotation != null && ayah > 0) {
            if (display.showPage && annotation.page > 0) add("الصفحة ${digits(annotation.page)}")
            if (display.showJuz && annotation.juz > 0) add("الجزء ${digits(annotation.juz)}")
            if (display.showHizb && annotation.hizb > 0) add("الحزب ${digits(annotation.hizb)}")
            if (display.showRub && annotation.rub > 0) add("الربع ${digits(annotation.rub)}")
            if (display.showRuku && annotation.ruku > 0) add("الركوع ${digits(annotation.ruku)}")
            if (display.showManzil && annotation.manzil > 0) add("المنزل ${digits(annotation.manzil)}")
        }
    }.joinToString("  ·  ")

    fun annotations(project: StudioProject, frame: StudioFrame, surahName: String): List<AnnotationLine> = buildList {
        frame.words.map { it.ayahNumber }.distinct().forEach { ayah ->
            val annotation = project.verseAnnotations[ayah]
            if (project.translationEnabled && ayah >= 0 && !annotation?.translation.isNullOrBlank()) {
                // Full official ayah text stays whole, including in every word chunk and mixed frame.
                val reference = if (ayah == 0) "البسملة · \u2066[1:1]\u2069"
                    else "\u2066[${project.surahId}:$ayah]\u2069"
                // Keep direction-affecting Arabic/reference text out of the official
                // translation paragraph. The renderer gives the reference its own row.
                add(AnnotationLine(ayah, annotation!!.translation, translation = true, sourceReference = reference.takeIf { project.metadataDisplay.showTranslationReference }))
            }
            val metadata = metadata(project.metadataDisplay, surahName, ayah, annotation)
            if (metadata.isNotBlank()) add(AnnotationLine(ayah, metadata, translation = false))
        }
    }

    fun digits(value: Int): String = value.toString().map { if (it in '0'..'9') ('٠'.code + it.digitToInt()).toChar() else it }.joinToString("")
}
