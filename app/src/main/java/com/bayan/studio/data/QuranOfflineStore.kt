package com.bayan.studio.data

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

internal fun offlineQuranRecordingOriginPath(reciterId: Int, surahId: Int) = "local:audio-origin/$reciterId/$surahId"

data class OfflinePackage(val id: String, val label: String, val kind: String,
    val surahId: Int?, val reciterId: Int?, val translationId: Int?, val bytes: Long)

/** Only explicitly selected source packages are pinned. Small index/catalog responses are separate. */
class QuranOfflineStore(context: Context) {
    private val root = File(context.applicationContext.filesDir, "quran-offline-v1")

    suspend fun packages(): List<OfflinePackage> = withContext(Dispatchers.IO) {
        lock.withLock { recover(); directories().mapNotNull(::manifest).map(::description).sortedBy { it.label } }
    }
    suspend fun readJson(path: String): JSONObject? = withContext(Dispatchers.IO) {
        lock.withLock {
            recover()
            val name = jsonName(path)
            directories().firstNotNullOfOrNull { directory ->
                val meta = manifest(directory) ?: return@firstNotNullOfOrNull null
                val entries = meta.optJSONObject("json") ?: return@firstNotNullOfOrNull null
                if (entries.optString(name) != path) return@firstNotNullOfOrNull null
                val file = File(directory, name)
                runCatching { JSONObject(file.readText()) }.getOrNull()
            }
        }
    }
    suspend fun audioFile(reciterId: Int, surahId: Int): File? = withContext(Dispatchers.IO) {
        lock.withLock { recover(); File(root, "audio-$reciterId-$surahId").takeIf { manifest(it) != null }
            ?.let { File(it, "audio.mp3") }?.takeIf { it.isFile && it.length() > 0 } }
    }
    suspend fun remove(id: String) = remove(listOf(id))

    suspend fun remove(ids: Collection<String>) = withContext(Dispatchers.IO) {
        require(ids.all { it.matches(Regex("[a-z0-9-]{1,100}")) })
        lock.withLock {
            recover()
            for (id in ids) {
                val target = File(root, id)
                check(!target.exists() || target.deleteRecursively()) { "تعذّر حذف التنزيل." }
            }
            if (ids.any { it.startsWith("audio-") }) DeviceRecordingChanges.changed()
        }
    }
    suspend fun saveCatalog(path: String, json: JSONObject) {
        save("catalog-${hash(path).take(20)}", "الفهرس والقوائم · ${catalogLabel(path)}", "catalog", null, null, null, mapOf(path to json))
    }
    suspend fun save(id: String, label: String, kind: String, surah: Int?, reciter: Int?, translation: Int?,
        json: Map<String, JSONObject>, audio: File? = null) = withContext(Dispatchers.IO) {
        require(id.matches(Regex("[a-z0-9-]{1,100}")))
        lock.withLock { recover() }
        val staging = File(root, ".pending-${UUID.randomUUID()}")
        try {
            check(staging.mkdirs())
            val paths = JSONObject()
            json.forEach { (path, value) -> val name = jsonName(path); File(staging, name).writeText(value.toString()); paths.put(name, path) }
            audio?.copyTo(File(staging, "audio.mp3"), overwrite = false)
            val files = JSONArray()
            staging.listFiles().orEmpty().forEach { file -> files.put(JSONObject().put("name", file.name).put("bytes", file.length())) }
            File(staging, "manifest.json").writeText(JSONObject().put("version", 1).put("id", id).put("label", label)
                .put("kind", kind).put("surah", surah ?: JSONObject.NULL).put("reciter", reciter ?: JSONObject.NULL)
                .put("translation", translation ?: JSONObject.NULL).put("json", paths).put("files", files).toString())
            currentCoroutineContext().ensureActive()
            lock.withLock {
                val target = File(root, id)
                val old = File(root, ".old-${UUID.randomUUID()}")
                if (target.exists()) check(target.renameTo(old))
                if (!staging.renameTo(target)) { if (old.exists()) old.renameTo(target); error("تعذّر حفظ التنزيل.") }
                old.deleteRecursively()
                if (kind == "audio") DeviceRecordingChanges.changed()
            }
        } finally { staging.deleteRecursively() }
    }
    private fun directories(): List<File> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
    private fun recover() {
        if (recovered) return
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(".old-") }.forEach { old ->
            val id=runCatching { JSONObject(File(old,"manifest.json").readText()).getString("id") }.getOrNull()
            if(id!=null && id.matches(Regex("[a-z0-9-]{1,100}")) && !File(root,id).exists()) old.renameTo(File(root,id))
            else old.deleteRecursively()
        }
        root.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(".pending-") }.forEach { it.deleteRecursively() }
        recovered=true
    }
    private fun manifest(directory: File): JSONObject? = runCatching {
        val value = JSONObject(File(directory, "manifest.json").readText())
        check(value.getInt("version") == 1 && value.getString("id") == directory.name)
        val files = value.getJSONArray("files")
        check(files.length() > 0)
        for (i in 0 until files.length()) {
            val entry = files.getJSONObject(i); val name = entry.getString("name")
            check(name.matches(Regex("(?:[a-f0-9]{64}\\.json|audio\\.mp3)")))
            val file = File(directory, name)
            check(file.isFile && file.length() == entry.getLong("bytes") && file.length() > 0)
        }
        value
    }.getOrNull()
    private fun description(meta: JSONObject): OfflinePackage {
        fun optional(key: String) = if (meta.isNull(key)) null else meta.getInt(key)
        val files = meta.getJSONArray("files")
        return OfflinePackage(meta.getString("id"), meta.getString("label"), meta.getString("kind"), optional("surah"),
            optional("reciter"), optional("translation"), (0 until files.length()).sumOf { files.getJSONObject(it).getLong("bytes") })
    }
    companion object {
        private val lock = Mutex()
        private var recovered = false
        private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        private fun jsonName(path: String) = "${hash(path)}.json"
        private fun catalogLabel(path: String) = when {
            path.startsWith("/chapters") -> "السور"
            path.startsWith("/juzs") -> "الأجزاء"
            path.contains("translations") -> "الترجمات"
            path.contains("by_juz") -> "عناوين الأجزاء"
            else -> "القرّاء"
        }
    }
}

