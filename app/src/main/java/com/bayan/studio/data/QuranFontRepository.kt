package com.bayan.studio.data

import android.content.Context
import android.graphics.Typeface
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Native TTF page fonts and their exact source glyphs; canonical Quran text is never replaced. */
class QuranFontRepository(context: Context) {
    private val context=context.applicationContext
    private val api=QuranAudioRepository(context)
    private val store=QuranOfflineStore(context)

    suspend fun prepare(project:StudioProject,repository:QuranRepository):Map<Int,VerseAnnotation> {
        val ayahs=(project.startAyah..project.endAyah).toMutableList()
        if(project.includeBasmalah && project.startAyah==1 && project.surahId !in setOf(1,9))ayahs.add(0)
        val needed=ayahs.filter { QuranFonts.needsSourceGlyphs(project.styleForAyah(it).fontId) }
        if(needed.isEmpty())return emptyMap()
        val chapters=mutableMapOf<Int,Map<Int,Map<Int,QuranGlyphWord>>>()
        val result=linkedMapOf<Int,VerseAnnotation>()
        val fonts=linkedSetOf<Pair<String,Int?>>()
        for(ayah in needed) {
            val style=project.styleForAyah(ayah)
            QuranFonts.unavailableReason(style.fontId)?.let { error(it) }
            val chapter=if(ayah==0)1 else project.surahId
            repository.ensureChapter(chapter)
            val glyphs=chapters[chapter] ?: loadGlyphs(chapter).also { chapters[chapter]=it }
            val number=if(ayah==0)1 else ayah
            val words=glyphs[number] ?: error("بيانات رسم الآية $chapter:$number غير مكتملة.")
            val canonical=repository.verse(chapter,number).publisherTokens()
            check(words.keys==(1..canonical.size).toSet()) { "مواقع كلمات الخط لا تطابق النص المرجعي للآية $chapter:$number." }
            words.forEach { (position,glyph) ->
                QuranFonts.wordText(style.fontId,glyph,canonical[position-1])
                val page=QuranFonts.wordPage(style.fontId,glyph)
                check(!QuranFonts.isPageFont(style.fontId) || page!=null) { "صفحة كلمة الخط غير متاحة." }
                fonts+=style.fontId to page
            }
            result[ayah]=VerseAnnotation(wordGlyphs=words)
        }
        for((id,page) in fonts) ensureFont(id,page)
        return result
    }

    private suspend fun loadGlyphs(surah:Int):Map<Int,Map<Int,QuranGlyphWord>> {
        val path=glyphPath(surah)
        val json=api.requestJson(path)
        val data=withContext(Dispatchers.Default) { parseGlyphChapter(json,surah) }
        // A selected downloadable font's mapping is retained alongside its page fonts for offline editing.
        store.save("glyphs-$surah","رسم الخطوط · السورة $surah","fonts",surah,null,null,mapOf(path to json))
        return data
    }

