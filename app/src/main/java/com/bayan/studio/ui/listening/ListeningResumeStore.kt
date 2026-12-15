package com.bayan.studio.ui.listening

import android.content.Context
import org.json.JSONArray
import java.util.UUID

/** Times are relative to the Media3 item (including its clipping configuration). */
internal data class ListeningResumePoint(
    val index: Int, val part: Int = 0, val positionMs: Long = 0, val durationMs: Long = 0,
    val partCount: Int = 1, val layout: String? = null, val ayah: Int? = null, val ayahOffsetMs: Long = 0,
    val inOpening: Boolean = false,
) {
    fun target(newLayout: String, itemCount: Int, positions: List<ListeningVerseTiming>): ListeningVersePosition? {
        if (layout == null || positionMs == 0L && part == 0) return ListeningVersePosition(1)
        if (newLayout == layout && partCount == itemCount && part in 0 until itemCount)
            return ListeningVersePosition(ayah ?: 1, positionMs, part)
        val verse = positions.firstOrNull { it.number == ayah } ?: return null
        val offset = verse.endMs?.let { ayahOffsetMs.coerceIn(0, (it - verse.startMs - 1).coerceAtLeast(0)) } ?: ayahOffsetMs
        return ListeningVersePosition(verse.number, verse.startMs + offset, verse.mediaItemIndex)
    }
}

internal data class ListeningResumeSession(
    val token: String, val queue: List<ListeningTrack>, val playlistId: String?, val point: ListeningResumePoint,
)

/** The large queue is written once per selection. The small cursor is bound to that exact queue. */
internal class ListeningResumeStore(context: Context) {
    private val queue = context.getSharedPreferences("listening-queue-v1", Context.MODE_PRIVATE)
    private val cursor = context.getSharedPreferences("listening-position-v1", Context.MODE_PRIVATE)

    fun newQueue(tracks: List<ListeningTrack>, playlistId: String?): String {
        val token = UUID.randomUUID().toString()
        queue.edit().putString("token", token).putString("tracks", encodeListeningTracks(tracks).toString())
            .putString("playlistId", playlistId).apply()
        return token
    }

    fun save(token: String, point: ListeningResumePoint, durable: Boolean) {
        val edit = cursor.edit().putString("token", token).putInt("index", point.index).putInt("part", point.part)
            .putLong("position", point.positionMs).putLong("duration", point.durationMs).putInt("parts", point.partCount)
            .putString("layout", point.layout).putInt("ayah", point.ayah ?: 0).putLong("ayahOffset", point.ayahOffsetMs)
            .putBoolean("inOpening", point.inOpening)
        if (durable) edit.commit() else edit.apply()
    }

    fun read(): ListeningResumeSession? = runCatching {
        val token = cursor.getString("token", null) ?: return null
        if (queue.getString("token", null) != token) return null
        val tracks = decodeListeningTracks(JSONArray(queue.getString("tracks", null) ?: return null))
        val point = ListeningResumePoint(cursor.getInt("index", -1), cursor.getInt("part", 0),
            cursor.getLong("position", 0), cursor.getLong("duration", 0), cursor.getInt("parts", 1),
            cursor.getString("layout", null), cursor.getInt("ayah", 0).takeIf { it > 0 }, cursor.getLong("ayahOffset", 0),
            cursor.getBoolean("inOpening", false))
        if (point.index !in tracks.indices || point.part !in 0 until point.partCount || point.positionMs < 0 ||
            point.durationMs < 0 || point.ayahOffsetMs < 0) return null
        ListeningResumeSession(token, tracks, queue.getString("playlistId", null), point)
    }.getOrNull()

    fun clear() {
        // An explicit Stop must survive immediate process removal, even if an older apply is queued.
        cursor.edit().clear().commit()
        queue.edit().clear().apply()
    }
}
