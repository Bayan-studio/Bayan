package com.bayan.studio.data

import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

data class ReciterPresentation(val id: Int, val name: String, val detail: String?, val available: Boolean, val searchText: String,
    val unavailableReason: String? = null, val publishedNames: Set<String> = emptySet()) {
    internal val nameIndex by lazy { ReciterNameSearch(searchText) }
}

internal val reciterArabicLetters = Regex("[ء-ي]")
private val nameMarks = Regex("[\\p{M}ـ]")
private val namePrefix = Regex("^(?:الشيخ|القارئ|sheikh|shaykh)\\s+")
private val nameSeparators = Regex("[^\\p{L}\\p{N}]+")
private val nameApostrophes = Regex("['’\u0060ʼ]")
private val compoundAbd = Regex("(?<!\\p{L})عبد\\s+(?=ال)")

/** Compare complete publisher names across scripts' orthographic variants without guessing a transliteration. */
internal fun publishedReciterNameKey(name: String): String {
    val plainName = name.trim().lowercase(Locale.ROOT).replace(namePrefix, "")
    val normalized = Normalizer.normalize(plainName, Normalizer.Form.NFKD)
        .replace(nameMarks, "").replace('ٱ', 'ا').replace('ى', 'ي')
    return normalized.replace(nameApostrophes, "")
        .replace(nameSeparators, " ").trim().replace(compoundAbd, "عبد")
}

private val sourceStatusSuffix = Regex("(?i)(?:\\s*[-–—·|]\\s*|\\s*\\()(?:beta|experimental|تجريبي)\\)?\\s*$")
internal fun isSourceExperimentalReciter(name: String): Boolean = sourceStatusSuffix.containsMatchIn(name)
internal fun publishedExperimentalStatus(record: JSONObject): Boolean {
    // A source's explicit false overrides an obsolete suffix in one of its translations.
    for (key in listOf("is_experimental", "isExperimental", "experimental", "is_beta", "isBeta", "beta")) {
        (record.opt(key) as? Boolean)?.let { return it }
    }
    val statusNames = setOf("beta", "experimental", "تجريبي")
    if (record.optString("status").trim().lowercase() in statusNames) return true
    record.optJSONArray("tags")?.let { tags ->
        for (index in 0 until tags.length()) {
            val value = tags.opt(index)
            val names = if (value is JSONObject) listOf(value.optString("slug"), value.optString("name")) else listOf(value.toString())
            if (names.any { it.trim().lowercase() in statusNames }) return true
        }
    }
    return listOfNotNull(record.optString("name"), record.optJSONObject("translatedName")?.optString("name"),
        record.optJSONObject("translated_name")?.optString("name")).any(::isSourceExperimentalReciter)
}
private fun withoutSourceStatus(name: String): String = sourceStatusSuffix.replace(name, "").trim()

private const val recordingVariant = "murattal|mujawwad|muallim|kids repeat|with kids|streaming|بث مباشر|ترديد الأطفال|مرتل|مجود|معلّم|معلم"
private val recordingSuffix = Regex(
    """(?:\s*[\[(]\s*($recordingVariant)\s*[\])]|\s*[-–—·|]\s*($recordingVariant)|\s+(streaming|with kids|kids repeat))$""",
    RegexOption.IGNORE_CASE,
)
internal fun quranReciterBaseName(name: String): String {
    val source = withoutSourceStatus(name)
    return withoutSourceStatus(recordingSuffix.replace(source, "")).ifBlank { source }
}

private fun presentationStyle(value: String): String = when (value.trim().lowercase()) {
    "murattal", "muratal", "مرتل" -> "مرتل"
    "mujawwad", "mujawad", "مجود" -> "مجود"
    "muallim", "معلّم", "معلم" -> "معلّم"
    "kids repeat", "with kids", "kids", "ترديد الأطفال" -> "ترديد الأطفال"
    "streaming", "بث مباشر" -> "بث مباشر"
    "hafs", "hafs an asim", "حفص عن عاصم" -> "حفص عن عاصم"
    "warsh", "ورش عن نافع" -> "ورش عن نافع"
    "qalun", "قالون عن نافع" -> "قالون عن نافع"
    else -> value.trim()
}

fun QuranChapterReciter.presentation(): ReciterPresentation {
    val details = mutableListOf<String>()
    val sourceName = withoutSourceStatus(name)
    recordingSuffix.find(sourceName)?.let { suffix ->
        val label = presentationStyle(suffix.groupValues.drop(1).first(String::isNotEmpty))
        // The structured recording style is authoritative when translated names carry a stale suffix.
        if (label == "بث مباشر" && chapterAudioChapters?.isNotEmpty() == true) details += "تسجيل مستقل من المصدر"
        else if (style.isNullOrBlank() || label !in setOf("مرتل", "مجود", "معلّم")) details += label
    }
    val displayName = quranReciterBaseName(name)
    style?.takeIf { it.isNotBlank() }?.let { details += presentationStyle(it) }
    riwayah?.takeIf { it.isNotBlank() }?.let { details += presentationStyle(it) }
    if (sourceExperimental) details += "تجريبي — وسم من Quran.com"
    if (repeatsWords) details += "يُحفظ ترديد المصدر؛ تُعرض الآية كاملة عند غياب توقيت كلمات صالح"
    val secondary = details.distinctBy(::publishedReciterNameKey).joinToString(" · ").ifBlank { null }
    val search = (listOfNotNull(name, displayName, style, riwayah, secondary) + publishedNames).distinct().joinToString(" ")
    return ReciterPresentation(id, displayName, secondary, true, search, publishedNames = publishedNames)
}

/** Different source IDs can carry identical labels but point to different recordings. */
fun chapterReciterPresentations(reciters: List<QuranChapterReciter>): List<ReciterPresentation> =
    reciters.distinctBy { it.id }.map { it.presentation() }
