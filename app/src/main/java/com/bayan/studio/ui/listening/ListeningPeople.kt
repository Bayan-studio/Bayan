package com.bayan.studio.ui.listening

import com.bayan.studio.data.publishedReciterNameKey
import com.bayan.studio.data.reciterArabicLetters

internal data class ListeningPerson(
    val key: String,
    val name: String,
    val portraitUrl: String?,
    val readers: List<ListeningReader>,
)

/** Keeps older saved tracks and editions without their own photo linked to the same reader. */
internal data class ReciterPortrait(
    val sourceId: String,
    val editionId: String,
    val name: String,
    val personKey: String? = null,
    val url: String? = null,
)

internal fun ListeningTrack.reciterPortrait() = ReciterPortrait(
    id.sourceId, id.readerId, readerName, personKey, portraitUrl,
)

internal fun List<ListeningReader>.listeningPeople(): List<ListeningPerson> =
    groupBy { it.personKey }.map { (key, editions) ->
        ListeningPerson(key, editions.firstOrNull { reciterArabicLetters.containsMatchIn(it.name) }?.name
            ?: editions.first().name, editions.firstNotNullOfOrNull { it.portraitUrl }, editions)
    }

internal fun listeningPersonKey(name: String): String = publishedReciterNameKey(name)

internal data class PublishedPersonId(val publisher: String, val id: String)

private data class PublisherPerson(
    val scopedKey: String,
    val editions: List<ListeningReader>,
    val names: Set<String>,
    val arabic: String?,
    val primaryKey: String,
)

/** The source's person ID joins its own editions. Only a complete, unambiguous published name can join sources. */
internal fun List<ListeningReader>.withPublishedPeople(): List<ListeningReader> {
    val keys = mutableMapOf<String, String>()
    fun nameKey(name: String) = keys.getOrPut(name) { publishedReciterNameKey(name) }
    val people = filterNot { it.isArchive }.groupBy { reader ->
        reader.publisherPersonId?.let { "${it.publisher}:person:${it.id}" } ?: "${reader.sourceId}:edition:${reader.id}"
    }.map { (scopedKey, editions) ->
        val labels = editions.flatMap { listOf(it.name) + it.publishedNames }.distinct()
        val arabic = labels.firstOrNull(reciterArabicLetters::containsMatchIn)
        PublisherPerson(scopedKey, editions, labels.map(::nameKey).filter(String::isNotBlank).toSet(),
            arabic, nameKey(arabic ?: editions.first().name))
    }
    val claims = people.flatMap { person -> person.names.map { it to person } }.groupBy({ it.first }, { it.second })
    val homonyms = claims.filterValues { owners ->
        owners.mapNotNull { it.editions.first().publisherPersonId }
            .groupBy { it.publisher }.any { (_, ids) -> ids.size > 1 }
    }.keys
    fun primaryId(person: PublisherPerson) = if (person.primaryKey.isBlank() || person.primaryKey in homonyms)
        person.scopedKey else person.primaryKey
    val arabicByName = claims.mapValues { (_, owners) ->
        owners.filter { it.arabic != null }.distinctBy(::primaryId)
    }
    val resolved = mutableMapOf<String, ListeningReader>()
    for (person in people) {
        val matches = person.names.filterNot { it in homonyms }.flatMap { arabicByName[it].orEmpty() }.distinctBy(::primaryId)
        val translation = matches.singleOrNull()?.takeIf { person.primaryKey !in homonyms }
        val key = when {
            person.arabic != null -> primaryId(person)
            translation != null -> primaryId(translation)
            matches.size > 1 -> person.scopedKey
            else -> primaryId(person)
        }
        for (reader in person.editions) {
            val display = if (reciterArabicLetters.containsMatchIn(reader.name)) reader.name
                else person.arabic ?: translation?.arabic ?: reader.name
            resolved[reader.key] = if (display == reader.name) reader.copy(personKey = key) else
                reader.copy(name = display, personKey = key, searchName = "${reader.searchName} $display",
                    publishedNames = reader.publishedNames + reader.name)
        }
    }
    return map { resolved[it.key] ?: it }
}

/** Saved playlists include the edition ID even when their old display key or the publisher's spelling has changed. */
internal fun List<ListeningReader>.publishedPortrait(reciter: ReciterPortrait): String? {
    val editionKey = "${reciter.sourceId}:${reciter.editionId}"
    val exact = firstOrNull { !it.isArchive && (it.key == editionKey || it.ownsEditionKey(editionKey)) }
    if (exact != null) return exact.portraitUrl ?: reciter.url
    reciter.url?.let { return it }
    val nameKey = listeningPersonKey(reciter.name)
    val byName = filter { !it.isArchive && (it.personKey == nameKey ||
        (it.publishedNames + it.name).any { name -> listeningPersonKey(name) == nameKey }) }
    // Earlier versions stored the normalized Arabic key without spaces.
    val matches = byName.ifEmpty {
        val saved = reciter.personKey ?: return null
        filter { !it.isArchive && (it.personKey == saved || listeningPersonKey(it.name).filter(Char::isLetterOrDigit) == saved) }
    }
    return if (matches.distinctBy { it.personKey }.size == 1) matches.firstNotNullOfOrNull { it.portraitUrl } else null
}
