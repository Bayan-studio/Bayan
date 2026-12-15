package com.bayan.studio.data

import android.content.Context
import com.bayan.studio.ui.listening.firstRecitedWordStart
import com.bayan.studio.ui.listening.chapterOpeningFromTimestamps
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.Uri
import android.util.AtomicFile
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.*
import com.bayan.studio.ui.listening.ListeningTrackId
import com.bayan.studio.ui.listening.ListeningAyahRange
import com.bayan.studio.ui.listening.httpsListeningUrl
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import android.system.Os
import android.system.ErrnoException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class SourceAudioPage(val key:String,val uri:String,val startMs:Long,val durationMs:Long,
    val preludeEndMs: Long = 0, val istiadhaStartMs: Long = 0, val istiadhaEndMs: Long = 0)

/** A non-scriptural cue on the assembled page. Empty text preserves a source prelude without naming it. */
internal fun StudioProject.preludeAt(timeMs: Long): String? {
    val sourceTime = timeMs - leadInMs
    val page = sourceAudioPages.firstOrNull { sourceTime in it.startMs until (it.startMs + it.preludeEndMs) } ?: return null
    return if (sourceTime - page.startMs in page.istiadhaStartMs until page.istiadhaEndMs) istiadhaText else ""
}
enum class AudioPageOwnership { Project, Rolling, Pinned }
data class QuranAudioPageSpec(val page:Int,val surahId:Int,val startAyah:Int,val endAyah:Int)
data class PreparedQuranAudioPage(val spec:QuranAudioPageSpec,val key:String,val timing:TimedChapter,
    val wordTimedAyahs: Set<Int> = emptySet(), val verifiedOpening: Boolean = false, val containsBasmalah: Boolean? = null)

internal fun televisionOpeningReady(page: PreparedQuranAudioPage): Boolean =
    !page.spec.hasSeparateOpening || page.verifiedOpening

internal val QuranAudioPageSpec.hasSeparateOpening: Boolean
    get() = startAyah == 1 && surahId != 1 && surahId != 9
internal data class PageAudioCacheStatistics(val hits:Long,val preparations:Long)

/** Durable, local-only page recordings built from the exact Quran.com ayah files and their clocks.
 * Rolling television pages cannot delete project or explicitly pinned page packages. */
class QuranPageAudioRepository(context:Context) {
    private val context=context.applicationContext
    private val root=File(this.context.filesDir,"quran-page-audio-v1")
    private val api=QuranAudioRepository(this.context)
    private val offline=QuranOfflineStore(this.context)
    private val studioSources by lazy { StudioSourceAudioResolver(this.context) }
    private val chapterJsonCache=ConcurrentHashMap<String,JSONObject>()
    private var listeningIndexRevision = -1L
    private var listeningIndex = emptyList<StoredPageReference>()
    private data class CheckedPage(val modified: Long, val manifestBytes: Long, val audioBytes: Long, val page: StoredPageReference?)
    private val checkedPages = mutableMapOf<String, CheckedPage>()
    internal fun cacheStatistics(project:StudioProject,spec:QuranAudioPageSpec):PageAudioCacheStatistics {
        val counter=counters[root.absolutePath+"/"+digest(requestName(project,spec))]
        return PageAudioCacheStatistics(counter?.hits?.get() ?: 0L,counter?.preparations?.get() ?: 0L)
    }
    private fun requestName(project:StudioProject,spec:QuranAudioPageSpec,currentClocks:Boolean=true):String {
        val prefix = project.includeBasmalah && spec.hasSeparateOpening
        val edition = project.studioReciter?.let { "external-${it.sourceId}-${digest(it.editionId)}" } ?: project.reciterId
        val publisher = project.studioReciter?.sourceId
        val revision = when {
            currentClocks && project.requireWordTiming -> 14
            currentClocks -> 13
            project.requireWordTiming && spec.startAyah == 1 -> 12
            project.requireWordTiming -> 10
            spec.startAyah == 1 -> 11
            publisher != null && publisher != "alquran.cloud" -> 3
            else -> 2
        }
        return "$edition-${spec.surahId}-${spec.page}-${spec.startAyah}-${spec.endAyah}-$prefix-v$revision"
    }

    suspend fun pages(project:StudioProject,repo:QuranRepository):List<QuranAudioPageSpec> {
        repo.ensureChapter(project.surahId)
        return repo.verses(project.surahId).filter { it.number in project.startAyah..project.endAyah }
            .groupBy { it.page }.map { (page,verses) -> QuranAudioPageSpec(page,project.surahId,verses.first().number,verses.last().number) }
    }

