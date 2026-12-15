package com.bayan.studio.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class TelevisionCycleStatus { Saved, Planning, Downloading, Paused, Failed, Ready }

internal const val TelevisionCycleNameLimit = 80

/** Source references and confirmed file sizes only; Quran content stays in separate source packages. */
data class TelevisionCyclePage(
    val page: Int,
    val surahId: Int,
    val startAyah: Int,
    val endAyah: Int,
    val audioKey: String? = null,
    val bytes: Long = 0,
    val needsOpening: Boolean = false,
) {
    val referenceKey: String get() = "$surahId-$page-$startAyah-$endAyah"
    val downloaded: Boolean get() = audioKey != null && bytes > 0 && !needsOpening
    fun valid(): Boolean = page in 1..604 && surahId in 1..114 && startAyah >= 1 &&
        endAyah in startAyah..QuranStructure.ayahCount(surahId) && bytes >= 0 &&
        (audioKey == null && bytes == 0L || audioKey != null && bytes > 0 && audioKey.length in 1..240 &&
            audioKey.none { it == '/' || it == '\\' || it == '\u0000' })
}

data class DownloadedTelevisionCycle(
    val id: String = UUID.randomUUID().toString(),
    val configuration: TelevisionQueue,
    val defaults: StudioDefaults,
    val reciterName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val pages: List<TelevisionCyclePage> = emptyList(),
    val status: TelevisionCycleStatus = TelevisionCycleStatus.Planning,
    val sourceBytes: Long = 0,
    val error: String? = null,
    val name: String = "",
) {
    val completedPages: Int get() = pages.count { it.downloaded }
    val bytes: Long get() = sourceBytes + pages.sumOf { it.bytes }
    val ready: Boolean get() = status == TelevisionCycleStatus.Ready && pages.isNotEmpty() && pages.all { it.downloaded } &&
        (configuration.startChapter..configuration.endChapter).all { chapter ->
            val ranges = pages.filter { it.surahId == chapter }.sortedBy { it.startAyah }
            ranges.firstOrNull()?.startAyah == 1 && ranges.lastOrNull()?.endAyah == QuranStructure.ayahCount(chapter) &&
                ranges.zipWithNext().all { (first, next) -> next.startAyah == first.endAyah + 1 }
        }
    fun valid(): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false) &&
        defaults.valid() && createdAt >= 0 && reciterName.length <= 240 && name.length <= TelevisionCycleNameLimit && sourceBytes >= 0 &&
        (status != TelevisionCycleStatus.Saved || pages.isEmpty() && sourceBytes == 0L) &&
        pages.size <= 1000 && pages.all { it.valid() && it.surahId in configuration.startChapter..configuration.endChapter } &&
        pages.map { it.referenceKey }.distinct().size == pages.size && (status != TelevisionCycleStatus.Ready || ready) &&
        (error == null || error.length <= 2000) && runCatching { pages.fold(sourceBytes) { total, page -> Math.addExact(total, page.bytes) } }.isSuccess
}

object TelevisionCycleCodec {
    fun encode(cycle: DownloadedTelevisionCycle): String {
        require(cycle.valid())
        val queue = cycle.configuration
        return JSONObject().put("format", "bayan-television-cycle").put("version", 1).put("id", cycle.id)
            .put("reciter", queue.reciterId).put("firstChapter", queue.startChapter).put("lastChapter", queue.endChapter)
            .put("studioReciter", queue.studioReciter?.toJson())
            .put("recordedChapters", queue.recordedChapters?.let { JSONArray(it) })
            .put("reverse", queue.reverse).put("repeat", queue.repeat).put("portrait", queue.portrait)
            .put("defaults", JSONObject(cycle.defaults.json())).put("reciterName", cycle.reciterName).put("name", cycle.name)
            .put("createdAt", cycle.createdAt).put("status", cycle.status.name).put("sourceBytes", cycle.sourceBytes)
            .put("error", cycle.error ?: JSONObject.NULL).put("pages", JSONArray().apply {
                cycle.pages.forEach { page -> put(JSONObject().put("page", page.page).put("surah", page.surahId)
                    .put("firstAyah", page.startAyah).put("lastAyah", page.endAyah).put("key", page.audioKey ?: JSONObject.NULL)
                    .put("bytes", page.bytes).put("needsOpening", page.needsOpening)) }
            }).toString()
    }

    fun decode(raw: String): DownloadedTelevisionCycle? = runCatching {
        require(raw.length <= 1_000_000)
        val json = JSONObject(raw)
        require(json.getString("format") == "bayan-television-cycle" && json.getInt("version") == 1)
        val pages = json.getJSONArray("pages")
        require(pages.length() <= 1000)
        DownloadedTelevisionCycle(id = json.getString("id"), configuration = TelevisionQueue(json.getInt("reciter"),
            json.getInt("firstChapter"), json.getInt("lastChapter"), json.getBoolean("reverse"), json.getBoolean("repeat"), json.getBoolean("portrait"),
            json.optJSONObject("studioReciter")?.let(StudioReciter::fromJson),
            json.optJSONArray("recordedChapters")?.let { chapters -> List(chapters.length()) { chapters.getInt(it) } }),
            defaults = StudioDefaults.decode(json.getJSONObject("defaults").toString()), reciterName = json.getString("reciterName"),
            createdAt = json.getLong("createdAt"), status = TelevisionCycleStatus.valueOf(json.getString("status")), sourceBytes = json.getLong("sourceBytes"),
            name = json.optString("name", ""),
            error = if (json.isNull("error")) null else json.getString("error"), pages = (0 until pages.length()).map { index ->
                val page = pages.getJSONObject(index)
                TelevisionCyclePage(page.getInt("page"), page.getInt("surah"), page.getInt("firstAyah"), page.getInt("lastAyah"),
                    if (page.isNull("key")) null else page.getString("key"), page.getLong("bytes"), page.optBoolean("needsOpening"))
            }).also { require(it.valid()) }
    }.getOrNull()
}

/** A preload counts toward the five-page budget; pinned downloads have their own ownership. */
class TelevisionPageWindow(private val capacity: Int = 5) {
    init { require(capacity > 0) }
    private val entries = LinkedHashSet<String>()
    val keys: List<String> get() = entries.toList()
    fun include(key: String): List<String> {
        require(key.isNotBlank())
        entries.remove(key)
        entries.add(key)
        while (entries.size > capacity) entries.remove(entries.first())
        return keys
    }
    fun clear() { entries.clear() }
}
