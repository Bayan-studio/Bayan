package com.bayan.studio.ui.listening

import com.bayan.studio.data.publisherHttpsUri
import com.bayan.studio.data.readPublisherBytes
import com.bayan.studio.data.withPublisherResponse
import android.content.Context
import android.net.Uri
import com.bayan.studio.data.PublicAsset
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.PublisherRequests
import com.bayan.studio.data.QuranStructure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

internal enum class ListeningSourceStatus(val title: String) {
    AVAILABLE("متاح في المشغّل"),
    SELECTED_RECORDINGS("تسجيلات مختارة متاحة"),
    VERSE_AUDIO("صوت الآيات متاح"),
    AUDIO_ONLY("الصوت متاح"),
    LOADING("جارٍ التحقّق من التوفّر"),
    UNCHECKED("لم يُفحص بعد"),
    EMPTY("لا توجد نتائج"),
    CACHED("تعذّر التحديث · الفهرس السابق متاح"),
    UNAVAILABLE("غير متاح حاليًا"),
}

internal enum class ListeningCatalogCheck { LOADING, READY, FAILED }

internal data class ListeningProvider(
    val id: String, val name: String, val website: String, val initials: String, val logoUrl: String? = null,
    val status: ListeningSourceStatus = ListeningSourceStatus.AVAILABLE,
)

internal fun discoverySourceOrder(
    providers: List<ListeningProvider>,
    activeIds: Set<String>,
    readersBySource: Map<String, List<ListeningReader>>,
    checks: Map<String, ListeningCatalogCheck>,
): List<ListeningProvider> {
    fun group(provider: ListeningProvider): Int = when {
        !readersBySource[provider.id].isNullOrEmpty() -> 0
        checks[provider.id] == null || checks[provider.id] == ListeningCatalogCheck.LOADING -> 1
        else -> 2
    }
    return providers.filter { it.id in activeIds }
        .sortedWith(compareBy(::group, { it.name.lowercase() }, { it.id }))
}

internal val listeningProviders = listOf(
    ListeningProvider("quran.com", "Quran.com", "https://quran.com/ar", "Q",
        "https://quran.com/images/branding/qdc/qdc-home-screen-icon-180.png"),
    ListeningProvider("mp3quran.net", "MP3Quran.net", "https://www.mp3quran.net/ar", "MP3",
        "https://www.mp3quran.net/img/logo2.png"),
    ListeningProvider("way2quran.com", "Way2Quran.com", "https://way2quran.com/ar", "W2",
        "https://media.way2quran.com/imgs/way2quran-icon.png"),
    ListeningProvider("quranicaudio.com", "QuranicAudio.com", "https://quranicaudio.com", "QA",
        "https://quranicaudio.com/apple-touch-icon.png"),
    ListeningProvider("alquran.cloud", "AlQuran.cloud", "https://alquran.cloud", "AC",
        "https://alquran.cloud/apple-icon.png?apple-icon.1cnkztq91kg94.png", ListeningSourceStatus.VERSE_AUDIO),
    ListeningProvider("audio.qud.dev", "Quranic Universal Audio", "https://audio.qud.dev", "QUA",
        "https://audio.qud.dev/favicon-dark.webp", ListeningSourceStatus.SELECTED_RECORDINGS),
    ListeningProvider("qurancentral.com", "QuranCentral.com", "https://qurancentral.com/audio/", "QC",
        "https://qurancentral.com/apple-touch-icon-180x180.png", ListeningSourceStatus.AUDIO_ONLY),
    ListeningProvider("tvquran.com", "TVQuran.com", "https://www.tvquran.com/", "TV",
        "https://www.tvquran.com/bundles/tvquran/img/favicon/apple-touch-icon-144x144-precomposed.png",
        ListeningSourceStatus.SELECTED_RECORDINGS),
    *HaramainMosque.entries.map { it.provider }.toTypedArray(),
    ListeningProvider("surahquran.com", "SurahQuran.com", "https://surahquran.com/Download-Quran-mp3.html", "SQ",
        "https://surahquran.com/img/icon/apple-touch-icon.png"),
    ListeningProvider("qul.tarteel.ai", "QUL.Tarteel.ai", "https://qul.tarteel.ai/resources/recitation", "QUL",
        "https://qul.tarteel.ai/favicon-48x48.png", ListeningSourceStatus.UNAVAILABLE),
    ListeningProvider("quran.foundation", "Quran Foundation", "https://quran.foundation", "QF",
        "https://quran.foundation/apple-icon.png?63071cc30852cba1", ListeningSourceStatus.UNAVAILABLE),
    ListeningProvider("everyayah.com", "EveryAyah.com", "https://everyayah.com/", "EA",
        status = ListeningSourceStatus.VERSE_AUDIO),
    ListeningProvider("dhikr.ly", "Dhikr.ly", "https://dhikr.ly", "ذ",
        "https://dhikr.ly/images/icon-192.png", ListeningSourceStatus.UNAVAILABLE),
)