    suspend fun loadPage(project:StudioProject,repo:QuranRepository,spec:QuranAudioPageSpec,
        ownership:AudioPageOwnership=AudioPageOwnership.Project):PreparedQuranAudioPage {
        require(spec.page in 1..604 && spec.surahId==project.surahId && spec.startAyah>=project.startAyah && spec.endAyah<=project.endAyah && spec.endAyah>=spec.startAyah)
        val prefix = project.includeBasmalah && spec.hasSeparateOpening
        val request=requestName(project,spec)
        val previousRequest=requestName(project,spec,currentClocks=false)
        val counter=counters.getOrPut(root.absolutePath+"/"+digest(request)) { CacheCounters() }
        var previousPage:PreparedQuranAudioPage?=null
        suspend fun reuse(prepared:PreparedQuranAudioPage):PreparedQuranAudioPage {
            counter.hits.incrementAndGet()
            if(ownership==AudioPageOwnership.Project) {
                repo.ensureChapter(spec.surahId);persistChapterSource(repo,spec.surahId)
                if(prefix) { repo.ensureChapter(1);persistChapterSource(repo,1) }
            }
            return measuredPage(prepared,project.splitAtSilence)
        }
        return try { requestLocks.getOrPut(request) { Mutex() }.withLock {
            val strictReader = project.studioReciter ?: StudioReciter("quran.com", project.reciterId.toString(), "Quran.com")
            val currentSources = linkedMapOf<Int, StudioSourceAudio>()
            if (project.requireWordTiming) {
                val ranges = buildMap {
                    if (prefix) put(1, 1..1)
                    put(spec.surahId, spec.startAyah..spec.endAyah)
                }
                for ((chapter, range) in ranges) {
                    repo.ensureChapter(chapter)
                    val verses = repo.verses(chapter).filter { it.number in range }
                    val counts = verses.associate { it.number to it.publisherTokens().size }
                    val source = studioSources.resolve(strictReader, chapter, range, counts)
                    val timings = when (source) {
                        is StudioSourceAudio.VerseFiles -> source.timings
                        is StudioSourceAudio.ChapterFile -> source.timings
                    }
                    if (!completeVerseClocks(verses, timings)) throw IOException(missingStudioWords)
                    currentSources[chapter] = source
                }
            } else if (spec.startAyah == 1 && project.studioReciter != null && PublicAssetCache.from(context).isOnline()) {
                // Recheck the exact external recording before reusing an opening assembled under older annotations.
                try {
                    currentSources[spec.surahId] = studioSources.resolve(strictReader, spec.surahId, 1..spec.endAyah)
                } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { }
            }
            val publisherProof = currentSources.takeIf { it.isNotEmpty() }?.entries?.joinToString("|") { (chapter, source) ->
                val revision = if (source is StudioSourceAudio.ChapterFile && source.revision.isEmpty())
                    digest(source.origin + "\n" + source.timings.joinToString("\n")) else source.proof()
                "$chapter:$revision"
            }?.let(::digest)
            cached(request,project,spec,ownership,publisherProof)?.let { prepared ->
                return@withLock reuse(prepared)
            }
            if (previousRequest != request && !project.requireWordTiming) {
                // Exact publisher clocks can upgrade a previously prepared external page.
                // Its locally owned copy remains available during offline editing and failures.
                val legacy = cached(previousRequest,project,spec,ownership)
                previousPage = legacy
                val hasNetwork = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
                if (legacy != null && !hasNetwork) {
                    return@withLock reuse(legacy)
                }
            }
            counter.preparations.incrementAndGet()
            repo.ensureChapter(spec.surahId)
            if(prefix)repo.ensureChapter(1)
            val verses=buildList {
                if(prefix)add(repo.verse(1,1))
                addAll(repo.verses(spec.surahId).filter { it.number in spec.startAyah..spec.endAyah })
            }
            val external = project.studioReciter
            val staging=withContext(Dispatchers.IO) { File(root,".pending-${UUID.randomUUID()}").also { check(it.mkdirs()) } }
            try {
                val body = if (prefix) verses.drop(1) else verses
                suspend fun stored(group: List<Verse>): List<AyahInput>? {
                    if (group.isEmpty()) return emptyList()
                    if (group.first().surahId in currentSources) return null
                    // Let an old request upgrade to its publisher's latest clocks while online.
                    if (previousPage == null) storedPageInputs(project, group, staging)?.let { return it }
                    if (external != null) return null
                    return retainedSlice(project.reciterId, group.first().surahId, group.first().number,
                        group.last().number, repo)?.takeIf { !project.requireWordTiming || it.hasFullWordTiming(group) }?.let(::listOf)
                }
                val opening = if (prefix) verses.take(1) else emptyList()
                val savedPrefix = stored(opening)
                val savedBody = stored(body)
                val needsNativeSource = external == null && (savedPrefix == null || savedBody == null)
                val mapped = if (needsNativeSource && !project.requireWordTiming) mappedRecitation(project.reciterId) else null
                val recitation = mapped ?: project.reciterId
                suspend fun fetch(group: List<Verse>, name: String): List<AyahInput> {
                    if (project.requireWordTiming) return externalPageInputs(strictReader, group, staging, name, true, currentSources[group.first().surahId])
                    if (external != null) return externalPageInputs(external, group, staging, name, confirmed = currentSources[group.first().surahId])
                    if (mapped != null) return nativeVerseInputs(recitation, group, staging, name)
                    return chapterFallbackInputs(project, spec, repo, staging, prefix = name == "prefix", includePage = name != "prefix")
                }
                val bodyInputs = savedBody ?: fetch(body, "page")
                val inputs = if (spec.startAyah > 1) bodyInputs else prepareOpeningInputs(
                    bodyInputs, spec, prefix, project.requireWordTiming, opening.firstOrNull()
                ) { (savedPrefix ?: fetch(opening, "prefix")).first() }
                val revision=digest(inputs.joinToString("|") { it.record.toString() } + publisherProof.orEmpty())
                val key=digest("$request|$revision")
                val output=File(staging,"audio.m4a")
                val clips=join(inputs,output)
                val clipDurations=clips.map { it.durationMs }
                val joinedDuration=clipDurations.sum()
                val pageDuration=audioDuration(output)
                check(pageDuration+250>=joinedDuration) { "لم يكتمل صوت الصفحة المحلي." }
                var cursor=0L
                val verseStarts = JSONObject()
                val wordTimedAyahs = mutableSetOf<Int>()
                var preludeEnd = 0L
                var istiadhaStart = 0L
                var istiadhaEnd = 0L
                val words=inputs.flatMapIndexed { index,input ->
                    if (input.record.optString("source") == "opening-prelude") {
                        preludeEnd = clipDurations[index]
                        val info = input.opening
                        if (info?.istiadhaEndMs != null) {
                            istiadhaStart = (info.istiadhaStartMs - input.offsetMs).coerceIn(0, preludeEnd)
                            istiadhaEnd = (info.istiadhaEndMs - input.offsetMs).coerceIn(istiadhaStart, preludeEnd)
                        }
                        cursor += clipDurations[index]
                        return@flatMapIndexed emptyList<TimedWord>()
                    }
                    // Independent ayah files have a real sample duration after gapless decoding.
                    // Keep published word segments; only the whole-file fallback uses that duration.
                    val sourceWords=if(input.isChapterSlice) input.words
                        else parseAyahAudioWords(input.verse,input.record,clipDurations[index])
                    val physicalEnd=clips[index].physicalEndMs?.plus(input.offsetMs)
                    val sections = sourceWords.groupBy { it.ayahNumber }
                    sections.forEach { (ayah, occurrences) ->
                        val sourceVerse = verses.first { it.surahId == input.verse.surahId && it.number == ayah }
                        val certain = input.hasFullWordTiming(listOf(sourceVerse), occurrences, clipDurations[index])
                        if (project.requireWordTiming && !certain) throw IOException("$missingStudioWords (${sourceVerse.surahId}:$ayah)")
                        if (certain) wordTimedAyahs += if (input.basmalah) 0 else ayah
                    }
                    val boundedWords=if(physicalEnd==null)sourceWords else sourceWords.map { word ->
                        val end=minOf(word.endMs,physicalEnd)
                        check(end>word.startMs) { "توقيت كلمة المصدر يتجاوز نهاية التسجيل الفعلية؛ لن تُخفى كلمة أو يُضاف صوت غير موجود." }
                        word.copy(endMs=end)
                    }
                    val mapped=boundedWords.map { word -> word.copy(surahId=project.surahId,
                        ayahNumber=if(input.basmalah)0 else word.ayahNumber,isVerseEnd=if(input.basmalah)false else word.isVerseEnd,
                        startMs=word.startMs-input.offsetMs+cursor,endMs=word.endMs-input.offsetMs+cursor) }
                    if (index == 0 && spec.startAyah == 1 && !input.basmalah) {
                        // With ayah-only timestamps there may be no safe cut, yet the original
                        // recording starts before ayah one. Keep scripture off that interval.
                        preludeEnd = mapped.filter { it.ayahNumber == 1 }.minOfOrNull { it.startMs } ?: 0L
                    }
                    if (!input.basmalah) {
                        if (!input.isChapterSlice) verseStarts.put(input.verse.number.toString(), cursor)
                        else {
                            val clocks = input.record.optJSONArray("clocks") ?: input.record.optJSONArray("timestamps")
                            if (clocks != null) for (i in 0 until clocks.length()) {
                                val row = clocks.getJSONObject(i)
                                val ayah = row.optString("verse_key").substringAfter(':').toIntOrNull() ?: row.optInt("ayah")
                                if (ayah !in spec.startAyah..spec.endAyah) continue
                                val start = runCatching { physicalPublishedAyahStart(row.opt("timestamp_from") ?: row.get("startMs"), ayah) }.getOrNull()
                                if (start != null) verseStarts.put(ayah.toString(), cursor + (start - input.offsetMs).coerceIn(0L, clipDurations[index]))
                            }
                        }
                    }
                    cursor+=clipDurations[index];mapped
                }
                val source=if(inputs.any { it.record.optString("timingSource")=="quran-mixed-api" || isAyahTimedFrame(StudioFrame(words=it.words,startMs=it.offsetMs,endMs=it.endMs)) })"quran-mixed-api" else "quran-api"
                val usesQuaTiming = inputs.any { it.record.optBoolean("usesQuaTiming") }
                val meta=JSONObject().put("version",1).put("key",key).put("request",request).put("revision",revision)
                    .put("releasedPlaybackClocks", true)
                    .put("verifiedOpening", prefix)
                    .put("containsBasmalah", when {
                        inputs.any { it.basmalah } -> true
                        spec.hasSeparateOpening && !prefix && bodyInputs.first().opening?.let {
                            it.hasBasmalah == true && it.basmalahReplacement(it.firstWordMs) != null } == true -> false
                        else -> bodyInputs.first().opening?.hasBasmalah
                    })
                    .put("preludeEnd", preludeEnd).put("istiadhaStart", istiadhaStart).put("istiadhaEnd", istiadhaEnd)
                    .put("reciter",project.reciterId).put("recitation",recitation).put("page",spec.page).put("surah",spec.surahId)
                    .put("first",spec.startAyah).put("last",spec.endAyah).put("source",source).put("durationMs",pageDuration)
                    .put("usesQuaTiming", usesQuaTiming)
                    .put("wordTimedAyahs", JSONArray(wordTimedAyahs.toList()))
                    .put("publisherProof", publisherProof)
                    .put("studioReciter", project.studioReciter?.toJson()).put("readerName", project.studioReciter?.name ?: project.reciterDisplayName)
                    .put("verseStarts", verseStarts)
                    .put("audioBytes",output.length()).put("owners",JSONArray().put(ownership.name))
                    .put("words",JSONArray().apply { words.forEach { word -> put(JSONObject().put("surah",word.surahId).put("ayah",word.ayahNumber)
                        .put("word",word.wordIndex).put("text",word.text).put("start",word.startMs).put("end",word.endMs).put("verseEnd",word.isVerseEnd)) } })
                    .put("sourceRecords",JSONArray().apply { inputs.forEach { put(it.record) } })
                withContext(Dispatchers.IO) {
                    staging.listFiles().orEmpty().filter { it != output }.forEach { check(it.delete()) }
                    File(staging,"manifest.json").writeText(meta.toString())
                    currentCoroutineContext().ensureActive()
                    storeLock.withLock {
                        val target=File(root,key)
                        if(target.exists()) {
                            val oldMeta=readMeta(target)
                            if(readPage(target)!=null) {
                                val merged=owners(checkNotNull(oldMeta))+ownership.name
                                writeMeta(target,oldMeta.put("owners",JSONArray(merged.toList())))
                                staging.deleteRecursively()
                            } else {
                                val protections=runCatching { owners(checkNotNull(oldMeta)) }.getOrDefault(setOf(AudioPageOwnership.Project.name))
                                File(staging,"manifest.json").writeText(meta.put("owners",JSONArray((protections+ownership.name).toList())).toString())
                                val old=File(root,".old-${UUID.randomUUID()}")
                                check(target.renameTo(old))
                                if(!staging.renameTo(target)) { old.renameTo(target);error("تعذّر حفظ صفحة التلاوة.") }
                                old.deleteRecursively()
                            }
                        } else check(staging.renameTo(target))
                        val index=cacheIndex();index[digest(request)]=key;writeIndex(index)
                        if (ownership != AudioPageOwnership.Rolling) DeviceRecordingChanges.changed()
                    }
                }
                if(ownership==AudioPageOwnership.Project) { persistChapterSource(repo,spec.surahId);if(prefix)persistChapterSource(repo,1) }
                measuredPage(checkNotNull(restore(key)),project.splitAtSilence)
            } finally { withContext(NonCancellable+Dispatchers.IO) { staging.deleteRecursively() } }
        } } catch(cancel:CancellationException) { throw cancel }
        catch(error:Exception) {
            previousPage?.let { return reuse(it) }
            if(error is IOException && error.message?.any { it in '\u0600'..'\u06ff' }==true)throw error
            throw IOException("تعذّر تجهيز صفحة التلاوة محليًا. تحقق من المصدر وأعد المحاولة.",error)
        }
    }

