package com.bayan.studio.data

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import com.bayan.studio.R
import java.io.File

data class QuranFontOption(val id: String, val label: String, @param:FontRes val resource: Int)

/** Eviction releases cache references only; active layouts keep their own live font handles. */
internal class FontTypefaceCache<T>(capacity: Int = 16) {
    init { require(capacity > 0) }
    private val entries = object : LinkedHashMap<String, T>(capacity, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean = size > capacity
    }
    fun getOrLoad(key: String, load: () -> T): T = synchronized(entries) { entries.getOrPut(key, load) }
    val size: Int get() = synchronized(entries) { entries.size }
}

/** Bundled Unicode fonts; changing the typeface never substitutes or rewrites Quran text. */
object QuranFonts {
    const val DEFAULT_ID = "amiri"
    val options: List<QuranFontOption> = listOf(
        QuranFontOption("uthmanic", "حفص العثماني · مجمع الملك فهد", R.font.uthmanic_hafs),
        QuranFontOption("amiri", "أميري قرآن · نسخ قرآني", R.font.amiri_quran),
        QuranFontOption("scheherazade", "شهرزاد الجديد · نسخ", R.font.scheherazade_new),
        QuranFontOption("naskh", "نوتو نسخ عربي", R.font.quran),
        QuranFontOption("qpc-hafs", "QPC حفص · رسم Quran.com", R.font.uthmanic_hafs),
        QuranFontOption("qcf-v1", "مصحف المدينة · QCF V1", R.font.uthmanic_hafs),
        QuranFontOption("qcf-v2", "مصحف المدينة · QCF V2", R.font.uthmanic_hafs),
        QuranFontOption("qcf-v4", "تجويد ملوّن · QCF V4", R.font.uthmanic_hafs),
        QuranFontOption("indopak", "IndoPak نستعليق · Quran.com", R.font.uthmanic_hafs),
    )
    internal val bundledOptions = options.filterNot { needsSourceGlyphs(it.id) }

    // The Hafs font maps these three Unicode marks to the same large placeholder outline.
    // Keep the original mark and shape its whole word in a face with real Arabic anchors.
    fun needsMarkFallback(text: CharSequence): Boolean = text.any { it == '\u06DF' || it == '\u06E3' || it == '\u06EB' }

    fun wordTypefaceId(fontId: String, word: CharSequence): String =
        if ((fontId == "uthmanic" || fontId == "qpc-hafs") && needsMarkFallback(word)) "amiri" else fontId

    private val cached = FontTypefaceCache<Typeface>(16)

    @FontRes fun resource(id: String): Int =
        (options.firstOrNull { it.id == id } ?: options.first { it.id == DEFAULT_ID }).resource

    fun needsSourceGlyphs(id:String)=id in setOf("qpc-hafs","qcf-v1","qcf-v2","qcf-v4","indopak")
    fun isPageFont(id:String)=id in setOf("qcf-v1","qcf-v2","qcf-v4")
    fun unavailableReason(id:String):String?=when {
        id=="indopak" -> "يحتاج رسم نستعليق الحديث غير المتاح في اتصال API الحالي؛ لن يُستخدم نص قديم بخط غير متوافق."
        id=="qcf-v4" && Build.VERSION.SDK_INT<33 -> "تجويد COLRv1 الملوّن يحتاج Android 13 أو أحدث."
        else -> null
    }
    fun wordText(fontId:String,glyph:QuranGlyphWord?,canonical:String):String {
        if(!needsSourceGlyphs(fontId))return canonical
        val text=when(fontId) {
            "qcf-v1" -> glyph?.codeV1
            "qcf-v2","qcf-v4" -> glyph?.codeV2
            "qpc-hafs" -> glyph?.qpcHafs
            "indopak" -> glyph?.indopak
            else -> canonical
        }
        return text?.takeIf { it.isNotBlank() } ?: error("لم تُجهّز رموز الكلمة للخط المختار. أعد تحميل بيانات الخط.")
    }
    fun wordPage(fontId:String,glyph:QuranGlyphWord?):Int?=when(fontId) {
        "qcf-v1" -> glyph?.pageV1?.takeIf { it in 1..604 }
        "qcf-v2","qcf-v4" -> glyph?.pageV2?.takeIf { it in 1..604 }
        else -> null
    }
    fun fontFile(context:Context,id:String,page:Int?=null,palette:Int=0):File {
        require(needsSourceGlyphs(id))
        if(isPageFont(id))require(page in 1..604) { "لم تُحدد صفحة خط المصحف." }
        return File(context.applicationContext.filesDir,"quran-fonts-v1/$id-${page ?: 0}${if(palette==1)"-dark" else ""}.ttf")
    }
    fun typeface(context: Context, id: String, page:Int?=null,textColor:Long=0xFFFFFFFF): Typeface {
        unavailableReason(id)?.let { error(it) }
        if(needsSourceGlyphs(id)) {
            val r=(textColor shr 16 and 255)/255.0;val g=(textColor shr 8 and 255)/255.0;val b=(textColor and 255)/255.0
            val palette=if(id=="qcf-v4" && .2126*r+.7152*g+.0722*b>=.5)1 else 0
            val file=fontFile(context,id,page,palette)
            check(file.isFile && file.length()>0) { "ملف الخط غير محمّل. جهّزه عبر الإنترنت أولًا." }
            return cached.getOrLoad("$id-${page ?: 0}-$palette") { Typeface.createFromFile(file) }
        }
        val option = options.firstOrNull { it.id == id } ?: options.first()
        return cached.getOrLoad(option.id) {
            checkNotNull(ResourcesCompat.getFont(context.applicationContext, option.resource)) {
                "The bundled Quran typeface could not be loaded: ${option.id}"
            }
        }
    }
}