/** Provider-local URL and edition indexes expire with the publisher metadata used to create them. */
internal class ListeningSourceDirectory private constructor(context: Context) {
    private val application = context.applicationContext
    private val cache = PublicAssetCache.from(application)
    private var lastWindow = -1L
    private var entries: Map<String, ListeningSource> = emptyMap()

    @Synchronized fun current(): Map<String, ListeningSource> {
        val window = cache.publisherWindow()
        if (window != lastWindow) {
            entries = listeningSources(application).map(::SharedListeningSource).associateBy { it.id }
            lastWindow = window
        }
        return entries
    }

    companion object {
        private var shared: ListeningSourceDirectory? = null

        @Synchronized fun from(context: Context): ListeningSourceDirectory {
            val app = context.applicationContext
            return shared?.takeIf { it.application === app } ?: ListeningSourceDirectory(app).also { shared = it }
        }
    }
}

internal class SharedListeningSource(private val source: ListeningSource) : ListeningSource by source {
    private val catalogs = PublisherRequests<Unit, ListeningCatalog>(1)
    private val editions = PublisherRequests<String, List<ListeningReader>>()
    private val chapters = PublisherRequests<String, Set<String>>()

    override suspend fun catalog() = catalogs.get(Unit) { source.catalog() }
    override suspend fun editions(reader: ListeningReader) = editions.get(reader.id) { source.editions(reader) }
    override suspend fun availableChapterIds(readerId: String) = chapters.get(readerId) { source.availableChapterIds(readerId) }
}

internal fun listeningSources(context: Context): List<ListeningSource> {
    val cache = PublicAssetCache.from(context)
    return listOf(
        QuranComListeningSource(context),
        Mp3QuranListeningSource(cache),
        Way2QuranListeningSource(cache),
        QuranicAudioListeningSource(cache),
        AlQuranCloudListeningSource(cache),
        QuaListeningSource(cache),
        QuranCentralListeningSource(cache),
        TvQuranListeningSource(cache),
        *haramainListeningSources(context, cache).toTypedArray(),
        EveryAyahListeningSource(cache),
        SurahQuranListeningSource(cache),
    )
}

internal suspend fun <T : Any> PublicAssetCache.catalog(
    url: String, limit: Int = 8 * 1024 * 1024, parse: (String) -> T,
): T = get(url, PublicAsset.CATALOG, limit) { parse(it.toString(Charsets.UTF_8)) }

internal suspend fun PublicAssetCache.datasetRevision(dataset: String): String =
    catalog("https://huggingface.co/api/datasets/$dataset/revision/main?expand%5B%5D=sha", 16 * 1024) {
        JSONObject(it).getString("sha").also { value -> require(value.matches(Regex("[0-9a-f]{40}"))) }
    }

internal suspend fun listeningResponse(url: String, limit: Int = 8 * 1024 * 1024): String = withContext(Dispatchers.IO) {
    listeningBytes(url, limit).toString(Charsets.UTF_8)
}

internal suspend fun listeningBytes(url: String, limit: Int): ByteArray =
    readListeningResponse(url) { connection -> connection.readListeningBytes(limit) }

internal suspend fun HttpURLConnection.readListeningBytes(limit: Int): ByteArray = readPublisherBytes(limit)

