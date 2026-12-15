package com.bayan.studio.data

import org.json.JSONArray
import org.json.JSONObject

/** Version 4 adds appearance/background/translation settings; source content stays in memory. */
object StudioProjectCodec {
    const val VERSION = 5
    const val MAX_PROJECT_BYTES = 4 * 1024 * 1024
    private const val MAX_LIBRARY_BYTES = 64 * 1024 * 1024

    fun encode(project: StudioProject): String {
        require(QuranStructure.isValid(project)) { "Invalid studio project" }
        // A shared file carries the edition reference. QUA timing is fetched again from its publisher.
        val portable = if (project.usesQuaTiming) project.copy(
            frames = emptyList(),
            sourceLayoutFrames = emptyList(),
            sourceAudioPages = emptyList(),
            sourceAudioManifestKey = null,
            sourceAudioComplete = false,
            timingAudioUri = null,
            timingOffsetMs = 0,
            timingSource = "manual",
            measuredSilenceGaps = emptyList(),
            measuredSilenceAnalyzed = false,
            usesQuaTiming = false,
        ) else project
        val encoded = JSONObject().put("format", "bayan-android-project").put("version", VERSION)
            .put("project", toJson(portable)).toString(2)
        require(encoded.toByteArray(Charsets.UTF_8).size <= MAX_PROJECT_BYTES) { "Project exceeds 4 MB" }
        return encoded
    }

    fun decode(json: String): StudioProject? = runCatching {
        requireWithinLimit(json, MAX_PROJECT_BYTES)
        val envelope = JSONObject(json)
        require(envelope.getString("format") == "bayan-android-project")
        require(envelope.requiredInt("version") in 1..VERSION)
        fromJson(envelope.getJSONObject("project"))
    }.getOrNull()

    internal fun encodeList(projects: List<StudioProject>): String {
        require(projects.all(QuranStructure::isValid)) { "Invalid studio project" }
        val records = projects.map { toJson(it).also { record -> requireWithinLimit(record.toString(), MAX_PROJECT_BYTES) } }
        return JSONArray().apply { records.forEach { put(it) } }.toString().also {
            requireWithinLimit(it, MAX_LIBRARY_BYTES)
        }
    }

    internal fun decodeList(json: String): List<StudioProject> = runCatching {
        requireWithinLimit(json, MAX_LIBRARY_BYTES)
        val array = JSONArray(json)
        (0 until array.length()).mapNotNull { index ->
            runCatching {
                val record = array.getJSONObject(index)
                requireWithinLimit(record.toString(), MAX_PROJECT_BYTES)
                fromJson(record)
            }.getOrNull()
        }.distinctBy { it.id }.sortedByDescending { it.updatedAt }
    }.getOrDefault(emptyList())

