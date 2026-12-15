package com.bayan.studio.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextDirectionHeuristic
import android.text.style.CharacterStyle
import android.text.style.MetricAffectingSpan
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import androidx.core.net.toUri
import com.bayan.studio.R
import com.bayan.studio.data.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The same scene can be used for an editor thumbnail and the encoded MP4. */
object SceneRenderer {
    fun dimensions(project: StudioProject): Pair<Int, Int> {
        val short = project.exportResolution.coerceIn(360, 2160)
        val long = (short * 16 / 9).let { it + it % 2 }
        return if (project.portrait) short to long else long to short
    }

    fun previewDimensions(project: StudioProject): Pair<Int, Int> =
        dimensions(project.copy(exportResolution = project.previewResolution))

    /** Uses Android's Arabic shaping and bidi layout; never truncates Quranic text. */
    fun render(
        context: Context,
        project: StudioProject,
        surahName: String,
        verse: Verse,
        background: Bitmap? = null,
    ): Bitmap {
        return renderFrame(context, project, surahName, verseFrame(verse), background)
    }

    fun renderFrame(
        context: Context,
        project: StudioProject,
        surahName: String,
        frame: StudioFrame,
        background: Bitmap? = null,
        transparent: Boolean = false,
        timeMs: Long? = null,
        layerBitmaps: Map<String, Bitmap> = emptyMap(),
        onBounds: ((List<SceneElementBounds>) -> Unit)? = null,
    ): Bitmap {
        val (width, height) = dimensions(project)
        val bitmap = createBitmap(width, height)
        try {
            drawFrame(Canvas(bitmap), context, project, surahName, frame, width, height, background, transparent, timeMs, layerBitmaps, onBounds)
            return bitmap
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    /** Decode once off the main thread, share across frames, then recycle after use. */
    fun loadBackground(context: Context, project: StudioProject): Bitmap? {
        val uri = project.backgroundImageUri?.takeIf { it.isNotBlank() } ?: return null
        val (width, height) = dimensions(project)
        return try {
            decodeLocalBitmap(context, uri.toUri(), maxOf(width, height))
        } catch (error: Exception) {
            throw java.io.IOException("تعذر قراءة صورة الخلفية. اختر الصورة مجددًا.", error)
        }
    }

    /** Canvas preview uses identical line wrapping, font sizes and reference positions. */
    fun draw(
        canvas: Canvas,
        context: Context,
        project: StudioProject,
        surahName: String,
        verse: Verse,
        width: Int,
        height: Int,
        background: Bitmap? = null,
    ) {
        drawFrame(canvas, context, project, surahName, verseFrame(verse), width, height, background)
    }

    fun drawFrame(
        canvas: Canvas,
        context: Context,
        project: StudioProject,
        surahName: String,
        frame: StudioFrame,
        width: Int,
        height: Int,
        background: Bitmap? = null,
        transparent: Boolean = false,
        timeMs: Long? = null,
        layerBitmaps: Map<String, Bitmap> = emptyMap(),
        onBounds: ((List<SceneElementBounds>) -> Unit)? = null,
    ) {
        if (width <= 0 || height <= 0) return
        val boundsWidth = width
        val boundsHeight = height
        val (sceneWidth, sceneHeight) = dimensions(project)
        val measured = mutableListOf<SceneElementBounds>()
        canvas.save()
        try {
            canvas.scale(width.toFloat() / sceneWidth, height.toFloat() / sceneHeight)
            canvas.clipRect(0, 0, sceneWidth, sceneHeight)
            if (!transparent) canvas.drawColor(project.background.toInt())
            if (background != null && !background.isRecycled) {
                BackgroundGeometry.drawImage(canvas, background, project.backgroundSettings, sceneWidth, sceneHeight)
            }
            val width = sceneWidth
            val height = sceneHeight
            val mediaById = project.mediaLayers.associateBy { it.id }
            project.resolvedLayerOrder().forEach { id ->
                if (id == "verse") {
                    val cue = timeMs?.let(project::preludeAt)
                    if (project.textLayerVisible && cue != null) {
                        if (cue.isNotEmpty()) drawPrelude(canvas, context, project, cue, width, height)
                    } else if (project.textLayerVisible) drawTextContent(canvas, context, project, surahName, frame, width, height, timeMs, boundsWidth, boundsHeight) { ayah, rect ->
                        measured += SceneElementBounds("verse", ayah, rect.left, rect.top, rect.right, rect.bottom)
                    }
                } else {
                    val media = mediaById[id]
                    val bitmap = layerBitmaps[id]
                    val time = timeMs ?: frame.startMs
                    if (media != null && bitmap != null && media.visible && !media.needsRelink && time in media.startMs until media.endMs) {
                        drawMediaBitmap(canvas, bitmap, media, width, height)
                        measured += mediaBounds(media, bitmap.width, bitmap.height, width, height)
                    }
                }
            }
        } finally {
            canvas.restore()
        }
        onBounds?.invoke(measured.groupBy { it.id to it.ayah }.values.map { it.reduce(SceneElementBounds::union) })
    }

    private fun drawPrelude(canvas: Canvas, context: Context, project: StudioProject, cue: String, width: Int, height: Int) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = project.textColor.toInt()
            textSize = project.fontSize * project.textScale * minOf(width, height) / 360f
            typeface = QuranFonts.typeface(context, QuranFonts.DEFAULT_ID)
            textLocale = Locale.forLanguageTag("ar")
        }
        val layout = textLayout(cue, paint, (width * .82f).toInt().coerceAtLeast(1))
        canvas.withTranslation((.5f + project.textX) * width - layout.width / 2f,
            (.5f + project.textY) * height - layout.height / 2f) { layout.draw(this) }
    }