/** Require HTTPS across publisher redirects and always close the connection. */
internal suspend fun <T> readListeningResponse(
    url: String, timeoutMs: Int = 9_000, requestMethod: String = "GET", read: suspend (HttpURLConnection) -> T,
): T {
    val allowed = httpsListeningUrl(url) ?: throw IOException("عنوان المصدر غير صالح.")
    return withPublisherResponse(allowed, readTimeoutMs = timeoutMs, method = requestMethod) { connection, code ->
        if (code != HttpURLConnection.HTTP_OK) throw IOException("تعذّر الوصول إلى المصدر ($code).")
        read(connection)
    }
}

internal fun httpsListeningUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isBlank() || value.length > 4_096) return null
    val canonical = if (value.startsWith("//")) "https:$value" else value
    return publisherHttpsUri(canonical)?.toString()
}

internal fun JSONObject.text(key: String): String? = optString(key).trim().takeIf { it.isNotBlank() && it != "null" }
internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull(::optJSONObject)
internal fun JSONArray.chapterIds(): Set<String> = (0 until length()).map { optInt(it) }.chapterIds()
internal fun Iterable<Int>.chapterIds(): Set<String> = filter { it in 1..114 }.map(Int::toString).toSet()
internal fun String.chapterOrdinal(): Int? = toIntOrNull()?.takeIf { it in 1..114 }

internal fun listeningStyle(style: String?): String? = when (style?.lowercase()) {
    "murattal", "muratal" -> "مرتل"
    "mujawwad", "mujawad" -> "مجود"
    "muallim" -> "معلّم"
    "hafs_an_asim" -> "حفص عن عاصم"
    "warsh_an_nafi" -> "ورش عن نافع"
    "qalun_an_nafi" -> "قالون عن نافع"
    else -> style?.replace('_', ' ')
}