    private fun toJson(project: StudioProject): JSONObject = JSONObject().apply {
        put("id", project.id)
        put("title", project.title)
        put("surahId", project.surahId)
        put("startAyah", project.startAyah)
        put("endAyah", project.endAyah)
        put("secondsPerVerse", project.secondsPerVerse)
        put("portrait", project.portrait)
        put("background", project.background)
        put("textColor", project.textColor)
        put("fontSize", project.fontSize.toDouble())
        put("reciterId", project.reciterId)
        project.studioReciter?.let { put("studioReciter", it.toJson()) }
        put("audioUri", project.audioUri ?: JSONObject.NULL)
        put("includeRecitation", project.includeRecitation)
        put("backgroundImageUri", project.backgroundImageUri ?: JSONObject.NULL)
        put("updatedAt", project.updatedAt)
        put("fontId", project.fontId)
        put("backgroundVideoUri", project.backgroundVideoUri ?: JSONObject.NULL)
        put("mergeVerses", project.mergeVerses)
        put("maxWordsPerFrame", project.maxWordsPerFrame)
        put("timingOffsetMs", project.timingOffsetMs)
        put("timingSource", project.timingSource)
        if (project.usesQuaTiming) put("usesQuaTiming", true)
        if (project.requireWordTiming) put("requireWordTiming", true)
        put("textX", project.textX.toDouble())
        put("textY", project.textY.toDouble())
        put("textScale", project.textScale.toDouble())
        put("includeBasmalah", project.includeBasmalah)
        put("wordLimitEnabled", project.wordLimitEnabled)
        put("textEffects", AppearanceCodec.effects(project.textEffects))
        put("verseEffects", JSONObject().apply { project.verseEffects.forEach { (ayah, effect) -> put(ayah.toString(), AppearanceCodec.effects(effect)) } })
        put("backgroundSettings", AppearanceCodec.background(project.backgroundSettings))
        put("translationEnabled", project.translationEnabled)
        put("translationResourceId", project.translationResourceId ?: JSONObject.NULL)
        put("translationFontSize", project.translationFontSize.toDouble())
        put("translationColor", project.translationColor)
        put("metadataDisplay", AppearanceCodec.metadata(project.metadataDisplay))
        put("maxLines",project.maxLines);put("autoFitText",project.autoFitText);put("verseNumberStyle",project.verseNumberStyle)
        put("translationMode",project.translationMode);put("splitAtSilence",project.splitAtSilence);put("silenceGapMs",project.silenceGapMs)
        put("previewResolution",project.previewResolution);put("exportResolution",project.exportResolution);put("exportFrameRate",project.exportFrameRate)
        put("sourceMode",project.sourceMode.key);put("sourceAudioManifestKey",project.sourceAudioManifestKey ?: JSONObject.NULL);put("sourceAudioComplete",project.sourceAudioComplete)
        put("sourceAudioPages",JSONArray().apply { project.sourceAudioPages.forEach { put(JSONObject().put("key",it.key)
            .put("startMs",it.startMs).put("durationMs",it.durationMs).put("preludeEnd",it.preludeEndMs)
            .put("istiadhaStart",it.istiadhaStartMs).put("istiadhaEnd",it.istiadhaEndMs)) } })
        put("layerOrder",JSONArray(project.layerOrder));put("textLayerVisible",project.textLayerVisible);put("textLayerLocked",project.textLayerLocked);put("backgroundNeedsRelink",project.backgroundNeedsRelink)
        put("leadInMs",project.leadInMs);put("tailOutMs",project.tailOutMs)
        put("measuredSilenceAnalyzed",project.measuredSilenceAnalyzed)
        put("measuredSilenceGaps",JSONArray().apply { project.measuredSilenceGaps.forEach { gap ->
            put(JSONObject().put("beforeWordIndex",gap.beforeWordIndex).put("startMs",gap.startMs).put("endMs",gap.endMs))
        } })
        put("verseStyles",JSONObject().apply { project.verseStyles.forEach { (ayah,style) -> put(ayah.toString(),AppearanceCodec.style(style)) } })
        put("mediaLayers", JSONArray().apply { project.mediaLayers.forEach { media ->
            put(JSONObject().put("id", media.id).put("uri", media.uri).put("kind", media.kind)
                .put("name", media.name).put("startMs", media.startMs).put("endMs", media.endMs)
                .put("x", media.x.toDouble()).put("y", media.y.toDouble())
                .put("scale", media.scale.toDouble()).put("opacity", media.opacity.toDouble()).put("visible",media.visible).put("locked",media.locked).put("needsRelink",media.needsRelink).put("endAtProjectEnd",media.endAtProjectEnd))
        } })
        put("frames", JSONArray().apply { project.frames.forEach { frame ->
            put(JSONObject().put("id", frame.id).put("startMs", frame.startMs).put("endMs", frame.endMs)
                .put("words", JSONArray().apply { frame.words.forEach { word ->
                    put(JSONObject().put("surahId", word.surahId).put("ayahNumber", word.ayahNumber)
                        .put("wordIndex", word.wordIndex).put("startMs", word.startMs)
                        .put("endMs", word.endMs).put("isVerseEnd", word.isVerseEnd))
                } }))
        } })
        put("sourceLayoutFrames", JSONArray().apply { project.sourceLayoutFrames.forEach { frame ->
            put(JSONObject().put("id", frame.id).put("startMs", frame.startMs).put("endMs", frame.endMs)
                .put("words", JSONArray().apply { frame.words.forEach { word ->
                    put(JSONObject().put("surahId", word.surahId).put("ayahNumber", word.ayahNumber)
                        .put("wordIndex", word.wordIndex).put("startMs", word.startMs)
                        .put("endMs", word.endMs).put("isVerseEnd", word.isVerseEnd))
                } }))
        } })
    }

