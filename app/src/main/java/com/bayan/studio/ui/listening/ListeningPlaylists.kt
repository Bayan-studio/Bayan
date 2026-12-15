package com.bayan.studio.ui.listening

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

internal data class ListeningPlaylist(val id: String, val name: String, val tracks: List<ListeningTrack> = emptyList())

internal class ListeningPlaylistStore(context: Context) {
    private val file = AtomicFile(File(context.applicationContext.filesDir, "listening-playlists.json"))

    suspend fun load(): List<ListeningPlaylist> = withContext(Dispatchers.IO) {
        val bytes = try { file.readFully() } catch (error: FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return@withContext emptyList()
        }
        decodeListeningPlaylists(bytes.toString(Charsets.UTF_8))
    }

    suspend fun save(playlists: List<ListeningPlaylist>) = withContext(Dispatchers.IO) {
        val bytes = encodeListeningPlaylists(playlists).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
        check(file.readFully().contentEquals(bytes))
        com.bayan.studio.data.DeviceRecordingChanges.changed()
    }
}

internal fun encodeListeningTracks(tracks: List<ListeningTrack>) = JSONArray(tracks.map { track -> JSONObject().apply {
    put("source", track.id.sourceId)
    put("reader", track.id.readerId)
    put("chapter", track.id.chapterId)
    track.id.ayahs?.let {
        put("firstAyah", it.first)
        put("lastAyah", it.last)
    }
    put("title", track.title)
    put("readerName", track.readerName)
    put("readerDetail", track.readerDetail)
    put("sourceName", track.sourceName)
    put("portraitUrl", track.portraitUrl)
    put("personKey", track.personKey)
} })

internal fun decodeListeningTracks(rows: JSONArray): List<ListeningTrack> = List(rows.length()) { index ->
    val track = rows.getJSONObject(index)
    val ayahs = if (track.has("firstAyah") || track.has("lastAyah")) {
        ListeningAyahRange(track.getInt("firstAyah"), track.getInt("lastAyah"))
    } else null
    ListeningTrack(
        ListeningTrackId(track.getString("source"), track.getString("reader"), track.getString("chapter"), ayahs),
        track.getString("title"), track.getString("readerName"), track.text("readerDetail"), track.getString("sourceName"),
        track.text("portraitUrl")?.let(::httpsListeningUrl), track.text("personKey"),
    )
}

internal fun encodeListeningPlaylists(playlists: List<ListeningPlaylist>): String = JSONObject().apply {
    put("version", 1)
    put("playlists", JSONArray(playlists.map { playlist -> JSONObject().apply {
        put("id", playlist.id)
        put("name", playlist.name)
        put("tracks", encodeListeningTracks(playlist.tracks))
    } }))
}.toString()

internal fun decodeListeningPlaylists(text: String): List<ListeningPlaylist> {
    val document = JSONObject(text)
    require(document.getInt("version") == 1)
    val playlists = document.getJSONArray("playlists")
    return List(playlists.length()) { index ->
        val list = playlists.getJSONObject(index)
        ListeningPlaylist(list.getString("id"), list.getString("name"), decodeListeningTracks(list.getJSONArray("tracks")))
    }
}