internal abstract class ChapterMapListeningSource(
    override val id: String,
    override val name: String,
    private val timingCache: PublicAssetCache,
) : ListeningSource {
    protected val urlsByReader = ConcurrentHashMap<String, Map<String, String>>()

    protected open suspend fun chaptersForReader(readerId: String): Map<String, String> {
        urlsByReader[readerId]?.let { return it }
        catalog()
        return urlsByReader[readerId] ?: emptyMap()
    }

    override suspend fun availableChapterIds(readerId: String): Set<String> = chaptersForReader(readerId).keys

    override suspend fun recording(track: ListeningTrackId): Uri {
        require(track.sourceId == id && track.chapterId.chapterOrdinal() != null)
        val url = chaptersForReader(track.readerId)[track.chapterId]
            ?: throw IOException("لا يتوفر تسجيل لهذه السورة من المصدر المحدد.")
        return Uri.parse(url)
    }

    override suspend fun synchronizedVerses(track: ListeningTrackId, recordingUrl: String): List<ListeningVerseTiming> =
        timingCache.publishedChapterTimings(track, recordingUrl)

    override suspend fun usesCanonicalText(track: ListeningTrackId): Boolean {
        val url = recording(track).toString()
        val timingUrl = timingCache.mp3QuranTimingUrl(track, url)
        val nativeHafs = try {
            timingCache.mp3QuranTimingEdition(track, timingUrl)?.isHafs == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        return nativeHafs || timingCache.mp3QuranAlignment(track, timingUrl) != null
    }
}

internal class Mp3QuranListeningSource(private val cache: PublicAssetCache) : ChapterMapListeningSource("mp3quran.net", "MP3Quran.net", cache) {
    override suspend fun catalog(): ListeningCatalog = coroutineScope {
        val wordFolders = async {
            try { cache.mp3QuranWordFolders() }
            catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { emptyMap() }
        }
        val verseFolders = async { try {
            cache.catalog("$Mp3QuranTimingRoot/reads", 512 * 1024) { data ->
                JSONArray(data).objects().filter { it.optInt("soar_count") > 0 }.mapNotNull { row ->
                    row.text("folder_url")?.let { (it.trimEnd('/') + "/") to row.optInt("soar_count") }
                }.toMap()
            }
        } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { emptyMap() } }
        val entries = cache.catalog(Mp3QuranCatalogUrl) {
            parseMp3QuranCatalog(JSONObject(it)).also { entries -> check(entries.isNotEmpty()) }
        }
        entries.forEach { (reader, urls) -> urlsByReader[reader.id] = urls }
        val words = wordFolders.await()
        val verses = verseFolders.await()
        ListeningCatalog(emptyList(), entries.map { (reader, recordings) ->
            val folder = recordings.values.first().substringBeforeLast('/') + "/"
            val level = when {
                folder in words -> ReaderTiming.WORD
                folder in verses && reader.detail?.contains("حفص") == true -> ReaderTiming.PUBLISHED
                else -> null
            }
            reader.copy(timing = level, timedChapterIds = reader.chapterIds.takeIf {
                level != null && (words[folder] == 114 || verses[folder] == 114)
            })
        })
    }

}

private const val Mp3QuranCatalogUrl = "https://www.mp3quran.net/api/v3/reciters?language=ar"
private const val Mp3QuranTimingRoot = "https://www.mp3quran.net/api/v3/ayat_timing"

private data class Mp3QuranTimingEdition(val id: Int, val isHafs: Boolean)

private suspend fun PublicAssetCache.mp3QuranTimingEdition(track: ListeningTrackId, recordingUrl: String): Mp3QuranTimingEdition? {
    val chapter = track.chapterId.chapterOrdinal() ?: return null
    val recording = httpsListeningUrl(recordingUrl) ?: return null
    val host = URI(recording).host
    if (host != "mp3quran.net" && !host.endsWith(".mp3quran.net")) return null
    val readers = catalog("$Mp3QuranTimingRoot/reads", 512 * 1024, ::JSONArray)
    // The timing IDs are independent of catalog edition IDs. Match the exact published file.
    val reader = readers.objects().singleOrNull { entry ->
        val folder = entry.text("folder_url")?.let(::httpsListeningUrl)
        folder != null && folder.trimEnd('/') + "/${chapter.toString().padStart(3, '0')}.mp3" == recording
    } ?: return null
    val id = reader.optInt("id").takeIf { it > 0 } ?: return null
    val isHafs = when (reader.text("rewaya")) {
        "حفص عن عاصم" -> true
        "المصحف المجود" -> {
            val sourceFolder = reader.text("folder_url")?.trimEnd('/')
            val catalog = catalog(Mp3QuranCatalogUrl) { JSONObject(it).getJSONArray("reciters") }
            catalog.objects().flatMap { it.optJSONArray("moshaf")?.objects().orEmpty() }
                .singleOrNull { it.text("server")?.trimEnd('/') == sourceFolder }?.optInt("rewaya_id") == 1
        }
        else -> false
    }
    return Mp3QuranTimingEdition(id, isHafs)
}

private suspend fun PublicAssetCache.mp3QuranVerseTimings(
    track: ListeningTrackId, recordingUrl: String,
): List<ListeningVerseTiming> {
    if (track.ayahs != null) return emptyList()
    val chapter = track.chapterId.chapterOrdinal() ?: return emptyList()
    val edition = mp3QuranTimingEdition(track, recordingUrl) ?: return emptyList()
    val rows = catalog("$Mp3QuranTimingRoot?surah=$chapter&read=${edition.id}", 512 * 1024, ::JSONArray)
    return parseListeningVerseTimings(chapter, rows, { it.optInt("ayah", -1) }, "start_time", "end_time")
}

internal suspend fun PublicAssetCache.publishedChapterTimings(
    track: ListeningTrackId, recordingUrl: String,
): List<ListeningVerseTiming> {
    val chapter = track.chapterId.chapterOrdinal() ?: return emptyList()
    val verseCount = QuranStructure.ayahCount(chapter)
    val timingUrl = mp3QuranTimingUrl(track, recordingUrl)
    val alignment = try { mp3QuranAlignment(track, timingUrl) }
        catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
    val opening = alignment?.let { mp3PublishedOpening(it) }
    fun withOpening(timings: List<ListeningVerseTiming>): List<ListeningVerseTiming> {
        val first = timings.firstOrNull() ?: return timings
        if (opening == null || first.number != 1 || first.endMs == null ||
            opening.firstWordMs >= first.endMs || first.words.firstOrNull()?.startMs?.let { it != opening.firstWordMs } == true) return timings
        return listOf(first.copy(recordingOpening = opening)) + timings.drop(1)
    }
    val qua = quaPublishedTiming(track, timingUrl).map { it.copy(usesQuaTiming = true) }
    if (qua.size == verseCount && qua.all { it.words.isNotEmpty() } &&
        (opening == null || qua.first().words.first().startMs == opening.firstWordMs)) return withOpening(qua)
    val wordTimings = try {
        alignment?.let { mp3QuranPublishedWords(it) }.orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }
    val candidates = if (opening != null && wordTimings.firstOrNull()?.startMs == opening.firstWordMs) listOf(wordTimings, qua) else listOf(qua, wordTimings)
    val bestWords = candidates.filter { it.size == verseCount }
        .maxByOrNull { timings -> timings.count { it.words.isNotEmpty() } }
    if (bestWords != null && bestWords.any { it.words.isNotEmpty() }) {
        // Preserve the opening from the same alignment even when QUA covers more later ayahs.
        val exact = wordTimings.firstOrNull()?.takeIf { opening != null && it.startMs == opening.firstWordMs &&
            it.words.isNotEmpty() && (it.endMs ?: Long.MAX_VALUE) <= (bestWords.getOrNull(1)?.startMs ?: Long.MAX_VALUE) }
        return withOpening(if (exact == null) bestWords else listOf(exact) + bestWords.drop(1))
    }

    val publisher = try {
        mp3QuranVerseTimings(track, timingUrl)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyList()
    }
    return withOpening(if (publisher.size == verseCount) publisher else bestWords ?: publisher)
}

internal fun parseMp3QuranCatalog(response: JSONObject): List<Pair<ListeningReader, Map<String, String>>> =
    response.getJSONArray("reciters").objects().flatMap { reciter ->
        val reciterId = reciter.optInt("id").takeIf { it > 0 } ?: return@flatMap emptyList()
        val name = reciter.text("name") ?: return@flatMap emptyList()
        reciter.optJSONArray("moshaf")?.objects().orEmpty().mapNotNull { edition ->
            val editionId = edition.optInt("id").takeIf { it > 0 } ?: return@mapNotNull null
            val server = httpsListeningUrl(edition.text("server").orEmpty()) ?: return@mapNotNull null
            val chapters = edition.text("surah_list").orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }.chapterIds()
            if (chapters.isEmpty()) return@mapNotNull null
            val detail = edition.text("name")
            val id = "$reciterId.$editionId"
            val portrait = reciter.text("image")?.let(::httpsListeningUrl)
            val urls = chapters.associateWith { server.trimEnd('/') + "/" + it.padStart(3, '0') + ".mp3" }
            ListeningReader("mp3quran.net", "MP3Quran.net", id, name, detail, "$name ${detail.orEmpty()}",
                portraitUrl = portrait, chapterIds = chapters, publisherPersonId = PublishedPersonId("mp3quran.net", reciterId.toString())) to urls
        }
    }.distinctBy { it.first.id }

