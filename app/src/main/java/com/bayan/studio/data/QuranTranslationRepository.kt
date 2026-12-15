package com.bayan.studio.data

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.IOException

data class QuranTranslationResource(val id: Int, val name: String, val language: String)

/** Translation text is fetched online, attached by verse_key, and retained in session memory only. */
class QuranTranslationRepository(context: Context) {
    private val api = QuranAudioRepository(context)

    suspend fun resources(): List<QuranTranslationResource> =
        parseTranslationResources(api.requestJson("/resources/translations?language=ar"))

    suspend fun chapter(resourceId: Int, surahId: Int): Map<Int, String> {
        require(resourceId > 0 && surahId in 1..114)
        val source = api.requestJson("/quran/translations/$resourceId?chapter_number=$surahId&fields=verse_key")
        return withContext(Dispatchers.Default) { parseChapterTranslations(source, resourceId, surahId) }
    }

    /** Official word meanings, attached to source positions; never slices a published ayah translation. */
    suspend fun fetchWordTranslations(surahId: Int): Map<Int, Map<Int, String>> {
        require(surahId in 1..114)
        // This exact source response is also retained by an explicitly downloaded timing package.
        val response = api.requestJson("/verses/by_chapter/$surahId?words=true&word_fields=text_uthmani&per_page=300")
        return withContext(Dispatchers.Default) { parseWordTranslations(response, surahId) }
    }
}

internal fun parseWordTranslations(source: JSONObject, surahId: Int): Map<Int, Map<Int, String>> {
    val verses=source.getJSONArray("verses")
    val count=QuranStructure.ayahCount(surahId)
    require(count>0 && verses.length()==count) { "معاني كلمات السورة غير مكتملة في المصدر." }
    val result=linkedMapOf<Int,Map<Int,String>>()
    for(index in 0 until verses.length()) {
        val verse=verses.getJSONObject(index)
        val number=verse.strictTranslationInt("verse_number")
        check(number==index+1 && verse.getString("verse_key")=="$surahId:$number") { "عنوان معاني الكلمات لا يطابق الآية." }
        val array=verse.getJSONArray("words");val words=linkedMapOf<Int,String>()
        for(position in 0 until array.length()) {
            val word=array.getJSONObject(position)
            if(word.optString("char_type_name")!="word")continue
            val wordIndex=word.strictTranslationInt("position")
            val meaning=word.optJSONObject("translation") ?: error("لم يوفّر المصدر معنى الكلمة $surahId:$number:$wordIndex.")
            check(meaning.getString("language_name").equals("english",ignoreCase=true)) { "لغة معاني الكلمات غير متوافقة مع المصدر المختار." }
            val text=translationPlainText(meaning.getString("text"))
            check(wordIndex==words.size+1 && text.isNotBlank()) { "معاني الكلمات ناقصة أو مكررة للآية $surahId:$number." }
            words[wordIndex]=text
        }
        check(words.isNotEmpty()) { "لم يوفّر المصدر معاني كلمات الآية $surahId:$number." }
        result[number]=words
    }
    return result
}

/** Metadata is always copied from the matching source ayah; absent data remains zero/unshown. */
fun annotations(repo: QuranRepository, surahId: Int, translations: Map<Int, String> = emptyMap()): Map<Int, VerseAnnotation> {
    require(translations.keys.all { it in 1..QuranStructure.ayahCount(surahId) }) {
        "عناوين الترجمة لا تطابق السورة المختارة."
    }
    return repo.verses(surahId).associate { verse ->
        verse.number to VerseAnnotation(verse.page, verse.juz, verse.hizb, verse.rub, verse.ruku, verse.manzil,
            translations[verse.number].orEmpty())
    }
}

internal fun parseTranslationResources(source: JSONObject): List<QuranTranslationResource> {
    val resources = source.getJSONArray("translations")
    check(resources.length() > 0) { "لم يرسل Quran.com موارد ترجمة متاحة." }
    val result = (0 until resources.length()).map { index ->
        val resource = resources.getJSONObject(index)
        val id = resource.strictTranslationInt("id")
        val translated = resource.optJSONObject("translated_name")?.optString("name").orEmpty()
        val name = translated.ifBlank { resource.getString("name") }
        val language = resource.getString("language_name")
        check(id > 0 && name.isNotBlank() && language.isNotBlank()) { "وصل مورد ترجمة غير مكتمل من Quran.com." }
        QuranTranslationResource(id, name, language)
    }
    check(result.map { it.id }.distinct().size == result.size) { "وصلت معرّفات ترجمة مكررة من Quran.com." }
    return result
}

