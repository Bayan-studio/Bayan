package com.bayan.studio.ui.listening

import kotlin.random.Random

internal fun dailyListeningPeople(
    people: List<ListeningPerson>,
    day: Long,
    limit: Int,
    sourceId: String? = null,
): List<ListeningPerson> {
    if (people.isEmpty() || limit <= 0) return emptyList()
    val seed = sourceId.hashCode()
    val rotation = people.sortedBy { it.key }.shuffled(Random(seed))
    val first = Math.floorMod(day, rotation.size.toLong()).toInt()
    // The next day's first reader is absent today when there are more readers than slots.
    val next = (first + 1) % rotation.size
    val rest = rotation.filterIndexed { index, _ -> index != first && (people.size <= limit || index != next) }
    return listOf(rotation[first]) + rest.shuffled(Random(day xor seed.toLong())).take(limit - 1)
}

internal fun randomListeningAyahs(
    available: Set<Int>,
    chapterLength: Int,
    random: Random,
): ListeningAyahRange? {
    val first = available.filter { it in 1..chapterLength }.randomOrNull(random) ?: return null
    val maxLast = minOf(chapterLength, first + 5, if (first == 1) chapterLength - 1 else chapterLength)
    val possibleEnds = generateSequence(first) { next ->
        (next + 1).takeIf { it <= maxLast && it in available }
    }.toList()
    return ListeningAyahRange(first, possibleEnds.random(random))
}