    private fun fromJson(json: JSONObject): StudioProject {
        val mediaJson = json.arrayOrEmpty("mediaLayers")
        val framesJson = json.arrayOrEmpty("frames")
        val measuredJson=json.arrayOrEmpty("measuredSilenceGaps")
        val sourcePagesJson=json.arrayOrEmpty("sourceAudioPages")
        require(sourcePagesJson.length()<=1000)
        require(measuredJson.length()<=QuranStructure.MAX_WORDS)
        require(mediaJson.length() <= QuranStructure.MAX_MEDIA && framesJson.length() <= QuranStructure.MAX_FRAMES)
        var totalWords = 0
        val frames = (0 until framesJson.length()).map { index ->
            val frame = framesJson.getJSONObject(index)
            val words = frame.getJSONArray("words")
            require(words.length() in 1..1000)
            totalWords += words.length()
            require(totalWords <= QuranStructure.MAX_WORDS)
            StudioFrame(
                id = frame.requiredString("id"),
                startMs = frame.requiredLong("startMs"), endMs = frame.requiredLong("endMs"),
                words = (0 until words.length()).map { wordIndex ->
                    val word = words.getJSONObject(wordIndex)
                    TimedWord(
                        surahId = word.requiredInt("surahId"), ayahNumber = word.requiredInt("ayahNumber"),
                        wordIndex = word.requiredInt("wordIndex"), text = "",
                        startMs = word.requiredLong("startMs"), endMs = word.requiredLong("endMs"),
                        isVerseEnd = word.booleanOr("isVerseEnd", false),
                    )
                },
            )
        }
        val project = StudioProject(
            id = json.requiredString("id"), title = json.requiredString("title"),
            surahId = json.requiredInt("surahId"), startAyah = json.requiredInt("startAyah"),
            endAyah = json.requiredInt("endAyah"),
            secondsPerVerse = json.intOr("secondsPerVerse", 5), portrait = json.booleanOr("portrait", true),
            background = json.longOr("background", 0xFF000000), textColor = json.longOr("textColor", 0xFFF8F3E8),
            fontSize = json.floatOr("fontSize", 30f), reciterId = json.intOr("reciterId", 7),
            studioReciter = json.optJSONObject("studioReciter")?.let { StudioReciter.fromJson(it) },
            audioUri = json.nullableString("audioUri"), includeRecitation = json.booleanOr("includeRecitation", true),
            backgroundImageUri = json.nullableString("backgroundImageUri"), updatedAt = json.longOr("updatedAt", 0),
            fontId = json.stringOr("fontId", QuranFonts.DEFAULT_ID), backgroundVideoUri = json.nullableString("backgroundVideoUri"),
            mediaLayers = (0 until mediaJson.length()).map { index ->
                val media = mediaJson.getJSONObject(index)
                StudioMedia(
                    id = media.requiredString("id"), uri = media.requiredString("uri"),
                    kind = media.requiredString("kind"), name = media.requiredString("name"),
                    startMs = media.requiredLong("startMs"), endMs = media.requiredLong("endMs"),
                    x = media.floatOr("x", 0f), y = media.floatOr("y", 0f),
                    scale = media.floatOr("scale", 1f), opacity = media.floatOr("opacity", 1f),
                    visible=media.booleanOr("visible",true),locked=media.booleanOr("locked",false),needsRelink=media.booleanOr("needsRelink",false),endAtProjectEnd=media.booleanOr("endAtProjectEnd",false),
                )
            },
            frames = frames, mergeVerses = json.booleanOr("mergeVerses", false),
            maxWordsPerFrame = json.intOr("maxWordsPerFrame", 6), timingAudioUri = null,
            timingOffsetMs = json.longOr("timingOffsetMs", 0), timingSource = json.stringOr("timingSource", "manual"),
            usesQuaTiming = json.booleanOr("usesQuaTiming", false),
            requireWordTiming = json.booleanOr("requireWordTiming", false),
            textX = json.floatOr("textX", 0f), textY = json.floatOr("textY", 0f), textScale = json.floatOr("textScale", 1f),
            includeBasmalah = json.booleanOr("includeBasmalah", true),
            wordLimitEnabled = json.booleanOr("wordLimitEnabled", true),
            textEffects = AppearanceCodec.effects(json.optJSONObject("textEffects") ?: JSONObject()),
            verseEffects = (json.optJSONObject("verseEffects") ?: JSONObject()).let { values -> values.keys().asSequence().associate { key -> key.toInt() to AppearanceCodec.effects(values.getJSONObject(key)) } },
            backgroundSettings = AppearanceCodec.background(json.optJSONObject("backgroundSettings") ?: JSONObject()),
            translationEnabled = json.booleanOr("translationEnabled", false),
            translationResourceId = if (json.isNull("translationResourceId")) null else json.requiredInt("translationResourceId"),
            translationFontSize = json.floatOr("translationFontSize", 18f),
            translationColor = json.longOr("translationColor", 0xFFE6E9E3),
            metadataDisplay = AppearanceCodec.metadata(json.optJSONObject("metadataDisplay") ?: JSONObject()),
            maxLines=json.intOr("maxLines",0),autoFitText=json.booleanOr("autoFitText",true),verseNumberStyle=json.stringOr("verseNumberStyle","auto"),
            translationMode=json.stringOr("translationMode","ayah"),splitAtSilence=json.booleanOr("splitAtSilence",false),silenceGapMs=json.longOr("silenceGapMs",400),
            previewResolution=json.intOr("previewResolution",720),exportResolution=json.intOr("exportResolution",720),leadInMs=json.longOr("leadInMs",0),tailOutMs=json.longOr("tailOutMs",0),
            verseStyles=(json.optJSONObject("verseStyles") ?: JSONObject()).let { styles -> styles.keys().asSequence().associate { it.toInt() to AppearanceCodec.style(styles.getJSONObject(it)) } },
            exportFrameRate=json.intOr("exportFrameRate",30),
            sourceMode=ProjectSourceMode.fromKey(json.stringOr("sourceMode","quran-com")),
            sourceAudioManifestKey=json.nullableString("sourceAudioManifestKey"),sourceAudioComplete=json.booleanOr("sourceAudioComplete",true),
            sourceAudioPages=(0 until sourcePagesJson.length()).map { sourcePagesJson.getJSONObject(it).let { page ->
                SourceAudioPage(page.requiredString("key"),"",page.requiredLong("startMs"),page.requiredLong("durationMs"),
                    page.longOr("preludeEnd",0),page.longOr("istiadhaStart",0),page.longOr("istiadhaEnd",0)) } },
            layerOrder=json.arrayOrEmpty("layerOrder").let { order -> (0 until order.length()).map { order.getString(it) } },
            textLayerVisible=json.booleanOr("textLayerVisible",true),backgroundNeedsRelink=json.booleanOr("backgroundNeedsRelink",false),
            textLayerLocked=json.booleanOr("textLayerLocked",false),
            measuredSilenceAnalyzed=json.booleanOr("measuredSilenceAnalyzed",false),
            measuredSilenceGaps=(0 until measuredJson.length()).map { index -> measuredJson.getJSONObject(index).let {
                SourceSilenceGap(it.requiredInt("beforeWordIndex"),it.requiredLong("startMs"),it.requiredLong("endMs"))
            } },
        )
        require(QuranStructure.isValid(project)) { "Invalid studio project" }
        val layout=json.arrayOrEmpty("sourceLayoutFrames")
        if(layout.length()==0)return project
        require(layout.length()<=QuranStructure.MAX_FRAMES)
        val seed=json.cloneWithoutLayout(layout)
        val seeded=project.copy(sourceLayoutFrames=fromJson(seed).frames)
        require(QuranStructure.isValid(seeded))
        return seeded
    }
    private fun JSONObject.cloneWithoutLayout(frames:JSONArray):JSONObject=JSONObject(toString()).apply { remove("sourceLayoutFrames");put("frames",frames);remove("sourceAudioPages");remove("measuredSilenceGaps") }