    suspend fun restore(key:String):PreparedQuranAudioPage? = withContext(Dispatchers.IO) {
        if(!key.matches(Regex("[a-f0-9]{64}")))return@withContext null
        storeLock.withLock { readPage(File(root,key)) }
    }

    private suspend fun storedPageInputs(project: StudioProject, verses: List<Verse>, staging: File): List<AyahInput>? {
        val chapter = verses.first().surahId
        val edition = project.studioReciter
        val range = ListeningAyahRange(verses.first().number, verses.last().number)
        val track = ListeningTrackId(edition?.sourceId ?: "quran.com", edition?.editionId ?: project.reciterId.toString(),
            chapter.toString(), range)
        val saved = listeningRecording(track, staging, project.requireWordTiming) ?: return null
        val canonical = verses.associateBy { it.number }
        return saved.parts.map { part ->
            if (part.verses.any { verse -> canonical[verse.timing.number]?.let { it.publisherTokens() } != verse.words }) return null
            val file = File(checkNotNull(part.uri.path))
            val first = canonical.getValue(part.verses.first().timing.number)
            val clocks = JSONArray().apply { part.verses.forEach { verse ->
                put(JSONObject().put("ayah", verse.timing.number).put("startMs", part.startMs + verse.timing.startMs))
            } }
            val opening = part.verses.first().timing.recordingOpening
            val record = JSONObject().put("source", "stored-page").put("key", file.nameWithoutExtension.removePrefix("shared-"))
                .put("sourceOpeningStart", part.startMs).put("recordingOpening", opening?.shift(part.startMs)?.toJson())
                .put("openingBoundary", firstRecitedWordStart(part.verses.first().timing)?.plus(part.startMs))
                .put("offsetMs", part.startMs).put("endMs", part.endMs).put("clocks", clocks)
                .put("usesQuaTiming", part.verses.any { it.timing.usesQuaTiming })
                .put("wordTimedAyahs", JSONArray(part.wordTimedAyahs.toList()))
                .put("timingSource", if (part.verses.any { !it.hasWordTiming }) "quran-mixed-api" else "quran-api")
            AyahInput(first, record, file, part.startMs, part.endMs, part.sourceWords)
        }
    }

    private suspend fun nativeVerseInputs(recitation: Int, verses: List<Verse>, staging: File, name: String): List<AyahInput> =
        coroutineScope {
            val permits = Semaphore(3)
            verses.map { verse -> async { permits.withPermit {
                val reference = "${verse.surahId}:${verse.number}"
                val path = "/recitations/$recitation/by_ayah/$reference?fields=segments,duration"
                val files = api.requestJson(path).getJSONArray("audio_files")
                val record = (0 until files.length()).map { files.getJSONObject(it) }.single { it.getString("verse_key") == reference }
                val local = File(staging, "$name-${verse.number}.mp3")
                download(resolveQuranAudioUrl(record.getString("url")), local)
                val duration = audioDuration(local)
                AyahInput(verse, record, local, 0, duration, parseAyahAudioWords(verse, record, duration))
            } } }.awaitAll()
        }

    internal suspend fun listeningInventory(): List<StoredPageCoverage> = withContext(Dispatchers.IO) {
        storeLock.withLock { storedPageCoverage(retainedListeningIndex()) }
    }

    internal suspend fun retainedDevicePages(): List<StoredPageReference> = withContext(Dispatchers.IO) {
        storeLock.withLock { retainedListeningIndex().toList() }
    }

    internal suspend fun listeningRecording(track: ListeningTrackId, snapshot: File? = null, requireWordTiming: Boolean = false): StoredPagePlayback? = withContext(Dispatchers.IO) {
        val chapter = track.chapterId.toIntOrNull()?.takeIf { it in 1..114 } ?: return@withContext null
        val range = track.ayahs?.let { it.first..it.last } ?: 1..QuranStructure.ayahCount(chapter)
        if (range.last > QuranStructure.ayahCount(chapter)) return@withContext null
        val external = externalEditionKey(track.sourceId, track.readerId)
        storeLock.withLock {
            val editionPages = retainedListeningIndex().filter { it.sourceId == track.sourceId &&
                (it.editionKey == external || track.sourceId == "quran.com" && it.editionKey == track.readerId) }
            val pages = editionPages.filter { it.chapter == chapter }
            val parts = mutableListOf<StoredPagePart>()
            var next = range.first
            while (next <= range.last) {
                val candidates = pages.filter { next in it.range }
                    .sortedWith(compareByDescending<StoredPageReference> { it.currentClocks }.thenByDescending { minOf(it.range.last, range.last) }
                        .thenByDescending { it.range.first == next }.thenBy { it.range.last - it.range.first })
                val part = candidates.firstNotNullOfOrNull { ref ->
                    val directory = File(root, ref.key)
                    val meta = readMeta(directory) ?: return@firstNotNullOfOrNull null
                    val owners = owners(meta)
                    if (AudioPageOwnership.Project.name !in owners && AudioPageOwnership.Pinned.name !in owners) return@firstNotNullOfOrNull null
                    val starts = meta.optJSONObject("verseStarts")
                    val boundaries = starts?.keys()?.asSequence()?.mapNotNull { key ->
                        key.toIntOrNull()?.let { it to starts.getLong(key) }
                    }?.toMap().orEmpty()
                    val prepared = readPage(directory, meta) ?: return@firstNotNullOfOrNull null
                    val bound = minOf(range.last, ref.range.last)
                    val end = if (requireWordTiming) (next..bound).firstOrNull { it !in prepared.wordTimedAyahs }?.minus(1) ?: bound else bound
                    prepared.listeningPart(next..end, parts.size, boundaries)
                } ?: (if (chapter == 1 && range == 1..1) storedOpening(editionPages, requireWordTiming) else null) ?: return@withLock null
                parts += part
                next = part.verses.last().timing.number + 1
            }
            if (snapshot == null) StoredPagePlayback(parts) else StoredPagePlayback(parts.map { part ->
                // Keep the input alive if another screen removes the source download during encoding.
                val source = File(checkNotNull(part.uri.path))
                val copy = File(snapshot, "shared-${source.parentFile!!.name}.m4a")
                if (!copy.isFile) {
                    try { Os.link(source.absolutePath, copy.absolutePath) }
                    catch (_: ErrnoException) { source.copyTo(copy) }
                }
                part.copy(uri = Uri.fromFile(copy))
            })
        }
    }

