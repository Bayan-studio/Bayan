package com.bayan.studio.data

import android.content.Context

/** Hydrates source-only annotations; the project file contains references and preferences only. */
suspend fun prepareProjectAnnotations(context: Context, project: StudioProject, repo: QuranRepository): Map<Int, VerseAnnotation> {
    repo.ensureChapter(project.surahId)
    val hasPrefix=project.includeBasmalah && project.startAyah==1 && project.surahId !in setOf(1,9)
    if(hasPrefix)repo.ensureChapter(1)
    val info=annotations(repo,project.surahId).toMutableMap()
    if(hasPrefix) info[0]=VerseAnnotation()
    val glyphs=QuranFontRepository(context).prepare(project,repo)
    glyphs.forEach { (ayah,value) -> info[ayah]=(info[ayah] ?: VerseAnnotation()).copy(wordGlyphs=value.wordGlyphs) }
    val selected=(project.startAyah..project.endAyah).toMutableList().apply { if(hasPrefix)add(0) }
    val source=QuranTranslationRepository(context)
    val translations=mutableMapOf<Pair<Int,Int>,Map<Int,String>>()
    val words=mutableMapOf<Int,Map<Int,Map<Int,String>>>()
    for(ayah in selected) {
        val style=project.styleForAyah(ayah)
        if(!style.translationEnabled)continue
        val chapter=if(ayah==0)1 else project.surahId;val number=if(ayah==0)1 else ayah
        val old=info[ayah] ?: VerseAnnotation()
        if(style.translationMode=="words") {
            val meanings=words[chapter] ?: source.fetchWordTranslations(chapter).also { words[chapter]=it }
            info[ayah]=old.copy(wordTranslations=meanings[number].orEmpty(),wordTranslationLanguage="english")
        } else {
            val id=style.translationResourceId ?: error("اختر ترجمة الآية من Quran.com.")
            val text=translations[id to chapter] ?: source.chapter(id,chapter).also { translations[id to chapter]=it }
            info[ayah]=old.copy(translation=text.getValue(number))
        }
    }
    return info
}