internal fun parseChapterTranslations(source: JSONObject, resourceId: Int, surahId: Int): Map<Int, String> {
    val array = source.optJSONArray("translations") ?: throw IOException("لم يُرجع Quran.com ترجمة لهذه السورة.")
    val count = QuranStructure.ayahCount(surahId)
    require(count > 0 && resourceId > 0)
    val result = linkedMapOf<Int, String>()
    for (index in 0 until array.length()) {
        val translation = array.getJSONObject(index)
        val key = translation.optString("verse_key")
        val match = Regex("^([1-9][0-9]*):([1-9][0-9]*)$").matchEntire(key)
            ?: throw IOException("وصلت ترجمة بلا عنوان آية موثوق. لن يُخمّن التطبيق ارتباطها بالآيات.")
        val chapter = match.groupValues[1].toIntOrNull()
        val verse = match.groupValues[2].toIntOrNull()
        check(chapter == surahId && verse != null && verse in 1..count) { "عنوان الترجمة $key لا يطابق السورة المختارة." }
        check(translation.strictTranslationInt("resource_id") == resourceId) { "مصدر الترجمة لا يطابق المورد المختار." }
        check(!result.containsKey(verse)) { "وصلت ترجمة مكررة للآية $key." }
        val plain = translationPlainText(translation.getString("text"))
        check(plain.isNotBlank()) { "نص الترجمة للآية $key فارغ." }
        result[verse] = plain
    }
    check(result.keys == (1..count).toSet()) { "ترجمة السورة غير مكتملة في المصدر. أعد المحاولة أو اختر موردًا آخر." }
    return result.toSortedMap()
}

/** Removes inline footnote callouts, not parenthetical translation content or ordinary superscripts. */
internal fun translationPlainText(html: String): String {
    val withoutFootnotes = html.replace(Regex(
        """<sup\b(?=[^>]*(?:foot_note|data-footnote|footnote))[^>]*>.*?</sup\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
        .replace(Regex("""<(?:script|style)\b[^>]*>.*?</(?:script|style)\s*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
    val text = withoutFootnotes.replace(Regex("(?i)<br\\s*/?>|</(?:p|div|li)\\s*>"), "\n")
        .replace(Regex("<[^>]*>"), "")
    return Regex("&(#(?:[xX][0-9a-fA-F]+|[0-9]+)|[a-zA-Z][a-zA-Z0-9]+);").replace(text) { match ->
        val entity = match.groupValues[1]
        if (entity.startsWith('#')) {
            val point = if (entity.startsWith("#x", true)) entity.drop(2).toIntOrNull(16) else entity.drop(1).toIntOrNull()
            if (point != null && Character.isValidCodePoint(point) && point !in 0xD800..0xDFFF)
                String(Character.toChars(point)) else match.value
        } else htmlEntities[entity] ?: match.value
    }.replace('\u00a0', ' ').replace(Regex("[\\t\\x0B\\f\\r ]+"), " ")
        .replace(Regex(" *\n *"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()
}

private val htmlEntities: Map<String, String> = buildMap {
    putAll(mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’",
        "ldquo" to "“", "rdquo" to "”", "bull" to "•", "trade" to "™", "euro" to "€",
        "lrm" to "\u200e", "rlm" to "\u200f", "zwnj" to "\u200c", "zwj" to "\u200d",
        "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009"))
    val latin = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
    latin.split(' ').forEachIndexed { index, name -> put(name, (0xA0 + index).toChar().toString()) }
}

private fun JSONObject.strictTranslationInt(field: String): Int {
    val number = get(field) as? Number ?: error("حقل ترجمة عددي غير صالح: $field")
    check(number.toDouble().isFinite() && number.toDouble() == number.toInt().toDouble()) { "حقل ترجمة عددي غير صالح: $field" }
    return number.toInt()
}
