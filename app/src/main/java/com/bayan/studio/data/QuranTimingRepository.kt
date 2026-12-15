package com.bayan.studio.data

import android.content.Context
import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import com.bayan.studio.studio.QuranSilenceAnalyzer

/** Quran.com timing, using only downloads explicitly retained by the user or temporary working audio. */
class QuranTimingRepository(context: Context) {
    private val context = context.applicationContext
    private val directory = File(context.applicationContext.cacheDir, "quran-working-session/${UUID.randomUUID()}")
    private val api = QuranAudioRepository(context)
    private val offline = QuranOfflineStore(context.applicationContext)

    /** Release only this loader's working files after its player has switched away from them. */
    suspend fun releaseTemporaryAudio() = withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }

    suspend fun load(project: StudioProject, repository: QuranRepository): TimedChapter {
        // Page preparation also consumes explicit whole recordings locally. Every caller then
        // receives the same page window, source clocks, and retained publisher quiet.
        val provider=QuranPageAudioRepository(context)
        val specs=provider.pages(project,repository)
        val prepared=mutableListOf<PreparedQuranAudioPage>()
        for(spec in specs)prepared+=provider.loadPage(project,repository,spec,AudioPageOwnership.Project)
        require(prepared.isNotEmpty())
        var cursor=0L
        var wordOffset=0
        val words=mutableListOf<TimedWord>()
        val pages=mutableListOf<SourceAudioPage>()
        val measured=mutableListOf<SourceSilenceGap>()
        for(page in prepared) {
            val timing=page.timing
            words+=timing.words.map { it.copy(startMs=it.startMs+cursor,endMs=it.endMs+cursor) }
            pages+=timing.sourcePages.single().copy(startMs = cursor)
            if(project.splitAtSilence) {
                val gaps=timing.measuredSilenceGaps
                measured+=gaps.map { it.copy(beforeWordIndex=it.beforeWordIndex+wordOffset,startMs=it.startMs+cursor,endMs=it.endMs+cursor) }
            }
            wordOffset+=timing.words.size;cursor+=timing.durationMs
        }
        return TimedChapter(words,pages.first().uri,0,cursor,
            source=if(prepared.any { it.timing.source=="quran-mixed-api" })"quran-mixed-api" else "quran-api",
            measuredSilenceGaps=measured,measuredSilenceAnalyzed=project.splitAtSilence,sourcePages=pages,manifestKey=pages.first().key,
            usesQuaTiming=prepared.any { it.timing.usesQuaTiming })
    }

    private suspend fun loadRetainedChapter(project: StudioProject, repository: QuranRepository): TimedChapter {
        repository.ensureChapter(project.surahId)
        val selected = repository.verses(project.surahId)
            .filter { it.number in project.startAyah..project.endAyah }
        require(selected.size == project.endAyah - project.startAyah + 1 && selected.isNotEmpty())
        val key = "${project.reciterId}-${project.surahId}"
        withContext(Dispatchers.IO) { check(directory.isDirectory || directory.mkdirs()) }
        val savedAudio = offline.audioFile(project.reciterId, project.surahId)
        val audioFile = savedAudio?.takeIf { withContext(Dispatchers.IO) { validAudio(it) } }
            ?: File(directory, "$key.mp3")
        return try {
            coroutineScope {
                val timingRequest = async { api.requestJson(
                    "/chapter_recitations/${project.reciterId}/${project.surahId}?segments=true") }
                val wordsRequest = async { api.requestJson(
                    "/verses/by_chapter/${project.surahId}?words=true&word_fields=text_uthmani&per_page=300") }
                val audioResponse = timingRequest.await().getJSONObject("audio_file")
                val wordsResponse = wordsRequest.await()
                val audioUrl = resolveQuranAudioUrl(audioResponse.getString("audio_url"))
                val firstParts = selected.first().publisherTokens()
                val localHasPrefix = project.startAyah == 1 && project.surahId !in setOf(1, 9) &&
                    firstParts.take(4).map(::normalizeQuranWord) == listOf("بسم", "الله", "الرحمن", "الرحيم")
                val addBasmalah = project.includeBasmalah && project.startAyah == 1 && project.surahId !in setOf(1, 9)
                val matched = if (localHasPrefix) selected.mapIndexed { index, verse ->
                    if (index == 0) verse.copy(text = firstParts.drop(4).joinToString(" ")) else verse
                } else selected
                val chapter = parseTimedChapter(project, matched, audioResponse, wordsResponse,
                    Uri.fromFile(audioFile).toString())
                if (!withContext(Dispatchers.IO) { validAudio(audioFile) }) {
                    download(audioUrl, audioFile, 1024L * 1024 * 1024)
                    check(withContext(Dispatchers.IO) { validAudio(audioFile) }) { "ملف التلاوة غير مكتمل. أعد المحاولة." }
                }
                val complete=if (addBasmalah) {
                    repository.ensureChapter(1)
                    val basmalahProject = project.copy(surahId = 1, startAyah = 1, endAyah = 1,
                        frames = emptyList(), timingAudioUri = null,splitAtSilence=false,
                        measuredSilenceGaps=emptyList(),measuredSilenceAnalyzed=false)
                    val basmalah = try { load(basmalahProject, repository) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) {
                        throw IOException("لا يوفّر هذا القارئ توقيت كلمات البسملة بصورة مكتملة. عطّل خيار إرفاق البسملة أو اختر قارئًا آخر أو ابدأ من آية لاحقة.", error)
                    }
                    val composite = File(directory, "prefix-$key-${project.startAyah}-${project.endAyah}.m4a")
                    if (!withContext(Dispatchers.IO) { validAudio(composite) }) {
                        concatenateAudio(basmalah, chapter, composite)
                    }
                    val prefixWords = basmalah.words.map { word ->
                        word.copy(surahId = project.surahId, ayahNumber = 0, isVerseEnd = false)
                    }
                    TimedChapter(prefixWords + chapter.words.map {
                        it.copy(startMs = it.startMs + basmalah.durationMs, endMs = it.endMs + basmalah.durationMs)
                    }, Uri.fromFile(composite).toString(), 0, basmalah.durationMs + chapter.durationMs,
                        source = if (basmalah.source == "quran-mixed-api" || chapter.source == "quran-mixed-api") "quran-mixed-api" else "quran-api")
                } else chapter
                if(project.splitAtSilence)complete.copy(measuredSilenceGaps=QuranSilenceAnalyzer(context).analyzeSource(
                    complete.audioUri,complete.offsetMs,complete.durationMs,complete.words),measuredSilenceAnalyzed=true)
                else complete
            }
        } catch (error: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
            throw error
        } catch (error: Exception) {
            withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
            throw IOException(error.message?.takeIf { it.any { character -> character in '\u0600'..'\u06ff' } }
                ?: "تعذر تحميل توقيت الكلمات الدقيق. تحقق من الاتصال وأعد المحاولة؛ لن تُستخدم توقيتات تقريبية بدلًا منه.", error)
        }
    }

    private fun validAudio(file: File): Boolean {
        if (!file.isFile || file.length() <= 0) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).any {
                val format = extractor.getTrackFormat(it)
                format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                    format.containsKey(MediaFormat.KEY_DURATION) && format.getLong(MediaFormat.KEY_DURATION) > 0
            }
        } catch (_: Exception) { false }
        finally { extractor.release() }
    }

    @OptIn(UnstableApi::class)
    private suspend fun concatenateAudio(prefix: TimedChapter, chapter: TimedChapter, destination: File) {
        val temporary = File(directory, "${destination.name}.${UUID.randomUUID()}.part.m4a")
        try {
            withContext(Dispatchers.Main.immediate) {
                val items = listOf(prefix, chapter).map { source ->
                    EditedMediaItem.Builder(MediaItem.Builder().setUri(source.audioUri)
                        .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(source.offsetMs)
                            .setEndPositionMs(source.offsetMs + source.durationMs).build()).build())
                        .setRemoveVideo(true).build()
                }
                val completed = CompletableDeferred<Unit>()
                val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) { completed.complete(Unit) }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            completed.completeExceptionally(IOException("تعذر ضم البسملة إلى التلاوة. أعد المحاولة.", exportException))
                        }
                    }).build()
                try {
                    transformer.start(Composition.Builder(EditedMediaItemSequence.withAudioFrom(items)).build(), temporary.absolutePath)
                    completed.await()
                } finally {
                    withContext(NonCancellable + Dispatchers.Main) { transformer.cancel() }
                }
            }
            withContext(Dispatchers.IO) { check(temporary.renameTo(destination)) { "تعذر حفظ تلاوة البسملة." } }
        } finally { withContext(NonCancellable + Dispatchers.IO) { temporary.delete() } }
    }

    private suspend fun download(address: String, destination: File, maxBytes: Long) {
        val temporary = File(directory, "${destination.name}.${UUID.randomUUID()}.part")
        try {
            // Long surahs can exceed two hours. Do not impose a short-surah wall-clock limit.
            withTimeout(15 * 60_000L) {
                coroutineScope {
                    val connection = URL(address).openConnection() as HttpURLConnection
                    connection.connectTimeout = 20_000
                    connection.readTimeout = 40_000
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json,audio/mpeg,*/*")
                    connection.setRequestProperty("Cache-Control", "no-store")
                    val request = async(Dispatchers.IO) {
                        check(connection.responseCode == 200) {
                            "مصدر التلاوة غير متاح الآن (${connection.responseCode}). أعد المحاولة لاحقًا."
                        }
                        val expected = connection.bayanContentLength.takeIf { it > 0 }
                        check(expected == null || expected <= maxBytes) { "حجم بيانات التلاوة أكبر من المتوقع." }
                        connection.inputStream.use { input -> temporary.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                check(total <= maxBytes) { "حجم بيانات التلاوة أكبر من المتوقع." }
                                output.write(buffer, 0, count)
                            }
                            check(total > 0) { "وصل ملف فارغ من مصدر التلاوة." }
                            check(expected == null || total == expected) { "انقطع تحميل ملف التلاوة قبل اكتماله. أعد المحاولة." }
                        } }
                        currentCoroutineContext().ensureActive()
                        check(temporary.renameTo(destination)) { "تعذر حفظ بيانات التلاوة محليًا." }
                    }
                    try { request.await() }
                    finally { withContext(NonCancellable + Dispatchers.IO) { connection.disconnect() } }
                }
            }
        } catch (error: TimeoutCancellationException) {
            throw IOException("انتهت مهلة تحميل التلاوة وتوقيتاتها. أعد المحاولة.", error)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { temporary.delete() }
        }
    }

    companion object {
        /** Invoke after preview/export has released every player/Transformer input. */
        suspend fun clearTemporaryAudio(context: Context) = withContext(Dispatchers.IO) {
            File(context.applicationContext.cacheDir, "quran-working-session").deleteRecursively()
            // Remove data left by pre-online-only versions of the application.
            File(context.applicationContext.filesDir, "quran-timings-v1").deleteRecursively()
            File(context.applicationContext.filesDir, "quran-audio-catalog-v1").deleteRecursively()
        }
    }
}

/** Pure parser also exercised by unit tests using captured official response shapes. */
internal fun parseTimedChapter(
    project: StudioProject,
    selectedVerses: List<Verse>,
    audio: JSONObject,
    textResponse: JSONObject,
    audioUri: String,
    recordingDurationMs: Long? = null,
): TimedChapter {
    require(selectedVerses.isNotEmpty() && selectedVerses.all { it.surahId == project.surahId })
    require(recordingDurationMs == null || recordingDurationMs > 0)
    val timestamps = audio.optJSONArray("timestamps")
        ?: throw IOException("هذا القارئ لا يوفّر توقيت الكلمات الدقيق لهذه السورة.")
    val timingEntries = (0 until timestamps.length()).map { timestamps.getJSONObject(it) }
    val timingByKey = timingEntries.associateBy { it.getString("verse_key") }
    check(timingByKey.size == timingEntries.size) { "استجابة التلاوة تحتوي على توقيت آية مكرر." }
    val verses = textResponse.getJSONArray("verses")
    val textEntries = (0 until verses.length()).map { verses.getJSONObject(it) }
    val remoteByNumber = textEntries.associateBy { it.getInt("verse_number") }
    check(remoteByNumber.size == textEntries.size) { "استجابة الكلمات تحتوي على آية مكررة." }
    var usedAyahTiming = false
    fun officialAyah(verse: Verse): List<TimedWord> {
        val key = "${verse.surahId}:${verse.number}"
        val source = timingByKey[key] ?: throw IOException("توقيت الآية $key غير متوفر لدى هذا القارئ.")
        val start = physicalPublishedAyahStart(source.get("timestamp_from"), verse.number)
        val end = source.requiredSourceTime("timestamp_to")
        check(end > start && (recordingDurationMs == null || end <= recordingDurationMs)) {
            "حدود توقيت الآية $key غير صالحة في المصدر أو تتجاوز التسجيل نفسه."
        }
        usedAyahTiming = true
        val words = verse.publisherTokens()
        return words.mapIndexed { index, text -> TimedWord(verse.surahId, verse.number, index + 1, text,
            start, end, index == words.lastIndex) }
    }
    val byAyah = selectedVerses.map { verse ->
        val key = "${verse.surahId}:${verse.number}"
        try {
            val remoteWords = remoteByNumber[verse.number]?.getJSONArray("words")
                ?: throw IOException("وصل نص كلمات غير مكتمل للآية $key.")
            val spoken = (0 until remoteWords.length()).map { remoteWords.getJSONObject(it) }
                .filter { it.optString("char_type_name") == "word" }.sortedBy { it.getInt("position") }
            val localWords = verse.publisherTokens()
            check(spoken.size == localWords.size && spoken.map { it.getInt("position") } == (1..localWords.size).toList() && spoken.map {
                normalizeQuranWord(it.optString("text_uthmani", it.optString("text")))
            } == localWords.map(::normalizeQuranWord))
            val segments = timingByKey[key]?.getJSONArray("segments") ?: throw IOException("توقيت الكلمات غير متوفر.")
            // Some official responses contain incomplete index artifacts in addition to valid triplets.
            val occurrences = (0 until segments.length()).map { segments.getJSONArray(it) }
                .filter { it.length() !in 1..2 }.onEach { check(it.length() == 3) }
            check(occurrences.map { it.getInt(0) }.toSet() == (1..localWords.size).toSet())
            // Keep every real repeated phrase, using canonical text for its source position.
            occurrences.map { triplet ->
                val position = triplet.getInt(0)
                val start = sourceTime(triplet.get(1)); val end = sourceTime(triplet.get(2))
                // Reject typographical word-clock outliers inside this ayah's existing
                // fallback boundary. A valid published whole-ayah clock may still work.
                check(end > start && (recordingDurationMs == null || end <= recordingDurationMs))
                TimedWord(verse.surahId, verse.number, position, localWords[position - 1], start, end,
                    isVerseEnd = position == localWords.size)
            }.distinctBy { Triple(it.wordIndex, it.startMs, it.endMs) }
                .sortedWith(compareBy<TimedWord> { it.startMs }.thenBy { it.endMs })
                .also { words -> check(independentWordClocks(localWords, words.map { QuranWordAudioTiming(it.wordIndex, it.startMs, it.endMs) })) }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) {
            // No proportional/interpolated word clocks: display this whole ayah on its published interval.
            officialAyah(verse)
        }
    }.toMutableList()
    // A few source word records run backwards across an ayah boundary. Preserve the official
    // ayah clocks on both sides instead of rewriting those erroneous word clocks.
    for (index in 1 until byAyah.size) {
        if (byAyah[index].first().startMs < byAyah[index - 1].last().startMs) {
            byAyah[index - 1] = officialAyah(selectedVerses[index - 1])
            byAyah[index] = officialAyah(selectedVerses[index])
        }
    }
    val sourceWords = byAyah.flatten()
    check(sourceWords.zipWithNext().all { (a, b) -> b.startMs >= a.startMs }) {
        "ترتيب توقيت كلمات المصدر غير صالح. تعذرت المزامنة الدقيقة."
    }
    val offset = sourceWords.first().startMs
    return TimedChapter(sourceWords.map { it.copy(startMs = it.startMs - offset, endMs = it.endMs - offset) },
        audioUri, offset, sourceWords.maxOf { it.endMs } - offset,
        source = if (usedAyahTiming) "quran-mixed-api" else "quran-api")
}

private fun JSONObject.requiredSourceTime(key: String): Long = sourceTime(get(key))

/** A published first-ayah preroll may precede the recording's first physical sample by
 * one codec frame. Intersect that interval with sample zero; never shift later clocks. */
internal fun physicalPublishedAyahStart(value: Any, ayah: Int): Long {
    val number = value as? Number ?: error("توقيت المصدر ليس رقمًا.")
    val start = number.toLong()
    check(number.toDouble().isFinite() && number.toDouble() == start.toDouble())
    check(start in 0..86_400_000L || (ayah == 1 && start in -250L..-1L)) { "بداية توقيت الآية غير صالحة في المصدر." }
    return start.coerceAtLeast(0)
}

private fun sourceTime(value: Any): Long {
    val number = value as? Number ?: error("توقيت المصدر ليس رقمًا.")
    check(number.toDouble().isFinite() && number.toDouble() == number.toLong().toDouble())
    return number.toLong().also { check(it in 0..86_400_000L) }
}
