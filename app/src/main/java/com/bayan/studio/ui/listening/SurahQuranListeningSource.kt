package com.bayan.studio.ui.listening

import android.net.Uri
import com.bayan.studio.data.PublicAssetCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI

private const val SurahQuranRoot = "https://surahquran.com"
private const val SurahQuranId = "surahquran.com"
private const val SurahQuranName = "SurahQuran.com"
private val surahQuranReaderSlug = Regex("[a-zA-Z0-9_-]{1,100}")

internal class SurahQuranListeningSource(private val cache: PublicAssetCache) : ChapterMapListeningSource(SurahQuranId, SurahQuranName, cache) {
    override suspend fun catalog(): ListeningCatalog {
        val readers = cache.catalog("$SurahQuranRoot/Download-Quran-mp3.html", limit = 1_048_576) {
            parseSurahQuranReaders(it).also { rows ->
                if (rows.isEmpty()) throw IOException("تعذّر قراءة فهرس القرّاء من SurahQuran.")
            }
        }
        return ListeningCatalog(emptyList(), readers)
    }

    override suspend fun chaptersForReader(readerId: String): Map<String, String> {
        require(surahQuranReaderSlug.matches(readerId))
        urlsByReader[readerId]?.let { return it }
        val chapters = cache.catalog("$SurahQuranRoot/mp3/$readerId/", limit = 1_048_576) {
            parseSurahQuranChapterPages(it, readerId).also { rows ->
                if (rows.isEmpty()) throw IOException("تعذّر العثور على صفحات السور لهذا القارئ في SurahQuran.")
            }
        }
        return chapters.also { urlsByReader[readerId] = it }
    }

    override suspend fun recording(track: ListeningTrackId): Uri {
        require(track.sourceId == id && track.chapterId.chapterOrdinal() != null)
        val pageUrl = chaptersForReader(track.readerId)[track.chapterId]
            ?: throw IOException("لا يتوفر تسجيل لهذه السورة من SurahQuran.")
        val page = listeningResponse(pageUrl, limit = 1_048_576)
        val url = withContext(Dispatchers.Default) { parseSurahQuranRecording(page, track.chapterId) }
            ?: throw IOException("تعذّر التحقّق من رابط التلاوة في SurahQuran.")
        return Uri.parse(url)
    }
}

internal fun parseSurahQuranReaders(html: String): List<ListeningReader> {
    val readers = linkedMapOf<String, ListeningReader>()
    for (card in surahQuranCard.split(html).drop(1)) {
        val links = surahQuranAnchor.findAll(card).mapNotNull { anchor ->
            val url = anchor.groupValues[1].attributeValue(surahQuranHref) ?: return@mapNotNull null
            val slug = surahQuranPath(url)?.trimEnd('/')?.removePrefix("/mp3/")
                ?.takeIf(surahQuranReaderSlug::matches) ?: return@mapNotNull null
            val body = anchor.groupValues[2]
            Triple(slug, plainSurahQuranText(body), surahQuranHeading.containsMatchIn(body))
        }.toList()
        val main = links.firstOrNull { it.third && it.second.any { letter -> letter in 'ء'..'ي' } } ?: continue
        val name = main.second.replaceFirst(surahQuranNamePrefix, "").trim()
        if (name.isBlank()) continue
        val portrait = surahQuranImage.findAll(card).firstNotNullOfOrNull { image ->
            val alt = image.value.attributeValue(surahQuranAlt)?.let(::plainSurahQuranText) ?: return@firstNotNullOfOrNull null
            if (!surahQuranPortraitMatches(name, alt)) return@firstNotNullOfOrNull null
            image.value.attributeValue(surahQuranSrc)?.let(::resolveSurahQuranUrl)
        }
        fun add(slug: String, detail: String?) {
            val updated = ListeningReader(SurahQuranId, SurahQuranName, slug, name, detail,
                "${main.second} $name $slug ${detail.orEmpty()}", portraitUrl = portrait)
            val existing = readers[slug]
            if (existing == null || existing.name == name && existing.detail == null && detail != null) readers[slug] = updated
        }
        add(main.first, null)
        links.forEach { (slug, label, heading) ->
            if (!heading && surahQuranEdition.containsMatchIn(label)) add(slug, label)
        }
    }
    return readers.values.toList()
}

