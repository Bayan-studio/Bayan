package com.bayan.studio.data

import org.json.JSONObject

/** Validated Quran.com responses kept in process memory only. No fallback or bundled Quran text. */
internal class QuranDataset private constructor(
    val surahs: List<Surah>,
    private val versesBySurah: Map<Int, List<Verse>>,
) {
    fun verses(surahId: Int): List<Verse> = versesBySurah[surahId]
        ?: throw IllegalArgumentException("Unknown surah: $surahId")

    fun verse(surahId: Int, number: Int): Verse = verses(surahId).getOrNull(number - 1)
        ?: throw IllegalArgumentException("Unknown verse: $surahId:$number")

    companion object {
        fun chapters(response: JSONObject): List<Surah> {
            val chapters = response.getJSONArray("chapters")
            check(chapters.length() == 114) { "وصل فهرس غير مكتمل من Quran.com." }
            return (0 until chapters.length()).map { index ->
                val chapter = chapters.getJSONObject(index)
                val id = chapter.strictInt("id")
                val ayahs = chapter.strictInt("verses_count")
                check(id == index + 1 && ayahs == QuranStructure.ayahCount(id)) {
                    "وصل ترتيب أو عدد آيات غير صحيح من Quran.com."
                }
                val name = chapter.getString("name_arabic")
                val translated = chapter.optJSONObject("translated_name")
                val english = if (translated?.optString("language_name") == "english") translated.optString("name")
                    else chapter.getString("name_simple")
                val revelation = when (chapter.getString("revelation_place")) {
                    "makkah" -> "مكية"
                    "madinah" -> "مدنية"
                    else -> error("بيانات نزول السورة غير مكتملة في Quran.com.")
                }
                check(name.isNotBlank() && english.isNotBlank()) { "وصل اسم سورة فارغ من Quran.com." }
                Surah(id, name, english, ayahs, revelation)
            }.also { check(it.sumOf(Surah::ayahCount) == 6236) }
        }

        fun chapterVerses(surah: Surah, response: JSONObject): List<Verse> {
            val array = response.getJSONArray("verses")
            val pagination = response.getJSONObject("pagination")
            check(array.length() == surah.ayahCount && pagination.strictInt("total_records") == surah.ayahCount &&
                pagination.strictInt("current_page") == 1 && pagination.strictInt("total_pages") == 1 &&
                pagination.isNull("next_page")) { "وصلت آيات غير مكتملة للسورة ${surah.id} من Quran.com." }
            return (0 until array.length()).map { index ->
                val verse = array.getJSONObject(index)
                val number = verse.strictInt("verse_number")
                check(number == index + 1 && verse.getString("verse_key") == "${surah.id}:$number") {
                    "عنوان الآية غير مطابق لمصدر Quran.com."
                }
                val text = verse.getString("text_uthmani")
                val page = verse.strictInt("page_number")
                val juz = verse.strictInt("juz_number")
                fun optionalMetadata(field: String, maximum: Int): Int =
                    if (!verse.has(field) || verse.isNull(field)) 0 else verse.strictInt(field).also {
                        check(it in 1..maximum) { "بيانات $field غير صالحة في Quran.com." }
                    }
                val hizb = optionalMetadata("hizb_number", 60)
                val rub = optionalMetadata("rub_el_hizb_number", 240)
                val ruku = optionalMetadata("ruku_number", 1000)
                val manzil = optionalMetadata("manzil_number", 7)
                check(text.isNotBlank() && '<' !in text && '>' !in text && page in 1..604 && juz in 1..30) {
                    "نص الآية أو بيانات الصفحة والجزء غير مكتملة في Quran.com."
                }
                // Preserve the exact API string, including every diacritic and pause sign.
                Verse(surah.id, number, text, page, juz, hizb, rub, ruku, manzil)
            }.also { verses ->
                check(verses.zipWithNext().all { (first, next) ->
                    next.page >= first.page && next.juz >= first.juz
                }) { "ترتيب صفحات السورة غير صحيح في Quran.com." }
            }
        }

        fun complete(surahs: List<Surah>, versesBySurah: Map<Int, List<Verse>>): QuranDataset {
            check(surahs.map(Surah::id) == (1..114).toList() && versesBySurah.keys == (1..114).toSet()) {
                "لم يكتمل تحميل سور المصحف من Quran.com."
            }
            val verses = surahs.flatMap { surah ->
                val entries = versesBySurah.getValue(surah.id)
                check(entries.size == surah.ayahCount && entries.map(Verse::number) == (1..surah.ayahCount).toList())
                check(entries.all { it.surahId == surah.id && it.text.isNotBlank() && it.page in 1..604 && it.juz in 1..30 })
                entries
            }
            check(verses.size == 6236 && verses.map(Verse::page).toSet() == (1..604).toSet() &&
                verses.map(Verse::juz).toSet() == (1..30).toSet()) {
                "بيانات المصحف غير مكتملة: يجب أن تشمل ٦٢٣٦ آية و٦٠٤ صفحات و٣٠ جزءًا."
            }
            check(verses.zipWithNext().all { (first, next) ->
                next.page - first.page in 0..1 && next.juz - first.juz in 0..1
            }) { "ترتيب صفحات المصحف وأجزائه غير صحيح في Quran.com." }
            return QuranDataset(surahs, versesBySurah.mapValues { it.value.toList() })
        }

        private fun JSONObject.strictInt(name: String): Int {
            val value = get(name)
            check(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toInt().toDouble()) {
                "Invalid numeric Quran.com field: $name"
            }
            return value.toInt()
        }
    }
}
