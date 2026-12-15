package com.bayan.studio.ui.listening

import android.net.Uri
import com.bayan.studio.data.PublicAssetCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

private const val TvQuranId = "tvquran.com"
private const val TvQuranName = "TVQuran.com"
private const val TvQuranHome = "https://www.tvquran.com"
private const val TvQuranDirectory = TvQuranHome +
    "/ar/quran/recitations/%D9%82%D8%A7%D8%A6%D9%85%D8%A9-%D8%A7%D9%84%D9%82%D8%B1%D8%A7%D8%A1"
private val tvReaderKey = Regex("""tv-([1-9]\d*)(?:\|(.+))?""")

/** Publisher profiles serve direct audio. Keep the previously published QUA keys resolvable. */
internal class TvQuranListeningSource(private val cache: PublicAssetCache) : ListeningSource {
    override val id = TvQuranId
    override val name = TvQuranName
    private val verified = QuaListeningSource(cache, tvOnly = true)
    private data class EditionCache(val window: Long, val editions: List<TvQuranEdition>)
    private val editionsByReader = ConcurrentHashMap<String, EditionCache>()

    override suspend fun catalog(): ListeningCatalog = coroutineScope {
        val earlier = async { optionalSource { verified.catalog().readers }.orEmpty() }
        val direct = tvQuranDirectoryReaders { url ->
            cache.catalog(url, 512 * 1024) { parseTvQuranDirectoryPage(it, url) }
        }
        val readers = (earlier.await() + direct).distinctBy { it.id }
        if (readers.isEmpty()) throw IOException("تعذّر تحميل قرّاء TVQuran.")
        ListeningCatalog(emptyList(), readers)
    }

    override suspend fun editions(reader: ListeningReader): List<ListeningReader> {
        if (!reader.needsEditions) return listOf(reader)
        val publisherId = tvReaderKey.matchEntire(reader.id)?.groupValues?.get(1) ?: return listOf(reader)
        return directEditions(publisherId).map { edition ->
            reader.copy(id = "${reader.id}|${edition.folder}",
                detail = edition.detail ?: "سور منشورة", chapterIds = edition.recordings.keys, needsEditions = false)
        }
    }

    override suspend fun availableChapterIds(readerId: String): Set<String> =
        if (tvReaderKey.matches(readerId)) directEdition(readerId)?.recordings?.keys.orEmpty()
        else verified.availableChapterIds(readerId)

    override suspend fun recording(track: ListeningTrackId): Uri {
        if (!tvReaderKey.matches(track.readerId)) return verified.recording(track)
        require(track.sourceId == id)
        val url = directEdition(track.readerId)?.recordings?.get(track.chapterId)
            ?: throw IOException("لا يتوفر تسجيل لهذه السورة من TVQuran.")
        return Uri.parse(url)
    }

    override suspend fun synchronizedVerses(track: ListeningTrackId, recordingUrl: String): List<ListeningVerseTiming> =
        cache.publishedChapterTimings(track, recordingUrl)

    override suspend fun usesCanonicalText(track: ListeningTrackId): Boolean =
        if (tvReaderKey.matches(track.readerId)) directEdition(track.readerId)?.detail?.contains("حفص عن عاصم") == true
        else verified.usesCanonicalText(track)

    private suspend fun directEdition(readerId: String): TvQuranEdition? {
        val key = requireNotNull(tvReaderKey.matchEntire(readerId))
        val editions = directEditions(key.groupValues[1])
        val folder = key.groupValues[2].takeIf { it.isNotEmpty() }
        return if (folder == null) editions.singleOrNull() else editions.firstOrNull { it.folder == folder }
    }

    private suspend fun directEditions(publisherId: String): List<TvQuranEdition> {
        val window = cache.publisherWindow()
        editionsByReader[publisherId]?.takeIf { it.window == window }?.let { return it.editions }
        return cache.catalog("$TvQuranHome/ar/scholar/$publisherId/profile", 6 * 1024 * 1024) {
            parseTvQuranEditions(it, publisherId)
        }.also { editionsByReader[publisherId] = EditionCache(window, it) }
    }
}