    /** An older page may own the same edition's Al-Fatihah 1:1 as its separate opening clip. */
    private fun storedOpening(pages: List<StoredPageReference>, requireWordTiming: Boolean): StoredPagePart? = pages.asSequence()
        .filter { it.range.first == 1 && it.chapter !in setOf(1, 9) }
        .firstNotNullOfOrNull { ref ->
            val directory = File(root, ref.key)
            val meta = readMeta(directory) ?: return@firstNotNullOfOrNull null
            val records = meta.optJSONArray("sourceRecords")
            if (records != null && (0 until records.length()).any { records.optJSONObject(it)?.optString("source") == "embedded-basmalah" })
                return@firstNotNullOfOrNull null
            val boundary = meta.optJSONObject("verseStarts")?.optLong("1", -1L)?.takeIf { it > 0 }
                ?: return@firstNotNullOfOrNull null
            val page = readPage(directory, meta) ?: return@firstNotNullOfOrNull null
            if (requireWordTiming && 0 !in page.wordTimedAyahs) return@firstNotNullOfOrNull null
            val prefix = page.timing.words.filter { it.ayahNumber == 0 }
            if (prefix.isEmpty() || boundary > page.timing.durationMs || prefix.any { it.endMs > boundary }) return@firstNotNullOfOrNull null
            val lastWord = prefix.maxOf { it.wordIndex }
            val recording = page.timing.copy(durationMs = boundary, words = prefix.map {
                it.copy(surahId = 1, ayahNumber = 1, isVerseEnd = it.wordIndex == lastWord)
            }, sourcePages = emptyList(), usesQuaTiming = records?.optJSONObject(0)?.optBoolean("usesQuaTiming") == true)
            val start = prefix.minOf { it.startMs }
            page.copy(spec = QuranAudioPageSpec(1, 1, 1, 1), timing = recording,
                wordTimedAyahs = if (0 in page.wordTimedAyahs) setOf(1) else emptySet(), containsBasmalah = false)
                .listeningPart(1..1, 0, mapOf(1 to start), clipStartMs = start)
        }