internal class Way2QuranListeningSource(private val cache: PublicAssetCache) : ListeningSource {
    override val id = "way2quran.com"
    override val name = "Way2Quran.com"
    private val root = "https://way2quran.com/api/public/v1"
    private val editionsBySlug = ConcurrentHashMap<String, List<ListeningReader>>()

    override suspend fun catalog(): ListeningCatalog = coroutineScope {
        suspend fun page(number: Int) = cache.catalog("$root/reciters?pageSize=100&page=$number") {
            JSONObject(it).apply { getJSONObject("pagination"); getJSONArray("data") }
        }
        val first = page(1)
        val count = first.getJSONObject("pagination").getInt("totalPages").coerceIn(1, 25)
        val permits = Semaphore(4)
        val later = (2..count).map { number -> async { permits.withPermit { page(number) } } }.awaitAll()
        val readers = (listOf(first) + later).flatMap { response ->
            response.getJSONArray("data").objects().mapNotNull { row ->
                val slug = row.text("slug")?.takeIf(::validWay2Slug) ?: return@mapNotNull null
                val english = row.text("nameEn")
                val name = row.text("nameAr") ?: english ?: return@mapNotNull null
                val portrait = row.text("photoUrl")?.let(::httpsListeningUrl)
                    ?.takeUnless { it.substringBefore('?').endsWith("/small-logo.png") }
                ListeningReader(id, this@Way2QuranListeningSource.name, slug, name, null,
                    "$name ${english.orEmpty()}", portraitUrl = portrait, needsEditions = true,
                    publishedNames = setOfNotNull(english), publisherPersonId = PublishedPersonId(id, slug))
            }
        }
        ListeningCatalog(emptyList(), readers.distinctBy { it.id })
    }

