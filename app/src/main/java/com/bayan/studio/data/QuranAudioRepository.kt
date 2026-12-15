package com.bayan.studio.data

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI

data class QuranChapterReciter(val id: Int, val name: String, val style: String?, val riwayah: String?,
    val repeatsWords: Boolean = false, val pageRecitationId: Int? = null,
    val pageAudioChecked: Boolean = false, val pageAudioUnavailableReason: String? = null,
    val sourceExperimental: Boolean = isSourceExperimentalReciter(name),
    val chapterAudioChapters: Set<Int>? = null,
    val chapterAudioUnavailableReason: String? = null,
    val publishedNames: Set<String> = emptySet())
data class QuranAyahReciter(val id: Int, val name: String, val style: String?, val riwayah: String?)
data class QuranWordAudioTiming(val wordIndex: Int, val startMs: Long, val endMs: Long)
data class VerseAudioTiming(val verseKey: String, val startMs: Long, val endMs: Long,
    val words: List<QuranWordAudioTiming>)
data class ChapterAudioInfo(val audioUrl: String, val timestamps: List<VerseAudioTiming>)

/** Quran.com has separate chapter-reciter and ayah-recitation ID namespaces. */
class QuranAudioRepository(context: Context) {
    private companion object {
        val publishedReaders = PublisherRequests<Pair<PublicAssetCache, Long>, List<QuranChapterReciter>>(4)
        val checkedReaders = PublisherRequests<Pair<PublicAssetCache, Long>, List<QuranChapterReciter>>(4)
    }
    private val offlineStore = QuranOfflineStore(context.applicationContext)
    private val publicAssets = PublicAssetCache.from(context.applicationContext)

    internal suspend fun indexJson(path: String, validate: (JSONObject) -> Unit): JSONObject =
        publicJson(path, PublicAsset.INDEX, validate)

    private suspend fun publicJson(path: String, kind: PublicAsset, validate: (JSONObject) -> Unit = {}): JSONObject =
        publicAssets.get(
            QuranRepository.API_BASE + path, kind, 8 * 1024 * 1024, accept = "application/json",
            retained = { if (kind == PublicAsset.CATALOG && publicAssets.isOnline()) null
                else offlineStore.readJson(path)?.toString()?.toByteArray(Charsets.UTF_8) },
        ) { bytes ->
            JSONObject(bytes.toString(Charsets.UTF_8)).apply {
                check(!has("error")) { "تعذر جلب البيانات من Quran.com." }
                validate(this)
            }
        }

    internal suspend fun publishedChapterReciters(): List<QuranChapterReciter> =
        publishedReaders.get(publicAssets to publicAssets.publisherWindow()) { fetchPublishedReaders() }

