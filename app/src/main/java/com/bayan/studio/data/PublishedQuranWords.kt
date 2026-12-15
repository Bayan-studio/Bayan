package com.bayan.studio.data

import org.json.JSONObject

/** Four compound word positions in Quran.com's Hafs word index contain an ordinary space. */
internal fun quranPublisherTokens(chapter: Int, ayah: Int, reference: String): List<String> =
    quranPublisherTokens(chapter, ayah, quranWordTokens(reference))

internal fun quranPublisherTokens(chapter: Int, ayah: Int, words: List<String>): List<String> {
    val index = when {
        chapter == 2 && ayah == 181 -> 2
        chapter == 8 && ayah == 6 -> 3
        chapter == 13 && ayah == 37 -> 7
        chapter == 37 && ayah == 130 -> 2
        else -> return words
    }
    val pair = if (chapter == 37) "إِلْ يَاسِينَ" else "بَعْدَ مَا"
    if (words.getOrNull(index) + " " + words.getOrNull(index + 1) != pair) return words
    return words.take(index) + pair + words.drop(index + 2)
}

/** Add a publisher's combining marks only to the identical base character, retaining every original mark in order. */
private fun withPublishedMarks(reference: String, published: String): String {
    if (reference == published) return reference
    fun isMark(c: Char): Boolean = Character.getType(c) == Character.NON_SPACING_MARK.toInt() ||
        Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt()
    if (reference.filterNot(::isMark) != published.filterNot(::isMark)) return reference
    var originalIndex = 0
    var sourceIndex = 0
    return buildString {
        while (originalIndex < reference.length || sourceIndex < published.length) {
            val originalStart = originalIndex
            val sourceStart = sourceIndex
            while (originalIndex < reference.length && isMark(reference[originalIndex])) originalIndex++
            while (sourceIndex < published.length && isMark(published[sourceIndex])) sourceIndex++
            val original = reference.substring(originalStart, originalIndex)
            append(original)
            val extra = published.substring(sourceStart, sourceIndex).toMutableList()
            if (original.all { extra.remove(it) }) extra.forEach { append(it) }
            if (originalIndex < reference.length) {
                append(reference[originalIndex++])
                sourceIndex++
            }
        }
    }
}

internal fun publishedQuranWords(reference: String, published: List<String>): List<String>? {
    if (published.isEmpty()) return null
    val lexical = quranWordTokens(reference)
    val sizes = if (lexical.size == published.size) List(lexical.size) { 1 } else published.map { quranWordTokens(it).size }
    if (sizes.any { it == 0 } || sizes.sum() != lexical.size) return null
    var index = 0
    return published.mapIndexed { position, word ->
        val length = sizes[position]
        val original = lexical.subList(index, index + length).joinToString(" ")
        index += length
        if (length > 1 && normalizeQuranWord(original) != normalizeQuranWord(word)) return null
        withPublishedMarks(original, word)
    }
}

internal fun publishedWordForms(chapter: Int, response: JSONObject): Map<Int, List<String>> {
    val rows = response.getJSONArray("verses")
    return buildMap {
        for (index in 0 until rows.length()) {
            val verse = rows.getJSONObject(index)
            val ayah = verse.getInt("verse_number")
            if (verse.getString("verse_key") != "$chapter:$ayah" || ayah !in 1..QuranStructure.ayahCount(chapter)) continue
            val words = verse.getJSONArray("words")
            val spoken = (0 until words.length()).map { words.getJSONObject(it) }.filter { it.optString("char_type_name") == "word" }
            if (spoken.withIndex().all { (i, word) -> word.optInt("position") == i + 1 && !word.isNull("text_uthmani") }) {
                put(ayah, spoken.map { it.getString("text_uthmani") })
            }
        }
    }
}