    override suspend fun editions(reader: ListeningReader): List<ListeningReader> =
        if (reader.needsEditions) editionsForSlug(reader.id).map { it.copy(personKey = reader.personKey) } else listOf(reader)

    override suspend fun availableChapterIds(readerId: String): Set<String> =
        editionsForReaderId(readerId).flatMap { it.chapterIds.orEmpty() }.toSet()

    override suspend fun recording(track: ListeningTrackId): Uri {
        require(track.sourceId == id && track.chapterId.chapterOrdinal() != null)
        val edition = editionsForReaderId(track.readerId).firstOrNull { it.supportsChapter(track.chapterId) }
            ?: throw IOException("لا يتوفر تسجيل لهذه السورة من Way2Quran.")
        val (reader, recitation, style) = edition.id.split('|', limit = 3)
        val path = "$root/audio/${Uri.encode(reader)}/${Uri.encode(recitation)}/${track.chapterId}"
        val url = if (style == "none") path else "$path?style=${Uri.encode(style)}"
        val result = cache.catalog(url, 256 * 1024) { JSONObject(it).getJSONObject("data") }
        return Uri.parse(httpsListeningUrl(result.getString("url")) ?: throw IOException("عنوان التسجيل غير صالح."))
    }

    override suspend fun synchronizedVerses(track: ListeningTrackId, recordingUrl: String): List<ListeningVerseTiming> =
        cache.publishedChapterTimings(track, recordingUrl)

    override suspend fun usesCanonicalText(track: ListeningTrackId): Boolean =
        track.readerId.split('|', limit = 3).getOrNull(1) == "hafs-an-asim"

    private suspend fun editionsForReaderId(readerId: String): List<ListeningReader> {
        val slug = readerId.substringBefore('|')
        val editions = editionsForSlug(slug)
        return if (slug == readerId) editions else editions.filter { it.id == readerId }
    }

    private suspend fun editionsForSlug(slug: String): List<ListeningReader> {
        require(validWay2Slug(slug))
        editionsBySlug[slug]?.let { return it }
        val response = cache.catalog("$root/reciters/${Uri.encode(slug)}") {
            JSONObject(it).getJSONObject("data").apply { getJSONArray("recitations") }
        }
        val english = response.text("nameEn")
        val readerName = response.text("nameAr") ?: response.getString("nameEn")
        val portrait = response.text("photoUrl")?.let(::httpsListeningUrl)
            ?.takeUnless { it.substringBefore('?').endsWith("/small-logo.png") }
        val editions = response.getJSONArray("recitations").objects().mapNotNull { row ->
            val recitation = row.text("slug")?.takeIf(::validWay2Slug) ?: return@mapNotNull null
            val style = row.text("style")?.takeIf(::validWay2Slug) ?: "none"
            val detail = listOfNotNull(row.text("nameAr") ?: row.text("nameEn"), listeningStyle(style.takeUnless { it == "none" }))
                .joinToString(" · ").ifBlank { null }
            val chapters = row.optJSONArray("surahs")?.chapterIds().orEmpty()
            if (chapters.isEmpty()) return@mapNotNull null
            ListeningReader(id, name, "$slug|$recitation|$style", readerName, detail,
                "$readerName ${english.orEmpty()} ${detail.orEmpty()}", portrait, chapters,
                publishedNames = setOfNotNull(english), publisherPersonId = PublishedPersonId(id, slug))
        }.distinctBy { it.id }.sortedWith(compareBy({ !it.id.endsWith("|hafs-an-asim|murattal") }, { -it.chapterIds.orEmpty().size }))
        editionsBySlug[slug] = editions
        return editions
    }

    private fun validWay2Slug(value: String): Boolean = value.length in 1..180 && value.all {
        it in 'a'..'z' || it in '0'..'9' || it in "-'[]()_."
    }
}