    private fun requireWithinLimit(text: String, maxBytes: Int) {
        require(text.length <= maxBytes && text.toByteArray(Charsets.UTF_8).size <= maxBytes) { "Project is too large" }
    }
    private fun JSONObject.requiredString(key: String): String = (get(key) as? String)
        ?: throw IllegalArgumentException("Expected text: $key")
    private fun JSONObject.stringOr(key: String, default: String): String = if (has(key)) requiredString(key) else default
    private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else requiredString(key)
    private fun JSONObject.requiredLong(key: String): Long {
        val value = get(key)
        require(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toLong().toDouble()) { "Expected integer: $key" }
        return value.toLong()
    }
    private fun JSONObject.requiredInt(key: String): Int = requiredLong(key).also {
        require(it in Int.MIN_VALUE..Int.MAX_VALUE) { "Integer out of range: $key" }
    }.toInt()
    private fun JSONObject.longOr(key: String, default: Long): Long = if (has(key)) requiredLong(key) else default
    private fun JSONObject.intOr(key: String, default: Int): Int = if (has(key)) requiredInt(key) else default
    private fun JSONObject.floatOr(key: String, default: Float): Float {
        if (!has(key)) return default
        val value = get(key)
        require(value is Number && value.toDouble().isFinite() && value.toFloat().isFinite()) { "Expected finite number: $key" }
        return value.toFloat()
    }
    private fun JSONObject.booleanOr(key: String, default: Boolean): Boolean =
        if (has(key)) (get(key) as? Boolean) ?: throw IllegalArgumentException("Expected boolean: $key") else default
    private fun JSONObject.arrayOrEmpty(key: String): JSONArray = if (has(key)) getJSONArray(key) else JSONArray()
}