internal fun parseSurahQuranChapterPages(html: String, readerId: String): Map<String, String> =
    surahQuranAnchor.findAll(html).mapNotNull { anchor ->
        val raw = anchor.groupValues[1].attributeValue(surahQuranHref) ?: return@mapNotNull null
        val path = surahQuranPath(raw) ?: return@mapNotNull null
        val prefix = "/mp3/$readerId/"
        if (!path.startsWith(prefix) || !path.endsWith(".html")) return@mapNotNull null
        val ordinal = path.removePrefix(prefix).removeSuffix(".html").chapterOrdinal() ?: return@mapNotNull null
        ordinal.toString() to "$SurahQuranRoot$path"
    }.toMap()

internal fun parseSurahQuranRecording(html: String, chapterId: String): String? =
    surahQuranAudio.findAll(html).flatMap { audio ->
        sequenceOf(audio.groupValues[1]) + surahQuranSource.findAll(audio.groupValues[2]).map { it.value }
    }.mapNotNull { attributes ->
        val raw = attributes.attributeValue(surahQuranSrc) ?: return@mapNotNull null
        val url = resolveSurahQuranUrl(raw) ?: return@mapNotNull null
        val path = URI(url).path.orEmpty()
        if (!path.endsWith(".mp3", ignoreCase = true)) return@mapNotNull null
        val embeddedOrdinal = path.substringAfterLast('/').substringBeforeLast('.').toIntOrNull()
        url.takeIf { embeddedOrdinal == null || embeddedOrdinal.toString() == chapterId }
    }.distinct().singleOrNull()

private fun resolveSurahQuranUrl(raw: String): String? = try {
    httpsListeningUrl(URI(SurahQuranRoot).resolve(raw.replace("&amp;", "&")).toString())
} catch (_: IllegalArgumentException) { null }

private fun surahQuranPath(raw: String): String? {
    val uri = resolveSurahQuranUrl(raw)?.let(::URI) ?: return null
    if (uri.host != SurahQuranId && uri.host != "www.$SurahQuranId") return null
    return uri.path?.takeIf { it.startsWith("/mp3/") }
}

private fun surahQuranPortraitMatches(name: String, alt: String): Boolean {
    val cleanAlt = alt.replaceFirst(surahQuranNamePrefix, "")
    if (listeningPersonKey(name) == listeningPersonKey(cleanAlt)) return true
    val portraitWords = cleanAlt.split(Regex("\\s+")).filter(String::isNotBlank)
    val nameWords = name.split(Regex("\\s+")).toSet()
    return portraitWords.size >= 2 && portraitWords.all { it in nameWords }
}

private fun plainSurahQuranText(value: String): String = value.replace(Regex("<[^>]*>"), " ")
    .replace("&nbsp;", " ").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

private fun String.attributeValue(pattern: Regex): String? =
    pattern.find(this)?.groupValues?.drop(1)?.firstOrNull(String::isNotBlank)

private fun htmlAttribute(name: String) =
    Regex("""(?:^|\s)$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)

private val surahQuranHref = htmlAttribute("href")
private val surahQuranAlt = htmlAttribute("alt")
private val surahQuranSrc = htmlAttribute("src")
private val surahQuranCard = Regex("""<div\b[^>]*?\bclass\s*=\s*["'](?:[^"']*\s)?(?:single-popular-carusel|single-post-list)\b[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE)
private val surahQuranAnchor = Regex("""<a\b([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val surahQuranHeading = Regex("""<h[2-6]\b""", RegexOption.IGNORE_CASE)
private val surahQuranImage = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
private val surahQuranSource = Regex("""<source\b[^>]*>""", RegexOption.IGNORE_CASE)
private val surahQuranAudio = Regex("""<audio\b([^>]*)>(.*?)</audio\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val surahQuranNamePrefix = Regex("""^(?:الشيخ|القارئ)\s+""")
private val surahQuranEdition = Regex("""^(?:رواية\s+)?(?:حفص|ورش|قالون|الدوري|شعبة|السوسي|البزي|قنبل|مرتل|مجود|مصحف معلم|ترتيل|تجويد)(?:\s+(?:عن|من)\s+[^<>]+)?$""")
