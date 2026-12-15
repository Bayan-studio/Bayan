package com.bayan.studio.data

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

data class QuranAddress(val surahId: Int, val number: Int, val page: Int)

/** Quran.com source data. Only a requested chapter is loaded; offline packages are opt-in. */
class QuranRepository(context: Context) {
    private val applicationContext = context.applicationContext
    private val api = QuranAudioRepository(context)
    private val offline = QuranOfflineStore(context)

    /** Compatibility/full validation entry point used by whole-Quran diagnostics. */
    suspend fun initialize(onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        initializeIndex()
        val completed = AtomicInteger(1)
        onProgress(completed.get(), 115)
        val permits = Semaphore(6)
        coroutineScope { surahs.map { surah -> async {
            permits.withPermit { ensureChapter(surah.id); onProgress(completed.incrementAndGet(), 115) }
        } }.awaitAll() }
        withContext(Dispatchers.Default) { QuranDataset.complete(surahs, synchronized(chapterCache) { chapterCache.toMap() }) }
    }

    /** Compatibility entry point for diagnostics that need both metadata indices. */
    suspend fun initializeIndex(onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        initializeChapters()
        initializeJuz { loaded -> onProgress(loaded + 1, 31) }
    }

    /** Normal startup needs only the one small surah response. */
    suspend fun initializeChapters() {
        chapterInitialization.withLock {
            if (chapterList != null) return
            val chaptersResponse = api.requestJson(CHAPTER_INDEX_PATH)
            val chapters = withContext(Dispatchers.Default) { QuranDataset.chapters(chaptersResponse) }
            chapterPages = (0 until chaptersResponse.getJSONArray("chapters").length()).associate { index ->
                val chapter = chaptersResponse.getJSONArray("chapters").getJSONObject(index)
                val page = chapter.getJSONArray("pages").getInt(0)
                check(page in 1..604); chapter.getInt("id") to page
            }
            chapterList = chapters
        }
    }

    /** The Juz index is loaded only when its tab is requested. */
    suspend fun initializeJuz(onProgress: (Int) -> Unit = {}) {
        juzInitialization.withLock {
            if (juzAddresses.size == 30) { onProgress(30); return }
            onProgress(0)
            val completed = AtomicInteger(0)
            val permits = Semaphore(6)
            juzAddresses = coroutineScope { (1..30).map { juz -> async {
                permits.withPermit {
                    val path = "/verses/by_juz/$juz?per_page=1"
                    val response = api.indexJson(path) { parseJuzAddress(juz, it) }
                    val address = parseJuzAddress(juz, response)
                    onProgress(completed.incrementAndGet())
                    juz to address
                }
            } }.awaitAll().toMap() }
        }
    }

    private fun parseJuzAddress(juz: Int, response: JSONObject): QuranAddress {
        val verse = response.getJSONArray("verses").getJSONObject(0)
        val key = verse.getString("verse_key").split(':').map(String::toInt)
        check(key.size == 2 && key[0] in 1..114 && key[1] in 1..QuranStructure.ayahCount(key[0]) &&
            verse.getInt("juz_number") == juz)
        val page = verse.getInt("page_number")
        check(page in 1..604)
        return QuranAddress(key[0], key[1], page)
    }

    suspend fun ensureChapter(surahId: Int) {
        require(surahId in 1..114)
        initializeChapters()
        chapterLocks[surahId-1].withLock {
            if (synchronized(chapterCache) { chapterCache.containsKey(surahId) }) return
            val surah=surahs.first { it.id==surahId }
            val response=offline.readJson(textPath(surahId)) ?: QuranPageAudioRepository.readChapterSource(applicationContext,surahId) ?: api.requestJson(textPath(surahId))
            val entries=withContext(Dispatchers.Default) { QuranDataset.chapterVerses(surah,response) }
            synchronized(chapterCache) { chapterCache[surahId]=entries;chapterResponses[surahId]=response }
        }
    }
    val surahs: List<Surah> get()=chapterList ?: error("لم يُحمّل فهرس Quran.com بعد.")
    fun verses(surahId: Int): List<Verse> = synchronized(chapterCache) { chapterCache[surahId] }
        ?: throw IOException("نص السورة غير محمّل. اتصل بالإنترنت أو نزّل نصها من المزيد ← التنزيلات دون اتصال.")

    internal suspend fun publishedWords(chapter: Int): Map<Int, List<String>> {
        val path = "/verses/by_chapter/$chapter?words=true&word_fields=text_uthmani&per_page=300"
        val response = offline.readJson(path) ?: api.requestJson(path)
        return withContext(Dispatchers.Default) { publishedWordForms(chapter, response) }
    }
    fun verse(surahId: Int, number: Int): Verse = verses(surahId).getOrNull(number-1) ?: error("مرجع الآية غير صالح.")
    internal fun chapterSourceResponse(surahId:Int):JSONObject?=synchronized(chapterCache) { chapterResponses[surahId] }
    /** TV sessions retain only their current/next source chapters; pinned offline packages stay untouched. */
    fun retainChapters(chapters: Set<Int>) {
        require(chapters.all { it in 1..114 })
        synchronized(chapterCache) { chapterCache.keys.retainAll(chapters);chapterResponses.keys.retainAll(chapters) }
    }
    fun surahPage(surahId: Int): Int = chapterPages.getValue(surahId)
    fun juzStart(juz: Int): QuranAddress = juzAddresses.getValue(juz)
    suspend fun recitationUrl(surahId: Int, ayah: Int, reciterId: Int = 7): String {
        ensureChapter(surahId); verse(surahId,ayah)
        return QuranAudioRepository(applicationContext).verseAudio(reciterId,surahId,ayah)
    }
    companion object {
        const val SOURCE_NAME = "Quran.com · النص العثماني"
        const val SOURCE_URL = "https://quran.com"
        const val LICENSE_ASSET = "quran/LICENSE.txt"
        const val API_BASE = "https://api.quran.com/api/v4"
        internal const val CHAPTER_INDEX_PATH = "/chapters?language=en"
        fun textPath(surahId: Int)="/verses/by_chapter/$surahId?per_page=300&fields=text_uthmani"
        private val chapterInitialization=Mutex()
        private val juzInitialization=Mutex()
        @Volatile private var chapterList: List<Surah>?=null
        @Volatile private var chapterPages: Map<Int,Int> = emptyMap()
        @Volatile private var juzAddresses: Map<Int,QuranAddress> = emptyMap()
        private val chapterCache=mutableMapOf<Int,List<Verse>>()
        private val chapterResponses=mutableMapOf<Int,JSONObject>()
        private val chapterLocks=Array(114) { Mutex() }
    }
}
