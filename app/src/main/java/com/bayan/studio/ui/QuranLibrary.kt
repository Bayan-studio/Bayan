package com.bayan.studio.ui

import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.QuranAddress
import com.bayan.studio.data.Surah

data class JuzSurahRange(val surah: Surah, val startAyah: Int, val endAyah: Int)

/** Addresses are derived from the successfully loaded Quran.com response in session memory. */
class QuranLibrary(private val repository: QuranRepository) {
    val surahs = repository.surahs
    fun surahPage(surahId: Int): Int = repository.surahPage(surahId)
    fun juzStart(juz: Int): QuranAddress = repository.juzStart(juz.coerceIn(1, 30))
    /** The source's next-juz boundary is exclusive; chapters crossing a boundary appear in both groups. */
    fun juzSurahs(juz: Int): List<JuzSurahRange> {
        require(juz in 1..30)
        val start=juzStart(juz)
        val next=if(juz<30)juzStart(juz+1)else null
        return surahs.filter { it.id>=start.surahId && (next==null || it.id<=next.surahId) }.mapNotNull { surah ->
            val first=if(surah.id==start.surahId)start.number else 1
            val last=if(surah.id==next?.surahId)next.number-1 else surah.ayahCount
            if(last<first)null else JuzSurahRange(surah,first,last)
        }
    }
}