    /** Snapshot only durable page identities. An old external request contains its exact edition hash. */
    private fun retainedListeningIndex(): List<StoredPageReference> {
        val revision = DeviceRecordingChanges.revision.value
        if (listeningIndexRevision == revision) return listeningIndex
        val projectReaders by lazy {
            AppPreferences(context).projects().mapNotNull { it.studioReciter }
                .associateBy { externalEditionKey(it.sourceId, it.editionId) }
        }
        cacheIndex() // Also recovers an interrupted page replacement before scanning.
        val directories = root.listFiles().orEmpty().filter { it.name.matches(pageKeyPattern) }
        checkedPages.keys.retainAll(directories.mapTo(mutableSetOf()) { it.name })
        listeningIndex = directories.mapNotNull { directory ->
            val manifest = File(directory, "manifest.json")
            val modified = manifest.lastModified()
            val manifestBytes = manifest.length()
            val audioBytes = File(directory, "audio.m4a").length()
            val cached = checkedPages[directory.name]
            if (cached != null && cached.modified == modified && cached.manifestBytes == manifestBytes && cached.audioBytes == audioBytes &&
                cached.page?.let { it.readerId != null } != false) return@mapNotNull cached.page
            val page = runCatching {
                val meta = readMeta(directory) ?: return@runCatching null
                val owners = owners(meta)
                if (AudioPageOwnership.Project.name !in owners && AudioPageOwnership.Pinned.name !in owners) return@runCatching null
                val prepared = readPage(directory, meta) ?: return@runCatching null
                val spec = prepared.spec
                val range = spec.startAyah..spec.endAyah
                if (spec.surahId !in 1..114 || range.isEmpty() || range.first < 1 || range.last > QuranStructure.ayahCount(spec.surahId)) return@runCatching null
                if (prepared.listeningPart(range, 0, emptyMap()) == null) return@runCatching null
                val request = meta.getString("request")
                val suffix = "-${spec.surahId}-${spec.page}-${range.first}-${range.last}-"
                val editionKey = request.substringBeforeLast(suffix)
                if (!request.removePrefix(editionKey + suffix).matches(requestFlagsPattern)) return@runCatching null
                val external = externalEditionPattern.matchEntire(editionKey)
                val embedded = meta.optJSONObject("studioReciter")?.let(StudioReciter::fromJson)
                val edition = embedded ?: external?.let { projectReaders[editionKey] }
                if (edition != null && externalEditionKey(edition.sourceId, edition.editionId) != editionKey) return@runCatching null
                if (external == null && editionKey != meta.getInt("reciter").toString()) return@runCatching null
                StoredPageReference(prepared.key, external?.groupValues?.get(1) ?: "quran.com", editionKey,
                    if (external == null) editionKey else edition?.editionId,
                    edition?.name ?: meta.optString("readerName").takeIf(String::isNotBlank), spec.surahId, range, meta.getLong("audioBytes"),
                    projectOwned = AudioPageOwnership.Project.name in owners, pinned = AudioPageOwnership.Pinned.name in owners,
                    currentClocks = meta.optBoolean("releasedPlaybackClocks"))
            }.getOrNull()
            checkedPages[directory.name] = CheckedPage(modified, manifestBytes, audioBytes, page)
            page
        }
        listeningIndexRevision = revision
        return listeningIndex
    }
    private suspend fun measuredPage(page:PreparedQuranAudioPage,enabled:Boolean):PreparedQuranAudioPage {
        if(!enabled || page.timing.measuredSilenceAnalyzed)return page
        val gaps=com.bayan.studio.studio.QuranSilenceAnalyzer(context).analyzeSource(page.timing.audioUri,0,page.timing.durationMs,page.timing.words)
        withContext(Dispatchers.IO) { storeLock.withLock {
            val directory=File(root,page.key);val meta=readMeta(directory) ?: error("تعذّر حفظ قياس الصفحة.")
            meta.put("measuredSilenceAnalyzed",true).put("measuredSilenceGaps",JSONArray().apply { gaps.forEach {
                put(JSONObject().put("index",it.beforeWordIndex).put("start",it.startMs).put("end",it.endMs))
            } })
            writeMeta(directory,meta)
        } }
        return page.copy(timing=page.timing.copy(measuredSilenceGaps=gaps,measuredSilenceAnalyzed=true))
    }
    suspend fun pin(key:String) { addOwner(key,AudioPageOwnership.Pinned) }
    suspend fun pageBytes(key:String):Long = withContext(Dispatchers.IO) {
        require(key.matches(Regex("[a-f0-9]{64}")))
        storeLock.withLock { File(root,key).walkTopDown().filter { it.isFile }.sumOf { it.length() } }
    }
    suspend fun releasePinned(key:String) = withContext(Dispatchers.IO) {
        require(key.matches(Regex("[a-f0-9]{64}")))
        storeLock.withLock {
            val directory=File(root,key);val meta=readMeta(directory) ?: return@withLock
            val remaining=owners(meta)-AudioPageOwnership.Pinned.name
            if(remaining.isEmpty()) {
                directory.deleteRecursively()
                val index=cacheIndex();index.entries.removeAll { it.value==key };writeIndex(index)
            } else writeMeta(directory,meta.put("owners",JSONArray(remaining.toList())))
            DeviceRecordingChanges.changed()
        }
    }
    suspend fun releaseRollingBefore(retainedKeys:Set<String>,isCurrent:()->Boolean={true}) = withContext(Dispatchers.IO) {
        require(retainedKeys.size<=5 && retainedKeys.all { it.matches(Regex("[a-f0-9]{64}")) })
        storeLock.withLock { if(!isCurrent())return@withLock
            val removed=mutableSetOf<String>()
            root.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[a-f0-9]{64}")) }.forEach { directory ->
            val meta=readMeta(directory) ?: return@forEach
            if(directory.name !in retainedKeys && owners(meta)==setOf(AudioPageOwnership.Rolling.name) && directory.deleteRecursively())removed+=directory.name
        }
            if(removed.isNotEmpty()) { val index=cacheIndex();index.entries.removeAll { it.value in removed };writeIndex(index) }
        }
    }

    private suspend fun cached(request:String,project:StudioProject,spec:QuranAudioPageSpec,owner:AudioPageOwnership,
        publisherProof: String? = null):PreparedQuranAudioPage? = withContext(Dispatchers.IO) {
        storeLock.withLock {
            val reciter=project.reciterId
            val index=cacheIndex();val requestKey=digest(request)
            val key=index[requestKey] ?: return@withLock null
            val directory=File(root,key);val meta=readMeta(directory)
            if (publisherProof != null && meta?.optString("publisherProof") != publisherProof) return@withLock null
            val matches=runCatching { meta!=null && meta.getString("request")==request && meta.getInt("reciter")==reciter &&
                meta.getInt("page")==spec.page && meta.getInt("surah")==spec.surahId && meta.getInt("first")==spec.startAyah && meta.getInt("last")==spec.endAyah }.getOrDefault(false)
            val page=if(matches)readPage(directory) else null
            if(page!=null && meta!=null && retainedCacheNeedsUpgrade(meta,reciter))return@withLock null
            if(page==null) { index.remove(requestKey);writeIndex(index) }
            else if(meta!=null) {
                // Promotion must share the lookup lock: rolling cleanup cannot remove a page
                // between verifying its files and giving a project or downloaded cycle ownership.
                val newOwner = owner.name !in owners(meta)
                val reader = project.studioReciter
                val addIdentity = reader != null && !meta.has("studioReciter")
                val name = reader?.name ?: project.reciterDisplayName
                val addName = name.isNotBlank() && meta.optString("readerName").isBlank()
                if (newOwner || addIdentity || addName) {
                    if (newOwner) meta.put("owners", JSONArray((owners(meta) + owner.name).toList()))
                    if (addIdentity) meta.put("studioReciter", reader?.toJson())
                    if (addName) meta.put("readerName", name)
                    writeMeta(directory, meta)
                    if (owner != AudioPageOwnership.Rolling) DeviceRecordingChanges.changed()
                }
            }
            page
        }
    }

    /** Ordinary full-ayah v2 pages remain valid. Upgrade only old word-trimmed retained slices
     * while their complete local recording/timing/text packages are available for offline rebuilding. */
    private suspend fun retainedCacheNeedsUpgrade(meta:JSONObject,reciter:Int):Boolean {
        val records=meta.optJSONArray("sourceRecords") ?: return false
        return (0 until records.length()).map { records.getJSONObject(it) }.any { record ->
            if(record.optString("source")!="retained-chapter")return@any false
            if(hasObsoleteChapterClockSummaries(record))return@any true
            if(record.optInt("retainedClipVersion",0)>=3)return@any false
            val surah=record.optString("verse_key").substringBefore(':').toIntOrNull() ?: return@any false
            offline.audioFile(reciter,surah)!=null &&
                offline.readJson("/chapter_recitations/$reciter/$surah?segments=true")!=null &&
                offline.readJson("/verses/by_chapter/$surah?words=true&word_fields=text_uthmani&per_page=300")!=null
        }
    }

    /** Use the official chapter recording when a published reader has no separate ayah ID. */
    private suspend fun chapterFallbackInputs(project:StudioProject,spec:QuranAudioPageSpec,repo:QuranRepository,
        staging:File,prefix:Boolean,includePage:Boolean):List<AyahInput> = coroutineScope {
        val ranges=buildList {
            if(prefix)add(Triple(1,1,1))
            if(includePage)add(Triple(spec.surahId,spec.startAyah,spec.endAyah))
        }
        ranges.map { (surah,first,last) -> async {
            try {
            repo.ensureChapter(surah)
            val audio=api.playbackChapterAudio(project.reciterId,surah)
            val words=chapterSourceJson("/verses/by_chapter/$surah?words=true&word_fields=text_uthmani&per_page=300")
            val file=chapterRecording(project.reciterId,surah,audio.getString("audio_url"))
            val selected=repo.verses(surah).filter { it.number in first..last }
            check(selected.size==last-first+1) { "نص آيات التسجيل المنشور غير مكتمل." }
            val sliceProject=project.copy(surahId=surah,startAyah=first,endAyah=last,includeBasmalah=false)
            val recordingDuration=audioDuration(file)
            val timed=withContext(Dispatchers.Default) { parseTimedChapter(sliceProject,selected,audio,words,Uri.fromFile(file).toString(),recordingDuration) }
            val window=withPublishedAudioWindow(timed,audio,first,last,recordingDuration)
            val record=JSONObject().put("verse_key","$surah:$first-$last").put("source","retained-chapter")
                .put("timingSource",timed.source).put("retainedClipVersion",3)
                .put("throughRecordingEnd", last == QuranStructure.ayahCount(surah))
                .put("url",audio.getString("audio_url")).put("offsetMs",window.offsetMs).put("durationMs",window.durationMs)
                .put("timestamps",audio.optJSONArray("timestamps") ?: JSONArray())
            if (first == 1) chapterOpeningFromTimestamps(audio, surah)?.let {
                record.put("recordingOpening", it.toJson()).put("openingBoundary", it.firstWordMs)
            }
            AyahInput(selected.first(),record,file,window.offsetMs,window.offsetMs+window.durationMs,
                window.words.map { it.copy(startMs=it.startMs+window.offsetMs,endMs=it.endMs+window.offsetMs) })
            } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {
                if(prefix && surah==1 && first==1 && last==1) throw IOException(
                    "تعذّر تجهيز البسملة من مورد القارئ نفسه: ${error.message ?: "توقيت المصدر غير متاح"}. عطّل «إرفاق البسملة» أو اختر موردًا آخر؛ لن تُضاف توقيتات تخمينية.",error)
                throw error
            }
        } }.awaitAll()
    }

    private suspend fun chapterSourceJson(path:String):JSONObject =
        chapterJsonLocks.getOrPut(root.absolutePath+path) { Mutex() }.withLock {
            chapterJsonCache[path] ?: api.requestJson(path).also { chapterJsonCache[path]=it }
        }

    /** Cache exact full-chapter sources across page preparations, so a long surah is downloaded once. */
    private suspend fun chapterRecording(reciter:Int,surah:Int,audioUrl:String):File =
        chapterRecording("$reciter-$surah", resolveQuranAudioUrl(audioUrl))

    private suspend fun chapterRecording(key: String, audioUrl: String, media: PublishedRecordingAsset? = null): File {
        val cacheRoot=File(context.cacheDir,"quran-chapter-source-v1")
        val target=File(cacheRoot,"$key.mp3")
        return chapterRecordingLocks.getOrPut(cacheRoot.absolutePath+"/$key") { Mutex() }.withLock {
            withContext(Dispatchers.IO) {
                check(cacheRoot.isDirectory || cacheRoot.mkdirs())
                cacheRoot.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".part") &&
                    System.currentTimeMillis()-it.lastModified()>CHAPTER_PART_MAX_AGE_MS }.forEach { it.delete() }
            }
            if(target.isFile) {
                val valid=try { (media == null || target.length() == media.bytes) && audioDuration(target)>0 }
                    catch(error:CancellationException) { throw error }
                    catch(_:Exception) { false }
                if(valid) {
                    withContext(Dispatchers.IO) { target.setLastModified(System.currentTimeMillis()) }
                    return@withLock target
                }
                withContext(Dispatchers.IO) { target.delete() }
            }
            val temporary=File(cacheRoot,"$key-${UUID.randomUUID()}.part")
            try {
                download(audioUrl,temporary,MAX_CHAPTER_AUDIO_BYTES,media)
                check(audioDuration(temporary)>0) { "ملف تسجيل السورة غير صالح." }
                withContext(Dispatchers.IO) {
                    // Another request may have populated this entry while this one downloaded.
                    if(target.isFile && target.length()>0) temporary.delete()
                    else check(temporary.renameTo(target)) { "تعذّر حفظ تسجيل السورة المؤقت." }
                }
                trimChapterAudioCache(cacheRoot,target)
                target
            } finally { withContext(NonCancellable+Dispatchers.IO) { temporary.delete() } }
        }
    }

    private suspend fun externalPageInputs(
        reciter: StudioReciter, verses: List<Verse>, staging: File, filename: String, requireWordTiming: Boolean = false,
        confirmed: StudioSourceAudio? = null,
    ): List<AyahInput> {
        check(verses.isNotEmpty())
        val chapter = verses.first().surahId
        val range = verses.first().number..verses.last().number
        check(verses.map { it.number } == range.toList())
        val counts = if (requireWordTiming) verses.associate { it.number to it.publisherTokens().size } else null
        return when (val source = confirmed ?: studioSources.resolve(reciter, chapter, range, counts)) {
            is StudioSourceAudio.VerseFiles -> coroutineScope {
                val permits = Semaphore(3)
                verses.zip(source.files).map { (verse, uri) -> async {
                    permits.withPermit {
                        val url = source.origins.getOrNull(verse.number - range.first)?.toString()?.let(::httpsListeningUrl)
                        val file = if (uri.scheme == "file") File(checkNotNull(uri.path)) else {
                            val address = httpsListeningUrl(uri.toString()) ?: throw IOException("رابط تلاوة الآية غير صالح.")
                            File(staging, "$filename-${verse.number}.mp3").also { download(address, it) }
                        }
                        val duration = audioDuration(file)
                        val timing = source.timings.firstOrNull { it.number == verse.number }
                        val record = JSONObject().put("verse_key", "$chapter:${verse.number}").put("url", url)
                            .put("openingBoundary", firstRecitedWordStart(timing)).put("recordingOpening", timing?.recordingOpening?.toJson())
                        source.timings.firstOrNull { it.number == verse.number }?.words?.let { words ->
                            record.put("segments", JSONArray().apply { words.forEach { word ->
                                put(JSONArray(listOf(word.wordIndex - 1, word.wordIndex, word.startMs, word.endMs)))
                            } })
                        }
                        val words = parseAyahAudioWords(verse, record, duration)
                        if (isAyahTimedFrame(StudioFrame(words = words, startMs = 0, endMs = duration))) {
                            record.put("timingSource", "quran-mixed-api")
                        }
                        val opening = source.openingFile?.takeIf { verse.number == 1 && filename != "prefix" &&
                            (!requireWordTiming || chapter == 1 || chapter == 9) }?.let { openingUri ->
                            val preludeFile = if (openingUri.scheme == "file") File(requireNotNull(openingUri.path))
                                else File(staging, "$filename-opening.mp3").also { download(openingUri.toString(), it) }
                            val length = audioDuration(preludeFile)
                            val metadata = JSONObject().put("source", "opening-prelude").put("wholeFile", true)
                                .put("origin", openingUri.toString()).put("start", 0).put("end", length)
                            AyahInput(verse, metadata, preludeFile, 0, length, emptyList())
                        }
                        AyahInput(verse, record, file, 0, duration, words, publisherPrelude = opening)
                    }
                } }.awaitAll()
            }
            is StudioSourceAudio.ChapterFile -> {
                val url = source.origin
                val file = if (source.recording.scheme == "file") File(checkNotNull(source.recording.path))
                    else chapterRecording("external-${digest(url + source.revision)}", source.recording.toString(), source.media)
                if (source.fileSize > 0L && file.length() != source.fileSize) throw IOException("حجم التسجيل لا يطابق ملف الناشر المرتبط بتوقيت الكلمات.")
                val duration = audioDuration(file)
                if (source.publishedDuration > 0 && !compatibleRecordingDuration(source.publishedDuration, duration))
                    throw IOException("مدة ملف التلاوة تختلف عن مدة التسجيل المرتبط بتوقيت الكلمات.")
                val firstAyahStart = source.timings.first().startMs
                val lastAyahEnd = source.timings.maxOf { checkNotNull(it.endMs) }
                if (lastAyahEnd > duration + 250 || firstAyahStart >= duration) {
                    throw IOException("يتجاوز توقيت المصدر مدة التسجيل الفعلية.")
                }
                val words = verses.zip(source.timings).flatMap { (verse, timing) ->
                    val ayahEnd = minOf(checkNotNull(timing.endMs), duration)
                    if (ayahEnd <= timing.startMs) throw IOException("توقيت الآية يتجاوز التسجيل الفعلي.")
                    val canonical = verse.publisherTokens()
                    val sectors = timing.words.takeIf { wordTimings ->
                        independentWordClocks(canonical, wordTimings) &&
                            wordTimings.all { it.startMs in 0 until duration && it.endMs in (it.startMs + 1)..duration }
                    }.orEmpty()
                    if (sectors.isEmpty()) canonical.mapIndexed { index, text ->
                        TimedWord(chapter, verse.number, index + 1, text, timing.startMs, ayahEnd, index == canonical.lastIndex)
                    } else sectors.map { word ->
                        TimedWord(chapter, verse.number, word.wordIndex, canonical[word.wordIndex - 1],
                            word.startMs, word.endMs, word.wordIndex == canonical.size)
                    }
                }
                // A publisher's first or last word can cross its ayah summary by a codec frame.
                val start = if (range.first == 1) 0L else minOf(firstAyahStart, words.minOf { it.startMs })
                val endOfClip = if (range.last == QuranStructure.ayahCount(chapter)) duration else
                    minOf(duration, maxOf(lastAyahEnd, words.maxOf { it.endMs }))
                val clocks = JSONArray().apply {
                    source.timings.forEach { timing ->
                        put(JSONObject().put("ayah", timing.number).put("startMs", timing.startMs).put("endMs", timing.endMs))
                    }
                }
                val record = JSONObject().put("source", "external-chapter").put("url", url).put("clocks", clocks)
                    .put("throughRecordingEnd", range.last == QuranStructure.ayahCount(chapter))
                    .put("openingBoundary", firstRecitedWordStart(source.timings.firstOrNull { it.number == 1 }))
                    .put("recordingOpening", source.timings.firstOrNull { it.number == 1 }?.recordingOpening?.toJson())
                    .put("wordTimedAyahs", JSONArray(source.timings.zip(verses).mapNotNull { (timing, verse) ->
                        timing.number.takeIf { independentWordClocks(verse.publisherTokens(), timing.words) }
                    }))
                    .put("usesQuaTiming", source.timings.any { it.usesQuaTiming })
                    .put("timingSource", if (source.timings.any { it.words.isEmpty() }) "quran-mixed-api" else "quran-api")
                listOf(AyahInput(verses.first(), record, file, start, endOfClip, words))
            }
        }
    }

    private suspend fun trimChapterAudioCache(cacheRoot:File,keep:File) = withContext(Dispatchers.IO) {
        chapterCacheMaintenanceLock.withLock {
            val files=cacheRoot.listFiles().orEmpty().filter { it.isFile && it.extension.equals("mp3",true) }
            var total=files.sumOf { it.length() }
            files.asSequence().filter { it.absolutePath!=keep.absolutePath }.sortedBy { it.lastModified() }.forEach { file ->
                if(total>MAX_CHAPTER_CACHE_BYTES) { val size=file.length();if(file.delete())total-=size }
            }
        }
    }

    /** One migration scan, then O(1) verified request lookup for saved multi-page projects. */
    private fun cacheIndex():MutableMap<String,String> {
        indexes[root.absolutePath]?.let { return it }
        check(root.isDirectory || root.mkdirs())
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(".old-") }.forEach { old ->
            val key=runCatching { JSONObject(File(old,"manifest.json").readText()).getString("key") }.getOrNull()
            if(key!=null && key.matches(Regex("[a-f0-9]{64}")) && !File(root,key).exists())old.renameTo(File(root,key))
            else old.deleteRecursively()
        }
        val loaded=runCatching {
            val json=JSONObject(AtomicFile(File(root,"index.json")).openRead().bufferedReader().use { it.readText() })
            check(json.getInt("version")==1)
            val entries=json.getJSONObject("requests")
            entries.keys().asSequence().associateWith { entries.getString(it) }.toMutableMap().also { values ->
                check(values.all { (request,key) -> request.matches(Regex("[a-f0-9]{64}")) && key.matches(Regex("[a-f0-9]{64}")) })
            }
        }.getOrNull()
        val index=loaded ?: root.listFiles().orEmpty().filter { it.isDirectory && it.name.matches(Regex("[a-f0-9]{64}")) }
            .mapNotNull { directory -> readMeta(directory)?.let { meta -> digest(meta.getString("request")) to meta.getString("key") } }.toMap().toMutableMap()
        indexes[root.absolutePath]=index
        if(loaded==null)writeIndex(index)
        return index
    }
    private fun writeIndex(index:Map<String,String>) {
        val json=JSONObject().put("version",1).put("requests",JSONObject(index))
        val atomic=AtomicFile(File(root,"index.json"));val stream=atomic.startWrite()
        try { stream.write(json.toString().toByteArray());atomic.finishWrite(stream) }
        catch(error:Exception) { atomic.failWrite(stream);throw error }
    }
    private suspend fun addOwner(key:String,owner:AudioPageOwnership) = withContext(Dispatchers.IO) {
        require(key.matches(Regex("[a-f0-9]{64}")))
        storeLock.withLock { val directory=File(root,key);val meta=readMeta(directory) ?: error("حزمة الصفحة المحلية غير متاحة.")
            if (owner.name !in owners(meta)) {
                writeMeta(directory,meta.put("owners",JSONArray((owners(meta)+owner.name).toList())))
                if (owner != AudioPageOwnership.Rolling) DeviceRecordingChanges.changed()
            } }
    }
    private fun owners(meta:JSONObject):Set<String> = meta.getJSONArray("owners").let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
    private fun readMeta(directory:File):JSONObject?=runCatching { JSONObject(AtomicFile(File(directory,"manifest.json")).openRead().bufferedReader().use { it.readText() }).also {
        check(it.getInt("version")==1 && it.getString("key")==directory.name)
    } }.getOrNull()
    private fun readPage(directory:File, metadata:JSONObject? = null):PreparedQuranAudioPage?=runCatching {
        val meta=metadata ?: readMeta(directory) ?: return@runCatching null
        val audio=File(directory,"audio.m4a")
        check(audio.isFile && audio.length()==meta.getLong("audioBytes") && audio.length()>0)
        val words=meta.getJSONArray("words").let { array -> (0 until array.length()).map { index -> array.getJSONObject(index).let {
            TimedWord(it.getInt("surah"),it.getInt("ayah"),it.getInt("word"),it.getString("text"),it.getLong("start"),it.getLong("end"),it.getBoolean("verseEnd"))
        } } }
        val spec=QuranAudioPageSpec(meta.getInt("page"),meta.getInt("surah"),meta.getInt("first"),meta.getInt("last"))
        val key=meta.getString("key");val duration=meta.getLong("durationMs")
        val measured=meta.optJSONArray("measuredSilenceGaps")?.let { array -> (0 until array.length()).map { index -> array.getJSONObject(index).let {
            SourceSilenceGap(it.getInt("index"),it.getLong("start"),it.getLong("end"))
        } } }.orEmpty()
        val records = meta.optJSONArray("sourceRecords") ?: JSONArray()
        val marked = meta.optJSONArray("wordTimedAyahs")
        val published = if (marked != null) (0 until marked.length()).map(marked::getInt).toSet() else
            words.groupBy { it.ayahNumber }.filter { (ayah, occurrences) ->
                val count = occurrences.maxOf { it.wordIndex }
                val clocks = occurrences.map { QuranWordAudioTiming(it.wordIndex, it.startMs, it.endMs) }
                completeWordClocks(count, clocks) && (count > 1 || (0 until records.length()).any { i ->
                    sourceRecordHasWordClocks(records.getJSONObject(i), if (ayah == 0) 1 else spec.surahId, if (ayah == 0) 1 else ayah, count)
                })
            }.keys
        val request = meta.optString("request")
        val strictRelease = (request.endsWith("-v12") || request.endsWith("-v10")) && meta.optString("publisherProof").isNotBlank()
        val nativeEdition = !request.startsWith("external-") || request.startsWith("external-quran.com-")
        val oldChapter = !meta.optBoolean("releasedPlaybackClocks") && !strictRelease && nativeEdition &&
            (0 until records.length()).any { records.getJSONObject(it).optString("source") in setOf("retained-chapter", "external-chapter", "stored-page") }
        val verified = if (oldChapter) emptySet() else published
        val usableWords = if (!oldChapter) words else words.groupBy { it.ayahNumber }.values.flatMap { group ->
            // Keep older edited media available offline; its source ayah labels may be usable,
            // but a website-only word clock cannot be certified from the assembled page alone.
            val start = meta.optJSONObject("verseStarts")?.optLong(group.first().ayahNumber.toString(), -1L)
                ?.takeIf { it in 0..group.minOf { w -> w.startMs } } ?: group.minOf { it.startMs }
            val end = group.maxOf { it.endMs }
            group.distinctBy { it.wordIndex }.sortedBy { it.wordIndex }.map { it.copy(startMs = start, endMs = end) }
        }
        PreparedQuranAudioPage(spec,key,TimedChapter(usableWords,Uri.fromFile(audio).toString(),0,duration,
            if (oldChapter) "quran-mixed-api" else meta.getString("source"),
            measuredSilenceGaps=if (oldChapter) emptyList() else measured,
            measuredSilenceAnalyzed=!oldChapter && meta.optBoolean("measuredSilenceAnalyzed",false),
            sourcePages=listOf(SourceAudioPage(key,Uri.fromFile(audio).toString(),0,duration,
                meta.optLong("preludeEnd"), meta.optLong("istiadhaStart"), meta.optLong("istiadhaEnd"))),manifestKey=key,
            usesQuaTiming=meta.optBoolean("usesQuaTiming")), verified, meta.optBoolean("verifiedOpening"),
            if (meta.isNull("containsBasmalah")) null else meta.getBoolean("containsBasmalah"))
    }.getOrNull()
    private fun writeMeta(directory:File,meta:JSONObject) {
        val atomic=AtomicFile(File(directory,"manifest.json"));val stream=atomic.startWrite()
        try { stream.write(meta.toString().toByteArray());atomic.finishWrite(stream) }
        catch(error:Exception) { atomic.failWrite(stream);throw error }
    }

    private suspend fun mappedRecitation(chapterReciter:Int):Int? {
        val selected=api.chapterReciterRecord(chapterReciter)
        requireCompatibleChapterReciter(selected)
        val recitations=try { api.requestJson("/resources/recitations?language=en").getJSONArray("recitations") }
            catch(cancel:CancellationException) { throw cancel }
            catch(_:IOException) { return null } // Its own chapter recording remains a valid source.
        return try { mapChapterRecitation(selected,(0 until recitations.length()).map { recitations.getJSONObject(it) }) }
            catch(_:IOException) { null }
    }

    /** An old explicit whole-surah package is clipped locally to one page, never decoded in full. */
    private suspend fun retainedSlice(reciter:Int,surah:Int,first:Int,last:Int,repo:QuranRepository):AyahInput? {
        val local = studioSources.localChapter(reciter, surah) ?: return null
        val file = local.parts.singleOrNull()?.path?.let(::File) ?: return null
        // Older Studio audio packages already identify the publisher's chapter rendition.
        // A playlist file without an origin cannot borrow a separate timing package.
        if (local.origin == null && file != offline.audioFile(reciter, surah)) return null
        val path="/chapter_recitations/$reciter/$surah?segments=true"
        val stored=offline.readJson(path)?.optJSONObject("audio_file")
        val wordsPath="/verses/by_chapter/$surah?words=true&word_fields=text_uthmani&per_page=300"
        val storedWords = offline.readJson(wordsPath)
        if (stored == null || storedWords == null || local.origin != null &&
            resolveQuranAudioUrl(stored.getString("audio_url")) != local.origin) {
            if (local.origin == null) return null
            return try {
                externalPageInputs(StudioReciter("quran.com", reciter.toString(), "Quran.com"),
                    repo.verses(surah).filter { it.number in first..last }, root, "chapter").single()
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
        }
        val audio=api.playbackChapterAudio(reciter,surah)
        if (resolveQuranAudioUrl(audio.getString("audio_url")) != resolveQuranAudioUrl(stored.getString("audio_url"))) return null
        val text=storedWords
        val selected=repo.verses(surah).filter { it.number in first..last }
        val project=StudioProject(title="صفحة من تسجيل محفوظ",surahId=surah,startAyah=first,endAyah=last,reciterId=reciter,includeBasmalah=false)
        val recordingDuration=audioDuration(file)
        val timed=withContext(Dispatchers.Default) { parseTimedChapter(project,selected,audio,text,Uri.fromFile(file).toString(),recordingDuration) }
        val window=try { withPublishedAudioWindow(timed,audio,first,last,recordingDuration) }
            catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){return null}
        val record=JSONObject().put("verse_key","$surah:$first-$last").put("source","retained-chapter")
            .put("timingSource",timed.source)
            .put("throughRecordingEnd", last == QuranStructure.ayahCount(surah))
            .put("retainedClipVersion",3)
            .put("url",audio.getString("audio_url")).put("offsetMs",window.offsetMs).put("durationMs",window.durationMs)
            .put("timestamps",JSONArray().apply { val entries=audio.getJSONArray("timestamps");for(i in 0 until entries.length()) {
                val entry=entries.getJSONObject(i);if(entry.getString("verse_key").substringAfter(':').toInt() in first..last)put(entry)
            } })
        if (first == 1) chapterOpeningFromTimestamps(audio, surah)?.let {
            record.put("recordingOpening", it.toJson()).put("openingBoundary", it.firstWordMs)
        }
        return AyahInput(selected.first(),record,file,window.offsetMs,window.offsetMs+window.durationMs,
            window.words.map { it.copy(startMs=it.startMs+window.offsetMs,endMs=it.endMs+window.offsetMs) })
    }

    internal suspend fun persistChapterSource(repo:QuranRepository,surah:Int) = withContext(Dispatchers.IO) {
        val response=repo.chapterSourceResponse(surah) ?: return@withContext
        val directory=File(context.filesDir,"quran-project-sources-v1").also { check(it.isDirectory || it.mkdirs()) }
        val atomic=AtomicFile(File(directory,"chapter-$surah.json"));val stream=atomic.startWrite()
        try { stream.write(response.toString().toByteArray());atomic.finishWrite(stream) }
        catch(error:Exception) { atomic.failWrite(stream);throw error }
    }
    private suspend fun download(address:String,target:File,maxBytes:Long=MAX_AYAH_AUDIO_BYTES,media:PublishedRecordingAsset?=null) =
        withPublisherResponse(address, connectTimeoutMs = 15_000, readTimeoutMs = 30_000) { connection, status ->
            check(status == 200) { "تعذّر تنزيل تلاوة الآية ($status)." }
            media?.validateDownload(connection)
            val expected=connection.bayanContentLength
            check(expected<=0 || expected<=maxBytes) { "حجم بيانات التلاوة أكبر من الحد المتاح." }
            var total=0L
            withDownloadBody(expected) { body -> connection.inputStream.use { input -> target.outputStream().use { output -> val buffer=ByteArray(64*1024)
                while(true) { currentCoroutineContext().ensureActive();val count=input.read(buffer);if(count<0)break
                    total+=count;check(total<=maxBytes) { "تلاوة الآية أكبر من الحد المتاح." };output.write(buffer,0,count)
                    body?.report(total)
                }
            } } }
            check(total>0 && (expected<=0 || total==expected) && (media==null || total==media.bytes)) { "لم يكتمل تنزيل تلاوة الآية." }
        }
    private suspend fun audioDuration(file:File):Long=withContext(Dispatchers.IO) {
        val extractor=MediaExtractor()
        try { extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }.first { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true }
                .getLong(MediaFormat.KEY_DURATION)/1000
        } finally { extractor.release() }
    }
    @OptIn(UnstableApi::class)
    private suspend fun join(inputs:List<AyahInput>,destination:File):List<LocalAudioPageClip> {
        return assembleStableLocalAudioPage(context,inputs.map {
            LocalAudioSlice(it.file,it.offsetMs,it.endMs,toEndOfFile=!it.isChapterSlice ||
                it.record.optBoolean("wholeFile") || it.record.optBoolean("throughRecordingEnd"))
        },destination)
    }
    companion object {
        private val pageKeyPattern = Regex("[a-f0-9]{64}")
        private val externalEditionPattern = Regex("external-([a-z0-9.-]+)-[a-f0-9]{64}")
        private val requestFlagsPattern = Regex("(true|false)-v[0-9]+")
        private fun externalEditionKey(sourceId: String, editionId: String) = "external-$sourceId-${digest(editionId)}"
        internal const val MAX_AYAH_AUDIO_BYTES=64L*1024*1024
        internal const val MAX_CHAPTER_AUDIO_BYTES=1024L*1024*1024
        internal const val MAX_CHAPTER_CACHE_BYTES=512L*1024*1024
        private const val CHAPTER_PART_MAX_AGE_MS=24L*60*60*1000
        private val storeLock=Mutex()
        private val chapterCacheMaintenanceLock=Mutex()
        private val requestLocks=ConcurrentHashMap<String,Mutex>()
        private val chapterRecordingLocks=ConcurrentHashMap<String,Mutex>()
        private val chapterJsonLocks=ConcurrentHashMap<String,Mutex>()
        private val indexes=ConcurrentHashMap<String,MutableMap<String,String>>()
        private class CacheCounters { val hits=AtomicLong();val preparations=AtomicLong() }
        private val counters=ConcurrentHashMap<String,CacheCounters>()
        private fun digest(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        internal suspend fun readChapterSource(context:Context,surah:Int):JSONObject?=withContext(Dispatchers.IO) {
            runCatching { JSONObject(AtomicFile(File(context.filesDir,"quran-project-sources-v1/chapter-$surah.json")).openRead().bufferedReader().use { it.readText() }) }.getOrNull()
        }
    }
}