    fun mediaBounds(media: StudioMedia, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int): SceneElementBounds {
        val targetWidth = width * .45f * media.scale
        val targetHeight = targetWidth * sourceHeight.coerceAtLeast(1) / sourceWidth.coerceAtLeast(1)
        val centerX = width * (.5f + media.x)
        val centerY = height * (.5f + media.y)
        return SceneElementBounds(media.id, left = (centerX - targetWidth / 2) / width,
            top = (centerY - targetHeight / 2) / height, right = (centerX + targetWidth / 2) / width, bottom = (centerY + targetHeight / 2) / height)
    }

    fun drawMediaBitmap(canvas: Canvas, bitmap: Bitmap, media: StudioMedia, width: Int, height: Int) {
        if (bitmap.isRecycled || !media.visible || media.needsRelink) return
        val bounds = mediaBounds(media, bitmap.width, bitmap.height, width, height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = (media.opacity.coerceIn(0f, 1f) * 255).roundToInt() }
        canvas.drawBitmap(bitmap, null, RectF(bounds.left * width, bounds.top * height, bounds.right * width, bounds.bottom * height), paint)
    }

    /** Shared metric layout preserves Arabic shaping while each ayah retains its own style. */
    private fun drawTextContent(canvas: Canvas, context: Context, project: StudioProject,
        surahName: String, frame: StudioFrame, width: Int, height: Int, timeMs: Long?, boundsWidth: Int, boundsHeight: Int, onBounds: (Int, RectF) -> Unit) {
        check(frame.words.isNotEmpty() && frame.words.all { it.text.isNotBlank() }) {
            "نص الإطار غير جاهز. حمّل بيانات المصدر أو أدخل النص قبل المعاينة والتصدير."
        }
        val shortEdge = minOf(width, height).toFloat()
        val unit = shortEdge / 360f
        val ayahs = frame.words.map { it.ayahNumber }.distinct()
        val styles = ayahs.associateWith(project::styleForAyah)
        val effects = ayahs.associateWith { EffectsMath.forAyah(project, it) }
        val poses = ayahs.associateWith { ayah ->
            EffectsMath.pose(effects.getValue(ayah), EffectsMath.interval(project, frame, ayah), timeMs, shortEdge * .065f)
        }
        val inset = (effects.values.maxOfOrNull { effect -> effect.strokeWidth + if (effect.shadowRadius > 0f)
            effect.shadowRadius * 2f + maxOf(abs(effect.shadowDx), abs(effect.shadowDy)) else 0f } ?: 0f).coerceAtLeast(0f) * unit
        val margin = shortEdge * .09f + inset
        val contentWidth = (width - margin * 2).toInt().coerceAtLeast(80)
        val state = VerseDrawState(styles.mapValues { it.value.textColor.toInt() }, effects, poses, unit)
        val annotationFont = ResourcesCompat.getFont(context, R.font.arabic) ?: Typeface.create("sans-serif", Typeface.NORMAL)
        val sizes = styles.mapValues { (_,style) -> style.fontSize.coerceIn(12f,120f) * unit }.toMutableMap()
        val ranges = mutableMapOf<Int, IntRange>()
        val text = SpannableStringBuilder()
        frame.words.forEach { word ->
            val metricStart=text.length
            if (text.isNotEmpty()) text.append(' ')
            val start=text.length
            val style=styles.getValue(word.ayahNumber)
            val glyph=project.verseAnnotations[word.ayahNumber]?.wordGlyphs?.get(word.wordIndex)
            val displayedWord = QuranFonts.wordText(style.fontId, glyph, word.text)
            text.append(displayedWord)
            val wordEnd=text.length
            val page=QuranFonts.wordPage(style.fontId,glyph)
            val font=QuranFonts.typeface(context,QuranFonts.wordTypefaceId(style.fontId, displayedWord),page,style.textColor)
            text.setSpan(VerseMetricSpan(word.ayahNumber,sizes,font),metricStart,wordEnd,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if(project.metadataDisplay.showAyah && word.isVerseEnd && word.ayahNumber>0) {
                val marker=verseMarker(style,word.ayahNumber)
                if(marker.isNotEmpty()) {
                    val markerStart=text.length;text.append('\u00A0');text.append(marker)
                    val markerFont=if(nativeOrnament(style) && style.verseNumberStyle in setOf("auto","ornament")) QuranFonts.typeface(context,"uthmanic") else annotationFont
                    text.setSpan(VerseMetricSpan(word.ayahNumber,sizes,markerFont),markerStart,text.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            text.setSpan(VersePaintSpan(word.ayahNumber,state),start,text.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            ranges[word.ayahNumber]=ranges[word.ayahNumber]?.let { it.first until text.length } ?: (start until text.length)
        }
        val paint=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color=project.textColor.toInt();typeface=annotationFont;textLocale=Locale.forLanguageTag("ar");textSize=30f*unit
        }
        val lines=annotationLines(project,frame,surahName)
        val rowGap=shortEdge*.018f
        val sectionGap=if(lines.isEmpty())0f else shortEdge*.08f
        val translationSizes=styles.mapValues { it.value.translationFontSize.coerceIn(10f,64f)*unit }.toMutableMap()
        var metadataSize=project.metadataDisplay.metadataFontSize*unit
        var reciterSize=project.metadataDisplay.reciterFontSize*unit
        var referenceSize=14f*unit
        var layout=textLayout(text,paint,contentWidth,extraSpacing=inset*.35f)
        var rows=emptyList<RenderedAnnotation>()
        fun annotationRow(line:AnnotationLine,size:Float):RenderedAnnotation {
            val style=styles.getValue(line.ayah)
            val rowPaint=TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color=if(line.translation)style.translationColor.toInt() else project.metadataDisplay.metadataColor.toInt()
                typeface=annotationFont;textSize=size
            }
            return RenderedAnnotation(line,rowPaint,annotationLayout(line,rowPaint,contentWidth))
        }
        fun buildRows():List<RenderedAnnotation> = buildList {
            lines.forEach { line ->
                line.sourceReference?.let { add(annotationRow(line.copy(text=it,translation=false,sourceReference=null),referenceSize)) }
                add(annotationRow(line,if(line.translation)translationSizes.getValue(line.ayah)
                    else if(line.text==reciterLabel(project))reciterSize else metadataSize))
            }
        }
        fun totalHeight():Float=layout.height+inset*2+sectionGap+rows.sumOf { it.layout.height }.toFloat()+rowGap*(rows.size-1).coerceAtLeast(0)
        fun ayahLineCount(ayah:Int):Int {
            val range=ranges.getValue(ayah)
            return layout.getLineForOffset(range.last.coerceAtLeast(range.first))-layout.getLineForOffset(range.first)+1
        }
        fun limitedAyahs()=ayahs.filter { styles.getValue(it).maxLines>0 }
        fun meetsLineLimits()=limitedAyahs().all { ayahLineCount(it)<=styles.getValue(it).maxLines }
        fun fitLineLimits() {
            if(meetsLineLimits())return
            val limited=limitedAyahs()
            check(limited.none { !styles.getValue(it).autoFitText && ayahLineCount(it)>styles.getValue(it).maxLines }) {
                "النص يتجاوز حد الأسطر. فعّل التصغير التلقائي أو قلّل حجم النص أو كلمات الإطار."
            }
            val flexible=limited.filter { styles.getValue(it).autoFitText }
            val initial=sizes.toMap()
            fun measure(scale:Float):Boolean {
                flexible.forEach { sizes[it]=(initial.getValue(it)*scale).coerceAtLeast(.125f*unit) }
                layout=textLayout(text,paint,contentWidth,extraSpacing=inset*.35f)
                return meetsLineLimits()
            }
            check(measure(0f)) { "النص لا يتسع ضمن حد الأسطر؛ قلّل كلمات الإطار أو ارفع حد الأسطر." }
            var low=0f;var high=1f
            repeat(22) {
                val middle=(low+high)/2f
                if(measure(middle))low=middle else high=middle
            }
            measure(low)
        }
        var attempts=0
        while(true) {
            fitLineLimits()
            rows=buildRows()
            if(totalHeight()<=height*.8f)break
            val canShrink=ayahs.filter { styles.getValue(it).autoFitText }
            fun floor(ayah:Int)=if(styles.getValue(ayah).maxLines>0).125f*unit else 6f*unit
            val reducible=canShrink.isNotEmpty() && (canShrink.any { sizes.getValue(it)>floor(it) || translationSizes.getValue(it)>6f*unit } || metadataSize>5f*unit || referenceSize>5f*unit)
            check(attempts++<100 && reducible) {
                "نص الإطار وترجمته يتجاوز المساحة المحددة. فعّل التصغير التلقائي أو قلّل حجم النص أو كلمات الإطار."
            }
            canShrink.forEach { ayah ->
                sizes[ayah]=(sizes.getValue(ayah)*.92f).coerceAtLeast(floor(ayah))
                translationSizes[ayah]=(translationSizes.getValue(ayah)*.94f).coerceAtLeast(6f*unit)
            }
            metadataSize=(metadataSize*.94f).coerceAtLeast(5f*unit)
            reciterSize=(reciterSize*.94f).coerceAtLeast(5f*unit)
            referenceSize=(referenceSize*.94f).coerceAtLeast(5f*unit)
            layout=textLayout(text,paint,contentWidth,extraSpacing=inset*.35f)
        }
        val top=(height-totalHeight())/2f
        fun withStyle(ayah:Int,block:()->Unit) {
            val style=styles.getValue(ayah)
            canvas.save()
            try {
                canvas.translate(width*style.textX,height*style.textY)
                canvas.scale(style.textScale,style.textScale,width/2f,height/2f)
                withPose(canvas,poses.getValue(ayah),width,height,block)
            } finally { canvas.restore() }
        }
        ayahs.forEach { ayah ->
            if(poses.getValue(ayah).alpha>0f) {
                state.ayah=ayah
                withStyle(ayah) { canvas.withTranslation(margin,top+inset) {
                    measuredLayoutBounds(this, layout, ranges.getValue(ayah).first, ranges.getValue(ayah).last + 1, boundsWidth, boundsHeight)?.let { onBounds(ayah, it) }
                    if(effects.getValue(ayah).strokeWidth>0f) {state.stroke=true;layout.draw(this)}
                    state.stroke=false;layout.draw(this)
                } }
            }
        }
        if(rows.isNotEmpty()) {
            val ornamentY=top+layout.height+inset*2+sectionGap*.45f
            val ornament=Paint(Paint.ANTI_ALIAS_FLAG).apply {color=styles.getValue(ayahs.first()).textColor.toInt();alpha=(85*(poses.values.maxOfOrNull { it.alpha }?:1f)).roundToInt();strokeWidth=shortEdge*.0015f}
            canvas.drawLine(width/2f-shortEdge*.08f,ornamentY,width/2f+shortEdge*.08f,ornamentY,ornament)
            var rowTop=top+layout.height+inset*2+sectionGap
            rows.forEach { row ->
                withStyle(row.line.ayah) {canvas.withTranslation(margin,rowTop){
                    if (poses.getValue(row.line.ayah).alpha > 0f) measuredLayoutBounds(this, row.layout, 0, row.line.text.length, boundsWidth, boundsHeight)?.let { onBounds(row.line.ayah, it) }
                    row.layout.draw(this)
                }}
                rowTop+=row.layout.height+rowGap
            }
        }
        drawFixedMetadata(canvas, project, frame, surahName, annotationFont, width, height, unit)
    }

    private fun measuredLayoutBounds(canvas: Canvas, layout: StaticLayout, start: Int, end: Int, width: Int, height: Int): RectF? {
        val path = Path()
        layout.getSelectionPath(start.coerceIn(0, layout.text.length), end.coerceIn(0, layout.text.length), path)
        val rect = RectF()
        path.computeBounds(rect, true)
        val matrix = Matrix()
        @Suppress("DEPRECATION")
        canvas.getMatrix(matrix)
        matrix.mapRect(rect)
        if (!rect.intersect(0f, 0f, width.toFloat(), height.toFloat())) return null
        return RectF(rect.left / width, rect.top / height, rect.right / width, rect.bottom / height)
    }

    private fun reciterLabel(project: StudioProject): String = project.reciterDisplayName.takeIf { it.isNotBlank() }?.let { "القارئ $it" }.orEmpty()

    private fun drawFixedMetadata(canvas: Canvas, project: StudioProject, frame: StudioFrame, surahName: String,
        font: Typeface, width: Int, height: Int, unit: Float) {
        val metadata = project.metadataDisplay
        data class Label(val text: String, val size: Float)
        val fixed = if (metadata.keepVisible) buildList {
            frame.words.map { it.ayahNumber }.distinct().forEach { ayah ->
                EffectsMath.metadata(metadata, surahName, ayah, project.verseAnnotations[ayah]).takeIf { it.isNotBlank() }?.let { add(Label(it, metadata.metadataFontSize * unit)) }
            }
            if (metadata.showReciter && metadata.reciterPosition == "with-metadata" && reciterLabel(project).isNotBlank()) add(Label(reciterLabel(project), metadata.reciterFontSize * unit))
        } else emptyList()
        val margin = minOf(width, height) * .035f
        fun render(labels: List<Label>, x: Float, y: Float, corner: String? = null) {
            if (labels.isEmpty()) return
            var scale = 1f
            fun build() = labels.map { label ->
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                    typeface = font; color = metadata.metadataColor.toInt(); textSize = label.size * scale
                }
                val desired = kotlin.math.ceil(Layout.getDesiredWidth(label.text, paint).toDouble()).toInt().coerceAtLeast(1)
                textLayout(label.text, paint, minOf(desired, (width - margin * 2).toInt().coerceAtLeast(1)))
            }
            var layouts = build()
            while (layouts.sumOf { it.height } > height - margin * 2 && scale > .2f) { scale *= .9f; layouts = build() }
            check(layouts.sumOf { it.height } <= height - margin * 2) { "بيانات المشهد لا تتسع. قلّل حجمها أو عدد البيانات الظاهرة." }
            val blockWidth = layouts.maxOf { it.width }.toFloat()
            val blockHeight = layouts.sumOf { it.height }.toFloat()
            val centerX = when (corner) {
                "top-left", "bottom-left" -> margin + blockWidth / 2
                "top-right", "bottom-right" -> width - margin - blockWidth / 2
                else -> (width * x).coerceIn(margin + blockWidth / 2, width - margin - blockWidth / 2)
            }
            var top = when (corner) {
                "top-left", "top-right" -> margin
                "bottom-left", "bottom-right" -> height - margin - blockHeight
                else -> (height * y - blockHeight / 2).coerceIn(margin, height - margin - blockHeight)
            }
            layouts.forEach { layout -> canvas.withTranslation(centerX - layout.width / 2f, top) { layout.draw(this) }; top += layout.height }
        }
        render(fixed, metadata.metadataX, metadata.metadataY)
        if (metadata.showReciter && metadata.reciterPosition != "with-metadata" && reciterLabel(project).isNotBlank()) {
            render(listOf(Label(reciterLabel(project), metadata.reciterFontSize * unit)), metadata.reciterX, metadata.reciterY,
                metadata.reciterPosition.takeUnless { it == "custom" })
        }
    }

    private fun nativeOrnament(style:VerseStyle)=style.fontId=="uthmanic" || style.fontId=="qpc-hafs" || style.fontId.startsWith("qcf-")

    internal fun verseMarker(style:VerseStyle,ayah:Int):String {
        val digits=EffectsMath.digits(ayah)
        return when(style.verseNumberStyle) {
            "none"->""
            "plain"->digits
            "parentheses"->"($digits)"
            "ornament"->if(nativeOrnament(style))digits else "\u06DD$digits"
            else->if(nativeOrnament(style))digits else "﴿$digits﴾"
        }
    }

    internal fun annotationLines(project:StudioProject,frame:StudioFrame,surahName:String):List<AnnotationLine> = buildList {
        frame.words.groupBy { it.ayahNumber }.forEach { (ayah,words) ->
            val style=project.styleForAyah(ayah)
            val annotation=project.verseAnnotations[ayah]
            if(style.translationEnabled) {
                val translation=if(style.translationMode=="words") {
                    check(annotation!=null && words.all { !annotation.wordTranslations[it.wordIndex].isNullOrBlank() }) {
                        "معاني الكلمات المطلوبة غير متاحة من Quran.com. حمّل بياناتها أو اختر ترجمة الآية كاملة."
                    }
                    words.joinToString(" "){annotation.wordTranslations.getValue(it.wordIndex)}
                }else annotation?.translation.orEmpty()
                if(translation.isNotBlank()) {
                    val reference=if(ayah==0)"البسملة · \u2066[1:1]\u2069"else"\u2066[${project.surahId}:$ayah]\u2069"
                    add(AnnotationLine(ayah,translation,true,reference.takeIf {project.metadataDisplay.showTranslationReference}))
                }
            }
            if (!project.metadataDisplay.keepVisible) {
                val meta=EffectsMath.metadata(project.metadataDisplay,surahName,ayah,annotation)
                if(meta.isNotBlank())add(AnnotationLine(ayah,meta,false))
            }
        }
        if (!project.metadataDisplay.keepVisible && project.metadataDisplay.showReciter && project.metadataDisplay.reciterPosition == "with-metadata" && reciterLabel(project).isNotBlank())
            frame.words.firstOrNull()?.let { add(AnnotationLine(it.ayahNumber, reciterLabel(project), false)) }
    }

    private class VerseMetricSpan(private val ayah:Int,private val sizes:Map<Int,Float>,private val font:Typeface):MetricAffectingSpan() {
        override fun updateMeasureState(paint:TextPaint) {paint.textSize=sizes.getValue(ayah);paint.typeface=font}
        override fun updateDrawState(paint:TextPaint)=updateMeasureState(paint)
    }

    private inline fun withPose(canvas: Canvas, pose: TextEffectPose, width: Int, height: Int, draw: () -> Unit) {
        // Fade the composed ayah, including overlapping Arabic marks, outline and shadow.
        // Per-glyph alpha would brighten overlaps (two 50% glyphs become 75%).
        val saved = if (pose.alpha < 1f) canvas.saveLayerAlpha(null, (pose.alpha * 255).roundToInt().coerceIn(0,255)) else canvas.save()
        try {
            canvas.translate(0f, pose.offsetY)
            canvas.scale(pose.scale, pose.scale, width / 2f, height / 2f)
            draw()
        } finally { canvas.restoreToCount(saved) }
    }

    private data class RenderedAnnotation(val line: AnnotationLine, val paint: TextPaint, val layout: StaticLayout)
    private class VerseDrawState(val colors: Map<Int,Int>, val effects: Map<Int, TextEffects>,
        val poses: Map<Int, TextEffectPose>, val unit: Float) {
        var ayah: Int? = null
        var stroke = false
    }

    private class VersePaintSpan(private val ayah: Int, private val state: VerseDrawState) : CharacterStyle() {
        override fun updateDrawState(paint: TextPaint) {
            paint.clearShadowLayer()
            val effect = state.effects.getValue(ayah)
            val alpha = if (state.ayah == ayah) 1f else 0f
            val color = if (state.stroke) effect.strokeColor.toInt() else state.colors.getValue(ayah)
            paint.color = color
            paint.alpha = (Color.alpha(color) * alpha).roundToInt().coerceIn(0, 255)
            paint.style = if (state.stroke) Paint.Style.STROKE else Paint.Style.FILL
            paint.strokeWidth = effect.strokeWidth * state.unit
            paint.strokeJoin = Paint.Join.ROUND
            if (!state.stroke && effect.shadowRadius > 0f && alpha > 0f) {
                val shadow = effect.shadowColor.toInt()
                val shadowAlpha = (Color.alpha(shadow) * alpha).roundToInt().coerceIn(0, 255)
                paint.setShadowLayer(effect.shadowRadius * state.unit, effect.shadowDx * state.unit,
                    effect.shadowDy * state.unit, (shadow and 0x00FFFFFF) or (shadowAlpha shl 24))
            }
        }
    }

    private fun verseFrame(verse: Verse): StudioFrame {
        val words = verse.publisherTokens()
        return StudioFrame(words = words.mapIndexed { i, word -> TimedWord(verse.surahId, verse.number, i + 1, word, 0, 1, i == words.lastIndex) },
            startMs = 0, endMs = 1)
    }

    /** Official plaintext alone selects its paragraph direction; references use separate RTL rows. */
    internal fun annotationLayout(line: AnnotationLine, paint: TextPaint, width: Int): StaticLayout =
        textLayout(line.text, paint, width,
            if (line.translation) TextDirectionHeuristics.FIRSTSTRONG_LTR else TextDirectionHeuristics.RTL)

    // Layout.BREAK_STRATEGY_HIGH_QUALITY is the public API 23 name of the identical LineBreaker mode.
    @android.annotation.SuppressLint("WrongConstant")
    private fun textLayout(text: CharSequence, paint: TextPaint, width: Int,
        direction: TextDirectionHeuristic = TextDirectionHeuristics.RTL, extraSpacing: Float = 0f): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(direction)
            .setIncludePad(true)
            .setLineSpacing(extraSpacing, 1.25f)
            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

}