/** Each selected component commits independently; cancellation never advertises an incomplete item. */
class QuranOfflineDownloader(context: Context) {
    private val context = context.applicationContext
    private val store = QuranOfflineStore(context)
    private val api = QuranAudioRepository(context)
    suspend fun download(repo: QuranRepository, surahId: Int, reciterId: Int, text: Boolean, timing: Boolean,
        audio: Boolean, translationId: Int?, finalBatch: Boolean = true, reciterName: String? = null,
        onProgress: suspend (Float?, String) -> Unit) {
        val surah = repo.surahs.first { it.id == surahId }
        require(text || timing || audio || translationId != null) { "اختر بيانات لتنزيلها." }
        require(!(timing || audio) || reciterId > 0) { "اختر قارئًا للتوقيت أو الصوت." }
        val indexPath = QuranRepository.CHAPTER_INDEX_PATH
        if (store.readJson(indexPath) == null) store.saveCatalog(indexPath, api.requestJson(indexPath))
        val total = listOf(text,timing,audio,translationId != null).count { it }; var done = 0
        suspend fun step(label: String, block: suspend () -> Unit) {
            onProgress(done.toFloat()/total, label); block(); done++; onProgress(done.toFloat()/total, label)
        }
        if (text) step("تنزيل نص ${surah.name} وبيانات آياتها") {
            val path = QuranRepository.textPath(surahId); val json = api.requestJson(path)
            withContext(Dispatchers.Default) { QuranDataset.chapterVerses(surah,json) }
            store.save("text-$surahId", "${surah.name} · النص وبيانات الآيات", "text", surahId, null, null, mapOf(path to json))
        }
        if (timing) step("تنزيل توقيت ${surah.name} · القارئ $reciterId") {
            val path = "/chapter_recitations/$reciterId/$surahId?segments=true"
            val wordsPath = "/verses/by_chapter/$surahId?words=true&word_fields=text_uthmani&per_page=300"
            val data = JSONObject().put("audio_file", api.playbackChapterAudio(reciterId, surahId))
                .put("releasedPlaybackClocks", true)
            val words = api.requestJson(wordsPath)
            val parsed = parseChapterAudio(data)
            check(parsed.timestamps.map { it.verseKey }.toSet().containsAll((1..surah.ayahCount).map { "$surahId:$it" })) { "توقيت السورة غير مكتمل في المصدر." }
            check(words.getJSONArray("verses").length() == surah.ayahCount) { "كلمات السورة غير مكتملة." }
            repo.ensureChapter(surahId)
            withContext(Dispatchers.Default) {
                parseTimedChapter(StudioProject(title="تحقق التنزيل",surahId=surahId,startAyah=1,endAyah=surah.ayahCount,
                    reciterId=reciterId,includeBasmalah=false), repo.verses(surahId), data.getJSONObject("audio_file"), words, "")
            }
            store.save("timing-$reciterId-$surahId", "${surah.name} · توقيت القارئ $reciterId", "timing", surahId, reciterId, null, mapOf(path to data, wordsPath to words))
        }
        if (translationId != null) step("تنزيل ترجمة ${surah.name}") {
            val path = "/quran/translations/$translationId?chapter_number=$surahId&fields=verse_key"
            val json = api.requestJson(path)
            withContext(Dispatchers.Default) { parseChapterTranslations(json, translationId, surahId) }
            store.save("translation-$translationId-$surahId", "${surah.name} · الترجمة $translationId", "translation", surahId, null, translationId, mapOf(path to json))
        }
        if (audio) step("تنزيل تلاوة ${surah.name} · القارئ $reciterId") {
            if (store.audioFile(reciterId, surahId) != null) return@step
            val track = com.bayan.studio.ui.listening.ListeningTrackId("quran.com", reciterId.toString(), surahId.toString())
            val local = com.bayan.studio.ui.listening.ListeningDownloadStore(context).findRecording(track)
            val label = "${surah.name} · صوت ${reciterName ?: "القارئ $reciterId"}"
            val existing = local?.parts?.singleOrNull()?.path?.let(::File)
            if (existing != null && local.origin != null) {
                store.save("audio-$reciterId-$surahId", label, "audio", surahId, reciterId, null,
                    mapOf(offlineQuranRecordingOriginPath(reciterId, surahId) to JSONObject().put("audio_url", local.origin)), existing)
                return@step
            }
            val info = api.chapterAudio(reciterId, surahId)
            val file = File(context.cacheDir, "offline-audio-${UUID.randomUUID()}.mp3")
            try {
                downloadAudio(info.audioUrl, file, finalBatch) { fraction ->
                    onProgress(fraction?.let { (done + it)/total }, "تنزيل تلاوة ${surah.name}")
                }
                val origin = mapOf(offlineQuranRecordingOriginPath(reciterId, surahId) to JSONObject().put("audio_url", info.audioUrl))
                store.save("audio-$reciterId-$surahId", label, "audio", surahId, reciterId, null, origin, file)
            } finally { withContext(NonCancellable + Dispatchers.IO) { file.delete() } }
        }
    }
    private suspend fun downloadAudio(address: String, destination: File, finalBody: Boolean,
        progress: suspend (Float?) -> Unit) = withTimeout(15 * 60_000L) {
        withPublisherResponse(resolveQuranAudioUrl(address), connectTimeoutMs = 25_000, readTimeoutMs = 30_000) { connection, status ->
                check(status == 200) { "تعذر تنزيل التلاوة ($status)." }
                val size = connection.bayanContentLength
                val limit = QuranPageAudioRepository.MAX_CHAPTER_AUDIO_BYTES
                check(size <= limit) { "ملف التلاوة أكبر من الحد المتاح." }
                if (finalBody && size > 0) currentCoroutineContext()[DownloadTransfer]?.let { transfer ->
                    transfer.expect(transfer.progress.value.downloadedBytes + size)
                }
                withDownloadBody(size) { body -> connection.inputStream.use { input -> destination.outputStream().use { output ->
                    val bytes = ByteArray(128*1024); var loaded = 0L; var last = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive(); val n=input.read(bytes); if(n<0) break
                        loaded+=n; check(loaded <= limit) { "ملف التلاوة أكبر من الحد المتاح." }; output.write(bytes,0,n)
                        body?.report(loaded)
                        if (loaded-last >= 256*1024) { progress(if(size>0) (loaded.toFloat()/size).coerceIn(0f,1f) else null); last=loaded }
                    }
                    check(loaded>0 && (size<=0 || loaded==size)) { "لم يكتمل تنزيل ملف التلاوة." }
                } } }
                val extractor = MediaExtractor()
                try { extractor.setDataSource(destination.absolutePath); check((0 until extractor.trackCount).any {
                    val format=extractor.getTrackFormat(it); format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true &&
                        format.containsKey(MediaFormat.KEY_DURATION) && format.getLong(MediaFormat.KEY_DURATION)>0
                }) { "ملف التلاوة غير صالح." } } finally { extractor.release() }
        }
    }
}
