package com.bayan.studio.data

import org.json.JSONArray
import org.json.JSONObject

/** Explicit defaults apply only while creating a project. Cancellation restores the app's baseline. */
data class StudioDefaults(
    val reciterId: Int? = null, val translationResourceId: Int? = null,
    val translationEnabled: Boolean = false, val maxWordsPerFrame: Int = 6,
    val wordLimitEnabled: Boolean = true, val maxLines: Int = 0, val autoFitText: Boolean = true,
    val splitAtSilence: Boolean = false, val exportResolution: Int = 720, val previewResolution: Int = 720,
    val leadInMs: Long = 0, val tailOutMs: Long = 0, val fontId: String = "amiri", val fontSize: Float = 30f,
    val verseNumberStyle: String = "auto", val translationMode: String = "ayah", val exportFrameRate: Int = 30,
    val includeBasmalah: Boolean = true,
    val studioReciter: StudioReciter? = null,
    val activeOverrides: Set<DefaultSetting> = buildSet {
        if (reciterId != null || studioReciter != null) add(DefaultSetting.RECITER)
        if (!includeBasmalah) add(DefaultSetting.BASMALAH)
        if (translationResourceId != null) add(DefaultSetting.TRANSLATION_RESOURCE)
        if (translationEnabled) add(DefaultSetting.TRANSLATION_ENABLED)
        if (translationMode != "ayah") add(DefaultSetting.TRANSLATION_MODE)
        if (fontId != "amiri") add(DefaultSetting.FONT)
        if (fontSize != 30f) add(DefaultSetting.FONT_SIZE)
        if (!wordLimitEnabled) add(DefaultSetting.WORD_LIMIT)
        if (maxWordsPerFrame != 6) add(DefaultSetting.MAX_WORDS)
        if (maxLines != 0) add(DefaultSetting.MAX_LINES)
        if (!autoFitText) add(DefaultSetting.AUTO_FIT)
        if (verseNumberStyle != "auto") add(DefaultSetting.VERSE_NUMBER)
        if (splitAtSilence) add(DefaultSetting.SILENCE)
        if (previewResolution != 720) add(DefaultSetting.PREVIEW_RESOLUTION)
        if (exportResolution != 720) add(DefaultSetting.EXPORT_RESOLUTION)
        if (exportFrameRate != 30) add(DefaultSetting.EXPORT_FRAME_RATE)
        if (leadInMs != 0L) add(DefaultSetting.LEAD_IN)
        if (tailOutMs != 0L) add(DefaultSetting.TAIL_OUT)
    },
) {
    fun isActive(setting: DefaultSetting): Boolean = setting in activeOverrides

    fun withOverride(setting: DefaultSetting, update: (StudioDefaults) -> StudioDefaults): StudioDefaults =
        update(this).copy(activeOverrides = activeOverrides + setting)

    fun cancelOverride(setting: DefaultSetting): StudioDefaults {
        val removed = if (setting == DefaultSetting.TRANSLATION_RESOURCE && translationMode != "words")
            setOf(setting, DefaultSetting.TRANSLATION_ENABLED) else setOf(setting)
        return copy(activeOverrides = activeOverrides - removed).effective()
    }

    fun effective(): StudioDefaults = copy(
        reciterId = reciterId.takeIf { isActive(DefaultSetting.RECITER) },
        studioReciter = studioReciter.takeIf { isActive(DefaultSetting.RECITER) },
        includeBasmalah = if (isActive(DefaultSetting.BASMALAH)) includeBasmalah else true,
        translationResourceId = translationResourceId.takeIf { isActive(DefaultSetting.TRANSLATION_RESOURCE) },
        translationEnabled = if (isActive(DefaultSetting.TRANSLATION_ENABLED)) translationEnabled else false,
        translationMode = if (isActive(DefaultSetting.TRANSLATION_MODE)) translationMode else "ayah",
        fontId = if (isActive(DefaultSetting.FONT)) fontId else "amiri",
        fontSize = if (isActive(DefaultSetting.FONT_SIZE)) fontSize else 30f,
        wordLimitEnabled = if (isActive(DefaultSetting.WORD_LIMIT)) wordLimitEnabled else true,
        maxWordsPerFrame = if (isActive(DefaultSetting.MAX_WORDS)) maxWordsPerFrame else 6,
        maxLines = if (isActive(DefaultSetting.MAX_LINES)) maxLines else 0,
        autoFitText = if (isActive(DefaultSetting.AUTO_FIT)) autoFitText else true,
        verseNumberStyle = if (isActive(DefaultSetting.VERSE_NUMBER)) verseNumberStyle else "auto",
        splitAtSilence = if (isActive(DefaultSetting.SILENCE)) splitAtSilence else false,
        previewResolution = if (isActive(DefaultSetting.PREVIEW_RESOLUTION)) previewResolution else 720,
        exportResolution = if (isActive(DefaultSetting.EXPORT_RESOLUTION)) exportResolution else 720,
        exportFrameRate = if (isActive(DefaultSetting.EXPORT_FRAME_RATE)) exportFrameRate else 30,
        leadInMs = if (isActive(DefaultSetting.LEAD_IN)) leadInMs else 0,
        tailOutMs = if (isActive(DefaultSetting.TAIL_OUT)) tailOutMs else 0,
    )

    fun applyTo(p: StudioProject): StudioProject = p.copy(
        reciterId = if (isActive(DefaultSetting.RECITER)) reciterId ?: p.reciterId else p.reciterId,
        includeBasmalah = if (isActive(DefaultSetting.BASMALAH)) includeBasmalah else p.includeBasmalah,
        translationResourceId = if (isActive(DefaultSetting.TRANSLATION_RESOURCE)) translationResourceId else p.translationResourceId,
        translationEnabled = if (isActive(DefaultSetting.TRANSLATION_ENABLED)) translationEnabled else p.translationEnabled,
        translationMode = if (isActive(DefaultSetting.TRANSLATION_MODE)) translationMode else p.translationMode,
        fontId = if (isActive(DefaultSetting.FONT)) fontId else p.fontId,
        fontSize = if (isActive(DefaultSetting.FONT_SIZE)) fontSize else p.fontSize,
        wordLimitEnabled = if (isActive(DefaultSetting.WORD_LIMIT)) wordLimitEnabled else p.wordLimitEnabled,
        maxWordsPerFrame = if (isActive(DefaultSetting.MAX_WORDS)) maxWordsPerFrame else p.maxWordsPerFrame,
        maxLines = if (isActive(DefaultSetting.MAX_LINES)) maxLines else p.maxLines,
        autoFitText = if (isActive(DefaultSetting.AUTO_FIT)) autoFitText else p.autoFitText,
        verseNumberStyle = if (isActive(DefaultSetting.VERSE_NUMBER)) verseNumberStyle else p.verseNumberStyle,
        splitAtSilence = if (isActive(DefaultSetting.SILENCE)) splitAtSilence else p.splitAtSilence,
        previewResolution = if (isActive(DefaultSetting.PREVIEW_RESOLUTION)) previewResolution else p.previewResolution,
        exportResolution = if (isActive(DefaultSetting.EXPORT_RESOLUTION)) exportResolution else p.exportResolution,
        exportFrameRate = if (isActive(DefaultSetting.EXPORT_FRAME_RATE)) exportFrameRate else p.exportFrameRate,
        leadInMs = if (isActive(DefaultSetting.LEAD_IN)) leadInMs else p.leadInMs,
        tailOutMs = if (isActive(DefaultSetting.TAIL_OUT)) tailOutMs else p.tailOutMs,
    )

    fun valid(): Boolean = (reciterId == null || reciterId > 0) && studioReciter?.isValid() != false && QuranStructure.isValid(
        StudioProject(title = "إعدادات", surahId = 1, startAyah = 1, endAyah = 7).copy(
            reciterId = reciterId ?: 7, includeBasmalah = includeBasmalah,
            translationResourceId = translationResourceId, translationEnabled = translationEnabled,
            translationMode = translationMode, fontId = fontId, fontSize = fontSize, wordLimitEnabled = wordLimitEnabled,
            maxWordsPerFrame = maxWordsPerFrame, maxLines = maxLines, autoFitText = autoFitText,
            verseNumberStyle = verseNumberStyle, splitAtSilence = splitAtSilence,
            exportResolution = exportResolution, previewResolution = previewResolution, exportFrameRate = exportFrameRate,
            leadInMs = leadInMs, tailOutMs = tailOutMs,
        ),
    )

    fun json(): String = JSONObject().put("version", 2)
        .put("reciterId", reciterId ?: JSONObject.NULL).put("includeBasmalah", includeBasmalah)
        .put("studioReciter", studioReciter?.toJson() ?: JSONObject.NULL)
        .put("translationResourceId", translationResourceId ?: JSONObject.NULL)
        .put("translationEnabled", translationEnabled).put("translationMode", translationMode)
        .put("fontId", fontId).put("fontSize", fontSize.toDouble()).put("verseNumberStyle", verseNumberStyle)
        .put("wordLimitEnabled", wordLimitEnabled).put("maxWordsPerFrame", maxWordsPerFrame)
        .put("maxLines", maxLines).put("autoFitText", autoFitText).put("splitAtSilence", splitAtSilence)
        .put("previewResolution", previewResolution).put("exportResolution", exportResolution).put("exportFrameRate", exportFrameRate)
        .put("leadInMs", leadInMs).put("tailOutMs", tailOutMs)
        .put("activeOverrides", JSONArray(DefaultSetting.entries.filter(::isActive).map { it.storageKey })).toString()

    companion object {
        fun decode(raw: String): StudioDefaults = runCatching {
            val j = JSONObject(raw)
            val active = if (j.has("activeOverrides")) {
                val list = j.getJSONArray("activeOverrides")
                (0 until list.length()).mapNotNull { DefaultSetting.fromStorage(list.getString(it)) }.toSet()
            } else {
                // Older files stored values without a flag. Preserve all supplied choices.
                DefaultSetting.entries.filter { j.has(it.storageKey) && !j.isNull(it.storageKey) }.toSet()
            }
            StudioDefaults(
                reciterId = if (j.isNull("reciterId")) null else j.getInt("reciterId"),
                studioReciter = j.optJSONObject("studioReciter")?.let { StudioReciter.fromJson(it) },
                includeBasmalah = j.optBoolean("includeBasmalah", true),
                translationResourceId = if (j.isNull("translationResourceId")) null else j.getInt("translationResourceId"),
                translationEnabled = j.optBoolean("translationEnabled", false), translationMode = j.optString("translationMode", "ayah"),
                fontId = j.optString("fontId", "amiri"), fontSize = j.optDouble("fontSize", 30.0).toFloat(),
                verseNumberStyle = j.optString("verseNumberStyle", "auto"), wordLimitEnabled = j.optBoolean("wordLimitEnabled", true),
                maxWordsPerFrame = j.optInt("maxWordsPerFrame", 6), maxLines = j.optInt("maxLines", 0), autoFitText = j.optBoolean("autoFitText", true),
                splitAtSilence = j.optBoolean("splitAtSilence", false), previewResolution = j.optInt("previewResolution", 720),
                exportResolution = j.optInt("exportResolution", 720), exportFrameRate = j.optInt("exportFrameRate", 30),
                leadInMs = j.optLong("leadInMs", 0), tailOutMs = j.optLong("tailOutMs", 0), activeOverrides = active,
            ).also { require(it.valid()) }.effective()
        }.getOrDefault(StudioDefaults())
    }
}