/** Namespace mapping requires both the source identity and its recitation style; IDs alone are insufficient. */
internal fun mapChapterRecitation(chapter:JSONObject,recitations:List<JSONObject>):Int {
    if(chapter.optString("name").contains("streaming",true))throw IOException("هذا المصدر بث مباشر؛ تجهيز الصفحات يحتاج ملفات آيات مسجلة محليًا.")
    requireCompatibleChapterReciter(chapter)
    fun normalized(name:String)=normalizeReciterName(name).replace("khaleel","khalil").replace("taniji","tunaiji")
    val names=listOf(chapter.optString("name"),chapter.optJSONObject("translated_name")?.optString("name").orEmpty(),
        chapter.optJSONObject("translatedName")?.optString("name").orEmpty()).map(::normalized).filter { it.isNotBlank() }.toSet()
    val style=when(val value=chapter.opt("style")) { is JSONObject -> value.optString("name");is String -> value;else -> "" }.lowercase()
    val candidates=recitations.filter { value ->
        val sameName=listOf(value.optString("reciter_name"),value.optJSONObject("translated_name")?.optString("name").orEmpty())
            .map(::normalized).any { it.isNotBlank() && it in names }
        val valueStyle=value.optString("style").lowercase().takeUnless { it.isBlank() || it=="null" } ?: "murattal"
        sameName && valueStyle==style
    }
    if(candidates.size!=1)throw IOException("لا يوفّر المصدر ملفات آيات محلية بتوقيت مستقل لهذا القارئ ونمط تلاوته. اختر قارئًا يدعم تجهيز الصفحات.")
    return candidates.single().getInt("id")
}

