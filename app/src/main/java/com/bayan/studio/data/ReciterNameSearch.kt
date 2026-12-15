package com.bayan.studio.data

internal class ReciterQuery(text: String) {
    val normalized = publishedReciterNameKey(text)
    val terms = normalized.split(' ')
}

/** Search tolerates small spelling differences. Publisher identities and displayed names stay exact. */
internal class ReciterNameSearch(text: String) {
    private val normalized = publishedReciterNameKey(text)
    private val words = normalized.split(' ').distinct()

    fun matches(query: ReciterQuery): Boolean {
        val needle = query.normalized
        if (needle.isEmpty() || normalized.contains(needle)) return true
        return query.terms.all { term ->
            words.any { word -> word.startsWith(term) || closeSpelling(word, term) }
        }
    }

    private fun closeSpelling(word: String, term: String): Boolean {
        if (term.length !in 5..40 || word.take(2) != term.take(2)) return false
        val limit = if (term.length >= 7) 2 else 1
        if (kotlin.math.abs(word.length - term.length) > limit) return false
        var previous = IntArray(term.length + 1) { it }
        var next = IntArray(term.length + 1)
        for (i in word.indices) {
            next[0] = i + 1
            for (j in term.indices) {
                val substitution = previous[j] + if (word[i] == term[j]) 0 else 1
                next[j + 1] = minOf(next[j] + 1, previous[j + 1] + 1, substitution)
            }
            if (next.min() > limit) return false
            val swap = previous
            previous = next
            next = swap
        }
        return previous.last() <= limit
    }
}