    private suspend fun ensureFont(id:String,page:Int?)=fontLock.withLock {
        withContext(Dispatchers.IO) {
            val destination=QuranFonts.fontFile(context,id,page)
            if(validFont(destination)) {
                if(id=="qcf-v4")ensureDarkPalette(destination,page)
                return@withContext
            }
            check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
            val temporary=File(destination.parentFile,".${destination.name}-${UUID.randomUUID()}.part")
            try {
                withPublisherResponse(fontUrl(id,page), connectTimeoutMs = 20_000, readTimeoutMs = 30_000) { connection, status ->
                check(status == 200) { "تعذّر تنزيل الخط من Quran Foundation ($status)." }
                val size=connection.bayanContentLength
                val limit = 16L * 1024 * 1024
                check(size <= limit) { "ملف الخط أكبر من المتوقع." }
                withDownloadBody(size) { body -> connection.inputStream.use { input -> temporary.outputStream().use { output ->
                    val buffer=ByteArray(64*1024);var bytes=0L
                    while(true) {
                        currentCoroutineContext().ensureActive()
                        val n=input.read(buffer);if(n<0)break
                        bytes+=n;check(bytes<=limit) { "ملف الخط أكبر من المتوقع." };output.write(buffer,0,n)
                        body?.report(bytes)
                    }
                    check(bytes>0 && (size<=0 || bytes==size)) { "لم يكتمل تنزيل الخط." }
                } } }
                }
                check(validFont(temporary)) { "ملف الخط لا يدعم عرضه على هذا الجهاز." }
                currentCoroutineContext().ensureActive()
                if(destination.exists())check(destination.delete())
                check(temporary.renameTo(destination)) { "تعذّر حفظ الخط." }
                if(id=="qcf-v4")ensureDarkPalette(destination,page)
            } finally { temporary.delete() }
        }
    }
    private fun validFont(file:File):Boolean {
        if(!file.isFile || file.length()<100)return false
        return runCatching { Typeface.createFromFile(file);true }.getOrDefault(false)
    }
    private fun ensureDarkPalette(source:File,page:Int?) {
        val target=QuranFonts.fontFile(context,"qcf-v4",page,1)
        if(validFont(target))return
        val temporary=File(target.parentFile,".${target.name}-${UUID.randomUUID()}.part")
        try {
            temporary.writeBytes(QuranFontPalettes.usePalette(source.readBytes(),1))
            check(validFont(temporary)) { "تعذّر تهيئة قالب ألوان التجويد للنص الفاتح." }
            if(target.exists())check(target.delete())
            check(temporary.renameTo(target))
        } finally { temporary.delete() }
    }
    companion object {
        private val fontLock=Mutex()
        internal fun glyphPath(surah:Int)="/verses/by_chapter/$surah?words=true&word_fields=text_uthmani,text_qpc_hafs,text_indopak_nastaleeq,code_v1,code_v2,v1_page,v2_page&per_page=300"
        internal fun fontUrl(id:String,page:Int?):String {
            val base="https://verses.quran.foundation/fonts/quran/hafs"
            return when(id) {
                "qcf-v1" -> "$base/v1/ttf/p${requireNotNull(page)}.ttf"
                "qcf-v2" -> "$base/v2/ttf/p${requireNotNull(page)}.ttf"
                "qcf-v4" -> "$base/v4/colrv1/ttf/p${requireNotNull(page)}.ttf"
                "qpc-hafs" -> "$base/uthmanic_hafs/UthmanicHafs1Ver18.ttf"
                else -> error("الخط غير متاح للتنزيل من المصدر الحالي.")
            }
        }
    }
}

internal fun parseGlyphChapter(json:JSONObject,surah:Int):Map<Int,Map<Int,QuranGlyphWord>> {
    val verses=json.getJSONArray("verses")
    check(verses.length()==QuranStructure.ayahCount(surah)) { "بيانات رسم السورة غير مكتملة." }
    return (0 until verses.length()).associate { index ->
        val verse=verses.getJSONObject(index);val number=verse.getInt("verse_number")
        check(number==index+1 && verse.getString("verse_key")=="$surah:$number") { "عنوان آية رسم الخط غير مطابق." }
        val array=verse.getJSONArray("words")
        val words=linkedMapOf<Int,QuranGlyphWord>()
        for(i in 0 until array.length()) {
            val word=array.getJSONObject(i);if(word.optString("char_type_name")!="word")continue
            val position=word.getInt("position");check(position==words.size+1) { "كلمات رسم الخط ناقصة أو مكررة." }
            words[position]=QuranGlyphWord(word.optString("code_v1").takeUnless { it=="null" }.orEmpty(),
                word.optString("code_v2").takeUnless { it=="null" }.orEmpty(),word.optInt("v1_page",0),word.optInt("v2_page",0),
                word.optString("text_qpc_hafs").takeUnless { it=="null" }.orEmpty(),word.optString("text_indopak_nastaleeq").takeUnless { it=="null" }.orEmpty())
        }
        check(words.isNotEmpty())
        number to words
    }
}
