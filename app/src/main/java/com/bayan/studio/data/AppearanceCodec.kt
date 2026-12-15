package com.bayan.studio.data

import org.json.JSONObject

/** Settings only: never serializes Quran text, translations, or API annotations. */
internal object AppearanceCodec {
    fun style(s:VerseStyle):JSONObject = JSONObject().put("fontId",s.fontId).put("fontSize",s.fontSize.toDouble()).put("textColor",s.textColor)
        .put("textX",s.textX.toDouble()).put("textY",s.textY.toDouble()).put("textScale",s.textScale.toDouble()).put("maxLines",s.maxLines)
        .put("autoFitText",s.autoFitText).put("verseNumberStyle",s.verseNumberStyle).put("translationEnabled",s.translationEnabled)
        .put("translationResourceId",s.translationResourceId ?: JSONObject.NULL).put("translationFontSize",s.translationFontSize.toDouble())
        .put("translationColor",s.translationColor).put("translationMode",s.translationMode).put("wordLimitEnabled",s.wordLimitEnabled)
        .put("maxWordsPerFrame",s.maxWordsPerFrame).put("mergeVerses",s.mergeVerses)
    fun style(j:JSONObject):VerseStyle=VerseStyle(j.string("fontId","amiri"),j.number("fontSize",30).toFloat(),j.number("textColor",0xFFF8F3E8).toLong(),
        j.number("textX",0).toFloat(),j.number("textY",0).toFloat(),j.number("textScale",1).toFloat(),j.number("maxLines",0).toInt(),
        j.bool("autoFitText",true),j.string("verseNumberStyle","auto"),j.bool("translationEnabled",false),
        if(j.isNull("translationResourceId"))null else j.number("translationResourceId",0).toInt(),j.number("translationFontSize",18).toFloat(),
        j.number("translationColor",0xFFE6E9E3).toLong(),j.string("translationMode","ayah"),j.bool("wordLimitEnabled",true),j.number("maxWordsPerFrame",6).toInt(),j.bool("mergeVerses",false))
    fun effects(e: TextEffects) = JSONObject().put("fadeInMs", e.fadeInMs).put("fadeOutMs",e.fadeOutMs)
        .put("strokeWidth",e.strokeWidth.toDouble()).put("strokeColor",e.strokeColor)
        .put("shadowRadius",e.shadowRadius.toDouble()).put("shadowDx",e.shadowDx.toDouble()).put("shadowDy",e.shadowDy.toDouble()).put("shadowColor",e.shadowColor)
        .put("entrance",e.entrance).put("entranceDurationMs",e.entranceDurationMs)
    fun effects(j:JSONObject) = TextEffects(
        fadeInMs=j.number("fadeInMs",0).toLong(), fadeOutMs=j.number("fadeOutMs",0).toLong(),
        strokeWidth=j.number("strokeWidth",0).toFloat(),strokeColor=j.number("strokeColor",0xFF000000).toLong(),
        shadowRadius=j.number("shadowRadius",0).toFloat(),shadowDx=j.number("shadowDx",2).toFloat(),shadowDy=j.number("shadowDy",2).toFloat(),shadowColor=j.number("shadowColor",0xCC000000).toLong(),
        entrance=j.string("entrance","none"),entranceDurationMs=j.number("entranceDurationMs",350).toLong())
    fun background(b:BackgroundSettings) = JSONObject().put("cropLeft",b.cropLeft.toDouble()).put("cropTop",b.cropTop.toDouble()).put("cropRight",b.cropRight.toDouble()).put("cropBottom",b.cropBottom.toDouble())
        .put("scale",b.scale.toDouble()).put("offsetX",b.offsetX.toDouble()).put("offsetY",b.offsetY.toDouble()).put("rotationDegrees",b.rotationDegrees).put("mirrorX",b.mirrorX).put("fit",b.fit)
        .put("videoStartMs",b.videoStartMs).put("videoEndMs",b.videoEndMs ?: JSONObject.NULL).put("videoMuted",b.videoMuted).put("videoVolume",b.videoVolume.toDouble()).put("videoLoop",b.videoLoop)
    fun background(j:JSONObject) = BackgroundSettings(
        cropLeft=j.number("cropLeft",0).toFloat(),cropTop=j.number("cropTop",0).toFloat(),cropRight=j.number("cropRight",1).toFloat(),cropBottom=j.number("cropBottom",1).toFloat(),
        scale=j.number("scale",1).toFloat(),offsetX=j.number("offsetX",0).toFloat(),offsetY=j.number("offsetY",0).toFloat(),rotationDegrees=j.number("rotationDegrees",0).toInt(),mirrorX=j.bool("mirrorX",false),fit=j.string("fit","cover"),
        videoStartMs=j.number("videoStartMs",0).toLong(),videoEndMs=if(j.isNull("videoEndMs"))null else j.number("videoEndMs",0).toLong(),videoMuted=j.bool("videoMuted",true),videoVolume=j.number("videoVolume",1).toFloat(),videoLoop=j.bool("videoLoop",true))
    fun metadata(m:MetadataDisplay) = JSONObject().put("showSurah",m.showSurah).put("showAyah",m.showAyah).put("showPage",m.showPage).put("showJuz",m.showJuz).put("showHizb",m.showHizb).put("showRub",m.showRub).put("showRuku",m.showRuku).put("showManzil",m.showManzil).put("showTranslationReference",m.showTranslationReference)
        .put("showReciter",m.showReciter).put("reciterPosition",m.reciterPosition).put("reciterX",m.reciterX.toDouble()).put("reciterY",m.reciterY.toDouble()).put("reciterFontSize",m.reciterFontSize.toDouble())
        .put("keepVisible",m.keepVisible).put("metadataX",m.metadataX.toDouble()).put("metadataY",m.metadataY.toDouble()).put("metadataFontSize",m.metadataFontSize.toDouble()).put("metadataColor",m.metadataColor)
    fun metadata(j:JSONObject) = MetadataDisplay(j.bool("showSurah",true),j.bool("showAyah",true),j.bool("showPage",false),j.bool("showJuz",false),j.bool("showHizb",false),j.bool("showRub",false),j.bool("showRuku",false),j.bool("showManzil",false),j.bool("showTranslationReference",true),
        showReciter=j.bool("showReciter",false),reciterPosition=j.string("reciterPosition","with-metadata"),reciterX=j.number("reciterX",.5).toFloat(),reciterY=j.number("reciterY",.1).toFloat(),reciterFontSize=j.number("reciterFontSize",14).toFloat(),
        keepVisible=j.bool("keepVisible",false),metadataX=j.number("metadataX",.5).toFloat(),metadataY=j.number("metadataY",.86).toFloat(),metadataFontSize=j.number("metadataFontSize",14).toFloat(),metadataColor=j.number("metadataColor",0xFFF8F3E8L).toLong())
    private fun JSONObject.number(k:String,d:Number):Number {
        if(!has(k))return d
        val v=get(k); require(v is Number && v.toDouble().isFinite()) { "Invalid number: $k" }; return v
    }
    private fun JSONObject.bool(k:String,d:Boolean):Boolean { if(!has(k))return d;return (get(k) as? Boolean) ?: error("Invalid boolean: $k") }
    private fun JSONObject.string(k:String,d:String):String { if(!has(k))return d; return (get(k) as? String) ?: error("Invalid string: $k") }
}
