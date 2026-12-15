package com.bayan.studio.ui.listening

import com.bayan.studio.data.PublicAssetCache
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URI

private const val QuranCentralData = "https://data.qurancentral.com"
private const val QuranCentralId = "qurancentral.com"
private const val QuranCentralName = "QuranCentral.com"
private val quranCentralAudioRoot = URI("https://podcasts.qurancentral.com/")
private val quranCentralSlug = Regex("[a-z0-9_-]{1,100}")

internal class QuranCentralListeningSource(private val cache: PublicAssetCache) : ChapterMapListeningSource(QuranCentralId, QuranCentralName, cache) {
    override suspend fun catalog(): ListeningCatalog {
        val readers = cache.catalog("$QuranCentralData/reciters.json") {
            parseQuranCentralReaders(it).also { rows ->
                if (rows.isEmpty()) throw IOException("تعذّر قراءة فهرس قرّاء Quran Central.")
            }
        }
        return ListeningCatalog(emptyList(), readers)
    }

    override suspend fun chaptersForReader(readerId: String): Map<String, String> {
        require(quranCentralSlug.matches(readerId))
        urlsByReader[readerId]?.let { return it }
        return cache.catalog("$QuranCentralData/categories/$readerId.json") { parseQuranCentralRecordings(JSONObject(it)) }
            .also { urlsByReader[readerId] = it }
    }
}

internal fun parseQuranCentralReaders(json: String): List<ListeningReader> {
    val entries = when (val root = JSONTokener(json).nextValue()) {
        is JSONArray -> root.objects()
        is JSONObject -> root.optJSONArray("reciters")?.objects().orEmpty()
        else -> emptyList()
    }
    return entries.mapNotNull { row ->
        val slug = row.text("slug")?.takeIf(quranCentralSlug::matches) ?: return@mapNotNull null
        val published = row.text("name") ?: row.text("title") ?: return@mapNotNull null
        val suffix = quranCentralEditionSuffix.find(published)
        val original = if (suffix == null) published else published.substring(0, suffix.range.first).trim()
        val name = row.text("name_ar") ?: original
        val detail = row.text("style")?.let(::listeningStyle) ?: when (suffix?.groupValues?.get(1)?.lowercase()) {
            "warsh" -> "ورش عن نافع"
            "qalun", "qaloon" -> "قالون عن نافع"
            "mujawwad" -> "مجود"
            "murattal" -> "مرتل"
            else -> if (row.optBoolean("mujawwad")) "مجود" else null
        }
        val portrait = row.text("image")?.let(::httpsListeningUrl)
            ?: "https://artwork.qurancentral.com/$slug-300x300.jpg"
        ListeningReader(QuranCentralId, QuranCentralName, slug, name, detail,
            "$published $name $slug ${detail.orEmpty()}", portraitUrl = portrait, publishedNames = setOf(original))
    }.distinctBy { it.id }
}

internal fun parseQuranCentralRecordings(json: JSONObject): Map<String, String> =
    json.getJSONArray("items").objects().mapNotNull { item ->
        val title = item.text("title") ?: return@mapNotNull null
        val chapter = quranCentralChapterTitle.find(title)?.groupValues?.get(1)?.chapterOrdinal() ?: return@mapNotNull null
        val raw = item.text("url") ?: return@mapNotNull null
        // The publisher player resolves the feed's relative paths under its podcast domain.
        val uri = try { quranCentralAudioRoot.resolve(raw) } catch (_: IllegalArgumentException) { return@mapNotNull null }
        if (uri.host != quranCentralAudioRoot.host || uri.path?.endsWith(".mp3", ignoreCase = true) != true) return@mapNotNull null
        val url = httpsListeningUrl(uri.toString()) ?: return@mapNotNull null
        chapter.toString() to url
    }.distinctBy { it.first }.toMap()

private val quranCentralChapterTitle = Regex("""^\s*(\d{3})(?=[\s.\-–—_)])""")
private val quranCentralEditionSuffix = Regex("""\s+(?:-\s+|\()(mujawwad|murattal|warsh|qalun|qaloon)\)?$""", RegexOption.IGNORE_CASE)