/** A missing mapping may use its own bounded recording; an incompatible riwayah never may. */
internal fun requireCompatibleChapterReciter(chapter:JSONObject) {
    val riwayah=when(val value=chapter.opt("qirat")) { is JSONObject -> value.optString("name");is String -> value;else -> "" }
    if(riwayah.lowercase().trim() !in setOf("hafs","حفص"))throw IOException("لا يمكن ربط رواية هذا القارئ بملفات آيات حفص المتاحة؛ لن تُستبدل الرواية تلقائيًا.")
}

/** Official ayah response uses [zero-based first position, exclusive last position, startMs, endMs]. */
internal fun parseAyahAudioWords(verse:Verse,record:JSONObject,audioDurationMs:Long):List<TimedWord> {
    val canonical=verse.publisherTokens()
    val segments=record.optJSONArray("segments")
    val occurrences=runCatching {
        require(segments!=null && segments.length()>0)
        (0 until segments.length()).flatMap { index -> val row=segments.getJSONArray(index);require(row.length()==4)
            fun integer(position:Int)=row.get(position).toString().toLong().also { require(it>=0) }
            val first=integer(0).toInt();val last=integer(1).toInt();val start=integer(2);val end=integer(3)
            require(first in canonical.indices && last in first+1..canonical.size && end>start && end<=audioDurationMs+250)
            (first until last).map { word -> TimedWord(verse.surahId,verse.number,word+1,canonical[word],start,end,word==canonical.lastIndex) }
        }.distinctBy { Triple(it.wordIndex,it.startMs,it.endMs) }.sortedWith(compareBy<TimedWord> { it.startMs }.thenBy { it.endMs })
            .also { words -> require(independentWordClocks(canonical, words.map { QuranWordAudioTiming(it.wordIndex, it.startMs, it.endMs) })) }
    }.getOrNull()
    return occurrences ?: canonical.mapIndexed { index,text -> TimedWord(verse.surahId,verse.number,index+1,text,0,audioDurationMs,index==canonical.lastIndex) }
}