    private suspend fun fetchPublishedReaders(): List<QuranChapterReciter> = coroutineScope {
        val chapter = async { requestJson("/resources/chapter_reciters?language=ar") }
        val ayah = async {
            try { requestJson("/resources/recitations?language=ar") }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        val website = async {
            try { websiteReciters() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        parseChapterReciters(chapter.await(), ayah.await(), website.await())
    }

    /** Resolve labels for old downloaded pages even before the online catalog is opened. */
    internal suspend fun cachedChapterReciters(): List<QuranChapterReciter> {
        suspend fun catalog(path: String) = publicAssets.cachedJson(QuranRepository.API_BASE + path, PublicAsset.CATALOG)
            ?: offlineStore.readJson(path)
        val chapters = catalog("/resources/chapter_reciters?language=ar") ?: catalog("/resources/chapter_reciters?language=en")
        val website = publicAssets.cachedJson(QURAN_RECITERS_PAGE, PublicAsset.SOURCE_JSON) ?: offlineStore.readJson(QURAN_RECITERS_PAGE)
        if (chapters == null && website == null) return emptyList()
        val ayahs = catalog("/resources/recitations?language=ar")
        return runCatching {
            parseChapterReciters(chapters ?: JSONObject().put("reciters", org.json.JSONArray()), ayahs, website)
        }.getOrDefault(emptyList())
    }

    suspend fun chapterReciters(): List<QuranChapterReciter> =
        checkedReaders.get(publicAssets to publicAssets.publisherWindow()) { checkChapterReaders() }

    private suspend fun checkChapterReaders(): List<QuranChapterReciter> = coroutineScope {
        val readers = publishedChapterReciters()
        val permits = Semaphore(4)
        readers.map { reader -> async {
            // Separate-ayah resources are already verified by identity and style. For every
            // other published variant, inspect its own finite chapter catalog instead of
            // enabling one hard-coded reader or borrowing a same-named recording.
            if (reader.pageRecitationId != null || reader.riwayah != "حفص عن عاصم") reader
            else permits.withPermit {
                try {
                    val chapters = parseRecordedChapterCatalog(withTimeout(25_000L) { requestJson("/chapter_recitations/${reader.id}") })
                    val verified = withTimeout(35_000L) {
                        // A finite audio file alone says nothing about ayah synchronization.
                        // Smaller surahs establish the edition's timing support without loading long recordings.
                        chapters.sortedBy(QuranStructure::ayahCount).any { chapter ->
                            try { timedAyahs(reader.id, chapter).isNotEmpty() }
                            catch (cancel: CancellationException) { throw cancel }
                            catch (_: QuranAudioSourceException) { false }
                        }
                    }
                    reader.copy(pageAudioChecked = true, chapterAudioChapters = chapters.takeIf { verified }.orEmpty(),
                        chapterAudioUnavailableReason = if (verified) null else "لم ينشر القارئ توقيت آيات صالحًا لتسجيلاته.")
                } catch (error: TimeoutCancellationException) {
                    reader.copy(chapterAudioUnavailableReason = "انتهت مهلة التحقق من تسجيلات هذا القارئ. أعد تحميل القرّاء.")
                } catch (error: CancellationException) { throw error }
                catch (error: QuranAudioSourceException) {
                    reader.copy(pageAudioChecked = error.status == 404, chapterAudioChapters = if (error.status == 404) emptySet() else null,
                        chapterAudioUnavailableReason = if (error.status == 404)
                            "لا يتيح اتصال Quran.com الحالي تسجيلًا مع توقيت آيات لهذا القارئ. لن يُستبدل بصوت قارئ آخر."
                        else "تعذّر التحقق من تسجيلات هذا القارئ الآن. أعد تحميل القرّاء.")
                } catch (_: Exception) {
                    reader.copy(chapterAudioUnavailableReason = "تعذّر التحقق من تسجيلات هذا القارئ الآن. أعد تحميل القرّاء.")
                }
            }
        } }.awaitAll()
    }

    internal suspend fun timedAyahs(reciterId: Int, chapter: Int): Set<Int> {
        val audio = chapterAudio(reciterId, chapter)
        return audio.timestamps.mapNotNull { row ->
            val ayah = row.verseKey.substringAfter(':', "").toIntOrNull()
            ayah?.takeIf { row.verseKey == "$chapter:$it" && it in 1..QuranStructure.ayahCount(chapter) && row.endMs > row.startMs }
        }.toSet()
    }

    /** The site's published catalog includes readers not yet exposed by the smaller public API. */
    private suspend fun websiteReciters(): JSONObject = publicAssets.rememberJson(
        QURAN_RECITERS_PAGE,
        refreshable = true,
        validate = { check(it.getJSONArray("reciters").length() > 0) },
    ) {
        // Retain only the derived public list. The website marks the HTML response no-store.
        if (!publicAssets.isOnline()) offlineStore.readJson(QURAN_RECITERS_PAGE)?.let { return@rememberJson it }
        try {
            withTimeout(35_000L) {
                withPublisherResponse(QURAN_RECITERS_PAGE, connectTimeoutMs = 10_000, readTimeoutMs = 20_000, configure = {
                    setRequestProperty("Accept", "text/html")
                    setRequestProperty("Accept-Language", "ar")
                }) { connection, status ->
                    check(status == 200) { "قائمة قرّاء موقع Quran.com غير متاحة الآن." }
                    parseWebsiteReciterCatalog(connection.readPublisherBytes(8 * 1024 * 1024).toString(Charsets.UTF_8))
                }
            }
        } catch (error: TimeoutCancellationException) {
            throw IOException("انتهت مهلة قائمة قرّاء الموقع.", error)
        }
    }

    suspend fun ayahReciters(): List<QuranAyahReciter> =
        parseAyahReciters(requestJson("/resources/recitations?language=ar"))

    suspend fun chapterAudio(reciterId: Int, surahId: Int): ChapterAudioInfo {
        require(reciterId > 0 && surahId in 1..114)
        val data = requestJson("/chapter_recitations/$reciterId/$surahId?segments=true")
        return parseChapterAudio(data)
    }

    /** Load the exact published chapter variant, including readers absent from the older API list. */
    internal suspend fun chapterReciterRecord(reciterId: Int): JSONObject {
        val apiCatalog = requestJson("/resources/chapter_reciters?language=en").getJSONArray("reciters")
        (0 until apiCatalog.length()).map { apiCatalog.getJSONObject(it) }
            .firstOrNull { it.getInt("id") == reciterId }?.let { return it }
        val siteCatalog = websiteReciters().getJSONArray("reciters")
        return (0 until siteCatalog.length()).map { siteCatalog.getJSONObject(it) }
            .firstOrNull { it.getInt("id") == reciterId }
            ?: throw IOException("القارئ المحفوظ غير متاح في فهرس تلاوات المصدر. اختر قارئًا متاحًا.")
    }

    /** Resolves the exact URL returned by Quran.com, never substitutes a different reciter. */
    suspend fun verseAudio(reciterId: Int, surahId: Int, ayah: Int): String {
        require(reciterId > 0 && surahId in 1..114 && ayah in 1..QuranStructure.ayahCount(surahId))
        val key = "$surahId:$ayah"
        val response = requestJson("/recitations/$reciterId/by_ayah/$key")
        val files = response.optJSONArray("audio_files") ?: throw IOException("لم يوفّر Quran.com تلاوة لهذه الآية.")
        val audio = (0 until files.length()).map { files.getJSONObject(it) }.firstOrNull { it.optString("verse_key") == key }
            ?: throw IOException("تلاوة الآية غير متاحة لهذا القارئ الآن. اختر قارئًا آخر أو أعد المحاولة.")
        return resolveQuranAudioUrl(audio.getString("url"))
    }

    internal suspend fun updatedChapterTiming(path: String): JSONObject {
        val chapter = requireNotNull(chapterAudioRequest(path))
        require(chapter.chapter != null)
        return publicAssets.rememberJson(chapter.url, refreshable = true, validate = {
            val audio = it.getJSONObject("audio_file")
            check(audio.getInt("chapter_id") == chapter.chapter)
            audio.getJSONArray("timestamps")
        }) { requestJson(path, currentChapterSource = true) }
    }

    /** Website-only word segments can describe a different performance even at the same chapter URL.
     * The independent content release supplies our word clock. The website may supply missing ayah boundaries. */
    internal suspend fun playbackChapterAudio(reader: Int, chapter: Int): JSONObject {
        val path = "/chapter_recitations/$reader/$chapter?segments=true"
        val release = try { publicAssets.publishedStudioTiming(reader, chapter) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null }
        if (release != null && !hasObsoleteChapterClockSummaries(release)) return release
        val saved = if (publicAssets.isOnline()) null else offlineStore.readJson(path)
        val local = saved?.optJSONObject("audio_file")?.takeUnless(::hasObsoleteChapterClockSummaries)
        if (release == null && local != null && saved?.optBoolean("releasedPlaybackClocks") == true) return local
        val fallback = local ?: updatedChapterTiming(path).getJSONObject("audio_file")
        return withContext(Dispatchers.Default) { playbackAyahFallback(reader, chapter, release, fallback) }
    }

    internal suspend fun requestJson(path: String, currentChapterSource: Boolean = false): JSONObject {
        if (!currentChapterSource) {
            if (path.startsWith("/chapters?")) return indexJson(path) { QuranDataset.chapters(it) }
            if (path.startsWith("/juzs?")) return indexJson(path) { it.getJSONArray("juzs") }
            if (path.startsWith("/resources/")) return publicJson(path, PublicAsset.CATALOG) { document ->
                val key = when (path.substringAfter("/resources/").substringBefore('?')) {
                    "chapter_reciters" -> "reciters"
                    else -> path.substringAfter("/resources/").substringBefore('?')
                }
                check(document.getJSONArray(key).length() > 0)
            }
        }
        if (currentChapterSource) return fetchSourceJson(path, currentChapterSource = true)
        val chapterRequest = chapterAudioRequest(path)
        val mutableAudio = chapterRequest != null || path.startsWith("/recitations/")
        return publicAssets.rememberJson(QuranRepository.API_BASE + path, refreshable = mutableAudio, validate = { response ->
            when {
                chapterRequest?.chapter != null -> {
                    val audio = response.getJSONObject("audio_file")
                    check(audio.getString("audio_url").isNotBlank())
                    resolveQuranAudioUrl(audio.getString("audio_url"))
                    check(!hasObsoleteChapterClockSummaries(audio))
                }
                chapterRequest != null || path.startsWith("/recitations/") -> response.getJSONArray("audio_files")
                path.startsWith("/quran/translations/") -> response.getJSONArray("translations")
                path.startsWith("/verses/") -> check(response.getJSONArray("verses").length() > 0)
                else -> Unit
            }
        }) {
            val saved = if (mutableAudio && publicAssets.isOnline()) null else offlineStore.readJson(path)
            // Old retained v4 summaries can wrap back to the beginning of a recording.
            if (saved != null && (chapterRequest?.chapter == null ||
                    !hasObsoleteChapterClockSummaries(saved.optJSONObject("audio_file")))) {
                saved
            } else {
                fetchSourceJson(path, currentChapterSource = false)
            }
        }
    }

    private suspend fun fetchSourceJson(path: String, currentChapterSource: Boolean): JSONObject {
        try {
            return withTimeout(15 * 60_000L) {
                val chapterRequest = chapterAudioRequest(path)
                suspend fun fetch(address: String) = withPublisherResponse(address, connectTimeoutMs = 15_000,
                    readTimeoutMs = 40_000, configure = {
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Cache-Control", "no-store")
                        if (chapterRequest != null) {
                            setRequestProperty("Origin", "https://quran.com")
                            setRequestProperty("Referer", QURAN_RECITERS_PAGE)
                        }
                    }) { connection, status ->
                    if (status != 200) throw QuranAudioSourceException(status)
                    val bytes = withDownloadBody(connection.bayanContentLength) { body ->
                        connection.readPublisherBytes(32 * 1024 * 1024, body)
                    }
                    JSONObject(bytes.toString(Charsets.UTF_8)).also {
                        check(!it.has("error")) { "تعذر جلب التلاوة المطلوبة من Quran.com." }
                    }
                }
                val parsed = if (currentChapterSource) fetch(checkNotNull(chapterRequest).url) else try {
                    fetch(QuranRepository.API_BASE + path)
                } catch (error: QuranAudioSourceException) {
                    // New readers can appear on the website before the public chapter API.
                    if (error.status != 404 || chapterRequest == null) throw error
                    fetch(chapterRequest.url)
                }
                val chapter = chapterRequest?.chapter
                when {
                    chapter != null && !currentChapterSource && hasObsoleteChapterClockSummaries(parsed.optJSONObject("audio_file")) -> {
                        val replacement = requestJson(path, currentChapterSource = true)
                        requireMatchingChapterRecording(parsed, replacement)
                        replacement
                    }
                    chapter != null && parsed.has("audio_files") -> normalizeWebsiteChapterAudio(parsed, chapter)
                    else -> parsed
                }
            }
        } catch (error: TimeoutCancellationException) {
            throw IOException("انتهت مهلة الاتصال بقراء Quran.com. أعد المحاولة.", error)
        } catch (error: CancellationException) { throw error }
        catch (error: QuranAudioSourceException) { throw error }
        catch (error: Exception) {
            throw IOException(error.message ?: "تعذر تحميل قائمة القراء من Quran.com.", error)
        }
    }
}

internal class QuranAudioSourceException(val status: Int) : IOException("Quran.com غير متاح الآن ($status).")

internal fun playbackAyahFallback(reader: Int, chapter: Int, release: JSONObject?, playback: JSONObject): JSONObject {
    fun matches(audio: JSONObject) = audio.optInt("chapter_id") == chapter &&
        (audio.isNull("reciter_id") || audio.optInt("reciter_id") == reader)
    require(matches(playback) && (release == null || matches(release) &&
        resolveQuranAudioUrl(release.getString("audio_url")) == resolveQuranAudioUrl(playback.getString("audio_url")) &&
        (release.isNull("id") || playback.isNull("id") || release.getLong("id") == playback.getLong("id")))) {
        "تسجيل السورة لا يطابق إصدار توقيت الناشر."
    }
    // A saved general API response may itself have been populated by the website fallback.
    // Only the separately fetched release can attest that independent word intervals were published.
    val released = release?.optJSONArray("timestamps")
    val words = if (released == null) emptyMap() else (0 until released.length()).associate { i ->
        val row = released.getJSONObject(i)
        row.getString("verse_key") to row.optJSONArray("segments")
    }
    val result = JSONObject(playback.toString())
    val rows = result.getJSONArray("timestamps")
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        row.put("segments", words[row.getString("verse_key")] ?: JSONArray())
    }
    return result
}

/** The public content response has its own cache. The general audio cache can contain a website fallback. */
internal suspend fun PublicAssetCache.publishedStudioTiming(reciter: Int, chapter: Int): JSONObject {
    require(reciter > 0 && chapter in 1..114)
    val url = "${QuranRepository.API_BASE}/chapter_recitations/$reciter/$chapter?segments=true"
    return get(url, PublicAsset.CATALOG, 32 * 1024 * 1024, accept = "application/json") { bytes ->
        JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("audio_file").also { audio ->
            require(audio.getInt("chapter_id") == chapter)
            resolveQuranAudioUrl(audio.getString("audio_url"))
            audio.getJSONArray("timestamps")
        }
    }
}

internal data class ChapterAudioRequest(val url: String, val chapter: Int?)

/** A clock-revision fallback may only describe the exact same published recording. */
internal fun requireMatchingChapterRecording(original: JSONObject, replacement: JSONObject) {
    val originalUrl = resolveQuranAudioUrl(original.getJSONObject("audio_file").getString("audio_url"))
    val replacementUrl = resolveQuranAudioUrl(replacement.getJSONObject("audio_file").getString("audio_url"))
    require(originalUrl == replacementUrl) {
        "توقيت المصدر البديل يخص تسجيلًا مختلفًا؛ لن يُربط بالتسجيل المحدد."
    }
}

internal fun hasObsoleteChapterClockSummaries(audio: JSONObject?): Boolean {
    val rows = audio?.optJSONArray("timestamps") ?: return false
    var previousStart = -1L
    for (index in 0 until rows.length()) {
        val row = rows.getJSONObject(index)
        val start = (row.opt("timestamp_from") as? Number)?.toLong() ?: continue
        val end = (row.opt("timestamp_to") as? Number)?.toLong() ?: continue
        val firstPreroll = row.optString("verse_key").substringAfter(':') == "1" && start in -250L..-1L
        if ((!firstPreroll && start < 0) || end < start || (!firstPreroll && start < previousStart)) return true
        previousStart = start.coerceAtLeast(0)
    }
    return false
}

/** The site's current catalog and the legacy API share chapter IDs, not ayah-recitation IDs. */
internal fun chapterAudioRequest(path: String): ChapterAudioRequest? {
    val match = Regex("^/chapter_recitations/(\\d+)(?:/(\\d+))?(?:\\?segments=true)?$").matchEntire(path) ?: return null
    val reciter = match.groupValues[1].toInt()
    val chapter = match.groupValues[2].toIntOrNull()
    require(reciter > 0 && (chapter == null || chapter in 1..114))
    val query = chapter?.let { "?chapter=$it&segments=true" }.orEmpty()
    return ChapterAudioRequest("https://quran.com/api/proxy/content/api/qdc/audio/reciters/$reciter/audio_files$query", chapter)
}

/** Normalize only field names: preserve the current publisher's recording, references and clocks. */
internal fun normalizeWebsiteChapterAudio(data: JSONObject, chapter: Int): JSONObject {
    val files = data.optJSONArray("audio_files") ?: throw IOException("تسجيل السورة غير مكتمل في المصدر.")
    val matches = (0 until files.length()).map { files.getJSONObject(it) }.filter { it.optInt("chapter_id") == chapter }
    require(matches.size == 1 && files.length() == 1) { "استجابة التلاوة لا تطابق السورة المطلوبة." }
    val audio = JSONObject(matches.single().toString())
    resolveQuranAudioUrl(audio.getString("audio_url"))
    audio.put("timestamps", audio.optJSONArray("verse_timings") ?: org.json.JSONArray())
    return JSONObject().put("audio_file", audio)
}

/** The publisher's finite file list is availability metadata, never a substitute for ayah clocks. */
internal fun parseRecordedChapterCatalog(data: JSONObject): Set<Int> {
    val files = data.optJSONArray("audio_files") ?: throw IOException("قائمة تسجيلات السور غير مكتملة.")
    return (0 until files.length()).map { files.getJSONObject(it) }.mapNotNull { audio ->
        // The legacy catalog can contain an orphan asset with no chapter assignment
        // (Ajmy/19 publishes one after its 114 valid recordings). It conveys no
        // chapter availability; every record that declares a chapter stays strict.
        if (audio.isNull("chapter_id")) return@mapNotNull null
        val chapter = audio.getInt("chapter_id")
        require(chapter in 1..114) { "مرجع سورة التسجيل غير صالح." }
        val url = resolveQuranAudioUrl(audio.getString("audio_url"))
        require(!URI(url).path.lowercase().endsWith(".m3u8")) { "مصدر التلاوة بث متواصل وليس تسجيل سورة." }
        chapter
    }.also { require(it.distinct().size == it.size) { "قائمة التسجيلات تحتوي على سورة مكررة." } }.toSet()
}

internal const val QURAN_RECITERS_PAGE = "https://quran.com/ar/reciters"

internal fun parseWebsiteReciterCatalog(html: String): JSONObject {
    val script = Regex("<script\\b[^>]*\\bid=[\"']__NEXT_DATA__[\"'][^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
        .find(html)?.groupValues?.get(1) ?: throw IOException("قائمة القرّاء المنشورة في الموقع غير مكتملة.")
    val records = JSONObject(script).getJSONObject("props").getJSONObject("pageProps").getJSONArray("reciters")
    require(records.length() > 0) { "قائمة قرّاء الموقع فارغة." }
    val ids = mutableSetOf<Int>()
    for (index in 0 until records.length()) {
        val reader = records.getJSONObject(index)
        require(reader.getInt("id") > 0 && ids.add(reader.getInt("id")) && reader.getString("name").isNotBlank()) {
            "تعارض في هوية قارئ من الموقع."
        }
    }
    // Cache the publisher's actual records under the exact page URL, separately from API responses.
    return JSONObject().put("reciters", records)
}

internal fun parseAyahReciters(data: JSONObject): List<QuranAyahReciter> {
    val values = data.optJSONArray("recitations") ?: throw IOException("قائمة قراء الآيات غير مكتملة.")
    return (0 until values.length()).map { values.getJSONObject(it) }.map { value ->
        QuranAyahReciter(value.getInt("id"), value.optJSONObject("translated_name")?.optString("name")
            ?.takeIf { it.isNotBlank() } ?: value.getString("reciter_name"),
            localizedStyle(value.optString("style").takeUnless { it.isBlank() || it == "null" }), null)
    }.distinctBy { it.id }.also { check(it.isNotEmpty()) { "قائمة قراء الآيات فارغة." } }
}

private fun JSONObject.reciterNameFields(): List<String> = listOf(
    optJSONObject("translatedName")?.opt("name"), optJSONObject("translated_name")?.opt("name"),
    opt("name"), opt("reciter_name"),
).filterIsInstance<String>().map(String::trim).filter(String::isNotEmpty).distinct()

internal fun parseChapterReciters(chapters: JSONObject, ayahCatalog: JSONObject?, websiteCatalog: JSONObject? = null): List<QuranChapterReciter> {
    val ayahRecords = ayahCatalog?.optJSONArray("recitations")?.let { values ->
        (0 until values.length()).map { values.getJSONObject(it) }
    }
    val values = chapters.optJSONArray("reciters") ?: throw IOException("قائمة قراء السور غير مكتملة.")
    val website = websiteCatalog?.optJSONArray("reciters")?.let { records ->
        (0 until records.length()).map { records.getJSONObject(it) }
    }.orEmpty().associateBy { it.getInt("id") }
    val api = (0 until values.length()).map { values.getJSONObject(it) }
    val combined = (api + website.values).distinctBy { it.getInt("id") }
    // A different edition can supply a translation only when the full name has one Arabic rendering in this catalog.
    val translations = (website.values + api + ayahRecords.orEmpty()).flatMap { row ->
        val names = row.reciterNameFields().map(::quranReciterBaseName)
        val arabic = names.firstOrNull(reciterArabicLetters::containsMatchIn) ?: return@flatMap emptyList()
        names.filterNot(reciterArabicLetters::containsMatchIn).map { publishedReciterNameKey(it) to arabic }
    }.groupBy({ it.first }, { it.second }).mapValues { (_, names) -> names.distinctBy(::publishedReciterNameKey).singleOrNull() }
    return combined.map { value ->
        val published = website[value.getInt("id")]
        val authoritative = published ?: value
        val original = authoritative.getString("name")
        val provided = (authoritative.reciterNameFields() + value.reciterNameFields()).distinct()
        val aliases = provided.map(::quranReciterBaseName).filter(String::isNotBlank).toSet()
        val translated = provided.firstOrNull(reciterArabicLetters::containsMatchIn)
            ?: aliases.mapNotNull { translations[publishedReciterNameKey(it)] }.distinctBy(::publishedReciterNameKey).singleOrNull()
            ?: provided.first()
        val name = if (original.contains("Streaming", true) && !translated.contains("Streaming", true))
            "$translated · بث مباشر" else translated
        val pageMapping = ayahRecords?.let { runCatching { mapChapterRecitation(value, it) } }
        QuranChapterReciter(value.getInt("id"), name,
            localizedStyle(objectOrString(authoritative, "style") ?: objectOrString(value, "style")),
            (objectOrString(authoritative, "qirat") ?: objectOrString(value, "qirat"))?.let {
                if (it.equals("Hafs", true)) "حفص عن عاصم" else it
            }, repeatsWords = (provided + objectOrString(value, "style").orEmpty())
                .any { it.contains("kids", true) || it.contains("repeat", true) || it.contains("ترديد") || it.contains("أطفال") },
            pageRecitationId = pageMapping?.getOrNull(), pageAudioChecked = ayahRecords != null,
            pageAudioUnavailableReason = if (ayahRecords == null) "لم تتوفر قائمة ملفات الآيات. أعد تحميل القرّاء."
                else pageMapping?.exceptionOrNull()?.message,
            sourceExperimental = publishedExperimentalStatus(authoritative), publishedNames = aliases)
    }.distinctBy { it.id }.also { check(it.isNotEmpty()) { "قائمة قراء السور فارغة." } }
}

internal fun parseChapterAudio(data: JSONObject): ChapterAudioInfo {
    val audio = data.getJSONObject("audio_file")
    val timestamps = audio.optJSONArray("timestamps")
    val timings = if (timestamps == null) emptyList() else (0 until timestamps.length()).map { index ->
        val item = timestamps.getJSONObject(index)
        val segments = item.optJSONArray("segments")
        val words = if (segments == null) emptyList() else (0 until segments.length())
            .map { position -> segments.getJSONArray(position) }.filter { it.length() !in 1..2 }.map { triple ->
            check(triple.length() == 3) { "بيانات توقيت الكلمة غير مكتملة في مصدر التلاوة." }
            QuranWordAudioTiming(triple.getInt(0), triple.getLong(1), triple.getLong(2))
        }
        fun publishedTime(key: String): Long? = (item.opt(key) as? Number)?.let { number ->
            number.toLong().takeIf { number.toDouble().isFinite() && number.toDouble() == it.toDouble() && it >= 0 }
        }
        val start = runCatching { physicalPublishedAyahStart(item.get("timestamp_from"),
            item.getString("verse_key").substringAfter(':').toInt()) }.getOrNull()
        val end = publishedTime("timestamp_to")
        val validAyah = start != null && end != null && end > start
        // Summaries can be absent while the source's full word clocks remain valid.
        // The canonical-text parser performs the complete-coverage check before use.
        val wordClocks = words.filter { it.startMs >= 0 && it.endMs > it.startMs }
        VerseAudioTiming(item.getString("verse_key"), if (validAyah) start!! else wordClocks.minOfOrNull { it.startMs } ?: 0L,
            if (validAyah) end!! else wordClocks.maxOfOrNull { it.endMs } ?: 0L, words)
    }
    return ChapterAudioInfo(resolveQuranAudioUrl(audio.getString("audio_url")), timings)
}

internal fun resolveQuranAudioUrl(value: String): String {
    val clean = value.trim()
    require(clean.isNotEmpty()) { "رابط التلاوة غير صالح." }
    val result = when {
        clean.startsWith("//") -> "https:$clean"
        clean.startsWith("http://") -> "https://" + clean.removePrefix("http://")
        clean.startsWith("https://") -> clean
        clean.contains(":") -> throw IllegalArgumentException("رابط التلاوة غير صالح.")
        else -> "https://verses.quran.com/" + clean.trimStart('/')
    }
    val uri = requireNotNull(publisherHttpsUri(result)) { "رابط التلاوة غير صالح." }
    val host = uri.host.lowercase()
    require(host == "quran.com" || host.endsWith(".quran.com") ||
        host == "qurancdn.com" || host.endsWith(".qurancdn.com") ||
        host == "quranicaudio.com" || host.endsWith(".quranicaudio.com")) { "رابط التلاوة ليس من مصدر Quran.com." }
    return result
}

internal fun normalizeReciterName(value: String): String = value.lowercase().replace("mohamed", "muhammad")
    .replace("khaleel", "khalil").replace("abdul basit", "abdulbaset")
    .replace("abdulbasit", "abdulbaset").replace("streaming", "")
    .replace("shuraim", "shuraym").replace("taniji", "tunaiji")
    .filter { it.isLetterOrDigit() }
private fun objectOrString(value: JSONObject, key: String): String? = when (val item = value.opt(key)) {
    is JSONObject -> item.optString("name").takeIf { it.isNotBlank() }
    is String -> item.takeIf { it.isNotBlank() && it != "null" }
    else -> null
}
private fun localizedStyle(style: String?): String? = when (style?.lowercase()) {
    "murattal" -> "مرتل"
    "mujawwad" -> "مجود"
    "muallim" -> "معلّم"
    "kids repeat" -> "ترديد الأطفال"
    else -> style
}