private suspend fun <T> optionalSource(fetch: suspend () -> T): T? = try {
    fetch()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private val tvReaderAnchor = Regex(
    """<a\b[^>]*\bhref=["'](?:https://(?:www\.)?tvquran\.com)?/ar/scholar/([1-9]\d*)/profile/[^"'\s]+["'][^>]*>(.*?)</a>""",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
)
private val tvHeading = Regex("""<h2\b[^>]*>(.*?)</h2>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val tvThumbnail = Regex("""<img\b[^>]*\bsrc=["']((?:https:)?//(?:www\.)?tvquran\.com/uploads/authors/images/[^"'<>\s]+)["']""",
    RegexOption.IGNORE_CASE)
private val tvRecordingAnchor = Regex(
    """<a\b[^>]*\bhref=["']((?:https:)?//download\.tvquran\.com/download/(recitations/([1-9]\d*)/[1-9]\d*|TvQuran\.com__[a-z0-9_.-]+)/(\d{3})\.mp3)["']""",
    RegexOption.IGNORE_CASE,
)
private val tvTag = Regex("<[^>]+>")
private val tvSpace = Regex("\\s+")
private val tvAnchorTag = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE)
private val tvNext = Regex("""\b(?:id\s*=\s*["']load-more["']|rel\s*=\s*["']next["'])""", RegexOption.IGNORE_CASE)
private val tvHref = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

internal data class TvQuranDirectoryPage(val readers: List<ListeningReader>, val next: String?)

internal fun parseTvQuranDirectoryPage(html: String, current: String): TvQuranDirectoryPage {
    val readers = parseTvQuranReaders(html)
    if (readers.isEmpty() && !html.contains("sheikh-list")) throw IOException("تعذّر قراءة دليل قرّاء TVQuran.")
    val next = tvAnchorTag.findAll(html).filter { tvNext.containsMatchIn(it.value) }.firstNotNullOfOrNull { tag ->
        val href = tvHref.find(tag.value)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return@firstNotNullOfOrNull null
        val uri = runCatching {
            if (href.startsWith('?')) URI(current.substringBefore('?') + href) else URI(current).resolve(href)
        }.getOrNull() ?: return@firstNotNullOfOrNull null
        val path = uri.path?.trimEnd('/') ?: return@firstNotNullOfOrNull null
        uri.takeIf { it.scheme == "https" && it.host in setOf("www.tvquran.com", "tvquran.com") &&
            it.port == -1 && it.userInfo == null && it.fragment == null &&
            (path == "/ar/quran/recitations" || path == URI(TvQuranDirectory).path) }?.toString()
    }
    return TvQuranDirectoryPage(readers, next)
}

internal suspend fun tvQuranDirectoryReaders(fetch: suspend (String) -> TvQuranDirectoryPage): List<ListeningReader> {
    val readers = linkedMapOf<String, ListeningReader>()
    val visited = mutableSetOf<String>()
    var next: String? = TvQuranDirectory
    while (next != null && visited.add(next)) {
        val url = next
        val page = optionalSource { fetch(url) } ?: break
        page.readers.forEach { readers[it.id] = it }
        next = page.next
    }
    return readers.values.toList()
}

internal fun parseTvQuranReaders(html: String): List<ListeningReader> =
    tvReaderAnchor.findAll(html).mapNotNull { anchor ->
        val block = anchor.groupValues[2]
        val publishedName = tvHeading.find(block)?.groupValues?.get(1)?.let(::tvPlainText)?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        val image = tvThumbnail.find(block)?.groupValues?.get(1)?.takeUnless { it.endsWith("/author_default.png") }
            ?.let(::httpsListeningUrl)
        ListeningReader(TvQuranId, TvQuranName, "tv-${anchor.groupValues[1]}", publishedName, null, publishedName,
            portraitUrl = image, needsEditions = true, publisherPersonId = PublishedPersonId(TvQuranId, anchor.groupValues[1]))
    }.distinctBy { it.id }.toList()

internal data class TvQuranEdition(val folder: String, val detail: String?, val recordings: Map<String, String>)

private val tvArticle = Regex("""<article\b[^>]*>(.*?)</article\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val tvSurahNumber = Regex("""<span\b[^>]*\bclass\s*=\s*["'][^"']*\bsorah-num\b[^"']*["'][^>]*>\s*([0-9٠-٩۰-۹]+)\s*</span>""",
    RegexOption.IGNORE_CASE)
private val tvRecitationLink = Regex("""\bdata-url\s*=\s*["'](?:https://(?:www\.)?tvquran\.com)?/ar/recitation/[1-9]\d*/?["']""",
    RegexOption.IGNORE_CASE)

/** Mushaf rows carry a publisher surah number and a recitation share link. Clip lists also use numbered MP3 paths. */
internal fun parseTvQuranEditions(html: String, publisherId: String): List<TvQuranEdition> {
    val headings = tvHeading.findAll(html).toList()
    val folders = linkedMapOf<String, MutableMap<String, String>>()
    val labels = mutableMapOf<String, String?>()
    for (article in tvArticle.findAll(html)) {
        val body = article.groupValues[1]
        if (!tvRecitationLink.containsMatchIn(body)) continue
        val number = tvSurahNumber.find(body)?.groupValues?.get(1)?.map { it.digitToInt() }?.joinToString("")
            ?.chapterOrdinal() ?: continue
        val file = tvRecordingAnchor.findAll(body).distinctBy { it.groupValues[1] }.singleOrNull() ?: continue
        if (file.groupValues[3].let { it.isNotEmpty() && it != publisherId } || file.groupValues[4].chapterOrdinal() != number) continue
        val url = httpsListeningUrl(file.groupValues[1]) ?: continue
        val folder = file.groupValues[2]
        if (folder !in folders) {
            labels[folder] = headings.lastOrNull { it.range.last < article.range.first }?.groupValues?.get(1)
                ?.let(::tvPlainText)?.substringAfter(" - ", "")?.takeIf(String::isNotBlank)
        }
        folders.getOrPut(folder, ::linkedMapOf)[number.toString()] = url
    }
    return folders.map { (folder, recordings) -> TvQuranEdition(folder, labels[folder], recordings) }
}

private fun tvPlainText(text: String): String =
    tvSpace.replace(tvTag.replace(text, " ").replace("&nbsp;", " ").replace("&amp;", "&"), " ").trim()
