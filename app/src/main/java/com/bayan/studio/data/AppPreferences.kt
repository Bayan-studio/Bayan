package com.bayan.studio.data

import android.content.Context
import android.content.SharedPreferences

internal enum class ListeningExitBehavior(val storageValue: String, val label: String) {
    CONTINUE("continue", "متابعة التلاوة في الخلفية"),
    STOP("stop", "إيقاف التلاوة وإغلاق المشغّل"),
}

internal enum class ListeningWordHighlight(val storedValue: String, val label: String) {
    COLOR("color", "لون الكلمة"),
    BACKGROUND("background", "خلفية الكلمة"),
}

class AppPreferences internal constructor(private val preferences: SharedPreferences) {
    init {
        // Keep settings and word references, never a persistent local copy of Quran source text.
        val raw = preferences.getString("projects", "[]") ?: "[]"
        val sanitized = StudioProjectCodec.encodeList(StudioProjectCodec.decodeList(raw))
        if (preferences.getInt("storage.version", 0) < 3 || raw != sanitized) {
            preferences.edit().apply {
                putString("projects", sanitized)
                preferences.all.keys.filter { it.startsWith("dhikr.") || it.startsWith("reader.") || it.startsWith("bookmark.") }.forEach(::remove)
                putInt("storage.version", 3)
            }.apply()
        }
    }
    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences("bayan.preferences.v1", Context.MODE_PRIVATE),
    )

    fun projects(): List<StudioProject> =
        StudioProjectCodec.decodeList(preferences.getString("projects", "[]") ?: "[]")
    fun isProjectDeleted(id:String):Boolean=preferences.getBoolean("deleted.project.$id",false)
    fun defaultSettings():StudioDefaults=StudioDefaults.decode(preferences.getString("studio.defaults","{}") ?: "{}")
    fun setDefaultSettings(value:StudioDefaults) { require(value.valid()); preferences.edit().putString("studio.defaults",value.json()).apply() }
    fun themeMode(): AppThemeMode = AppThemeMode.fromStorage(preferences.getString("appearance.theme", null))
    fun setThemeMode(value: AppThemeMode) { preferences.edit().putString("appearance.theme", value.storageValue).apply() }
    fun televisionBackgroundPlayback(): Boolean = preferences.getBoolean("television.backgroundPlayback", false)
    fun setTelevisionBackgroundPlayback(enabled: Boolean) { preferences.edit().putBoolean("television.backgroundPlayback", enabled).apply() }
    fun televisionKeepScreenOn(): Boolean = preferences.getBoolean("television.keepScreenOn", true)
    fun setTelevisionKeepScreenOn(enabled: Boolean) { preferences.edit().putBoolean("television.keepScreenOn", enabled).apply() }
    internal fun listeningExitBehavior(): ListeningExitBehavior {
        val stored = preferences.getString("listening.exitBehavior", null)
        return ListeningExitBehavior.entries.firstOrNull { it.storageValue == stored } ?: ListeningExitBehavior.CONTINUE
    }
    internal fun setListeningExitBehavior(behavior: ListeningExitBehavior) {
        preferences.edit().putString("listening.exitBehavior", behavior.storageValue).apply()
    }
    internal fun listeningAyahFont(): QuranFontOption {
        val savedId = preferences.getString("listening.ayahFont", null)
        return QuranFonts.bundledOptions.firstOrNull { it.id == savedId } ?: defaultListeningAyahFont
    }
    internal fun setListeningAyahFont(font: QuranFontOption) {
        require(font in QuranFonts.bundledOptions)
        preferences.edit().putString("listening.ayahFont", font.id).apply()
    }
    internal fun listeningWordHighlight(): ListeningWordHighlight =
        ListeningWordHighlight.entries.firstOrNull { it.storedValue == preferences.getString("listening.wordHighlight", null) }
            ?: ListeningWordHighlight.COLOR
    internal fun setListeningWordHighlight(mode: ListeningWordHighlight) {
        preferences.edit().putString("listening.wordHighlight", mode.storedValue).apply()
    }
    internal fun underlineListeningWord(): Boolean = preferences.getBoolean("listening.underlineWord", true)
    internal fun setUnderlineListeningWord(value: Boolean) {
        preferences.edit().putBoolean("listening.underlineWord", value).apply()
    }
    internal fun forceListeningVerseFollow(): Boolean = preferences.getBoolean("listening.forceVerseFollow", false)
    internal fun setForceListeningVerseFollow(enabled: Boolean) {
        preferences.edit().putBoolean("listening.forceVerseFollow", enabled).apply()
    }
    internal fun indexListeningReaderKey(): String? = preferences.getString("listening.indexReader", null)
    internal fun setIndexListeningReaderKey(key: String?) {
        preferences.edit().putString("listening.indexReader", key).apply()
    }

    fun saveProject(project: StudioProject) {
        synchronized(projectLock) {
        if(preferences.getBoolean("deleted.project.${project.id}",false))return
        require(QuranStructure.isValid(project)) { "Invalid studio project" }
        val saved = project.copy(updatedAt = System.currentTimeMillis())
        val projects = listOf(saved) + projects().filterNot { it.id == saved.id }
        preferences.edit().putString("projects", StudioProjectCodec.encodeList(projects)).apply()
        }
    }

    fun deleteProject(id: String) {
        synchronized(projectLock) {
        preferences.edit().putString(
            "projects", StudioProjectCodec.encodeList(projects().filterNot { it.id == id }),
        ).putBoolean("deleted.project.$id",true).apply()
        }
    }
    companion object {
        private val projectLock = Any()
        private val defaultListeningAyahFont = QuranFonts.bundledOptions.first { it.id == "uthmanic" }
    }

}
