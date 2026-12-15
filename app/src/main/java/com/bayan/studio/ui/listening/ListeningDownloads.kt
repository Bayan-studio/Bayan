package com.bayan.studio.ui.listening

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bayan.studio.data.DownloadTransfer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

internal data class ListeningDownloadProgress(
    val playlistId: String,
    val track: ListeningTrack,
    val completed: Int,
    val total: Int,
    val transfer: DownloadTransfer,
    val retainedBytes: Long,
    val measuring: Boolean = false,
    val singleBody: Boolean = false,
    val pausing: Boolean = false,
)

internal class ListeningDownloads(
    private val store: ListeningDownloadStore,
    private val scope: CoroutineScope,
    private val sourceFor: (String) -> ListeningSource?,
) {
    var inventory by mutableStateOf<Map<String, Map<ListeningTrackId, Long>>>(emptyMap())
        private set
    var progress by mutableStateOf<ListeningDownloadProgress?>(null)
        private set
    var removingId by mutableStateOf<String?>(null)
        private set
    var errors by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    private var downloadJob: Job? = null

    suspend fun localRecordingOrigin(playlistId: String, track: ListeningTrackId): String? =
        store.localRecordingOrigin(playlistId, track)

    suspend fun localPartOrigins(playlistId: String, track: ListeningTrackId, count: Int): List<Uri>? =
        store.localPartOrigins(playlistId, track, count)

    fun locksPlaylist(id: String): Boolean = progress?.playlistId == id || removingId == id

    suspend fun restore(playlists: List<ListeningPlaylist>) {
        inventory = store.restore(playlists)
    }

    suspend fun localParts(playlistId: String, track: ListeningTrackId): List<Uri>? {
        val wasIndexed = track in inventory[playlistId].orEmpty()
        val parts = store.localParts(playlistId, track)
        if (parts == null && wasIndexed) {
            setInventory(playlistId, inventory[playlistId].orEmpty() - track)
        }
        return parts
    }

    fun start(playlist: ListeningPlaylist) = startSelection(playlist, playlist.tracks)

    fun startTrack(playlist: ListeningPlaylist, track: ListeningTrack) {
        val member = playlist.tracks.firstOrNull { it.id == track.id } ?: return
        startSelection(playlist, listOf(member))
    }

    fun startSelection(playlist: ListeningPlaylist, tracks: List<ListeningTrack>) {
        if (progress != null || removingId != null) return
        val known = inventory[playlist.id].orEmpty()
        val requested = tracks.distinctBy { it.id }
        val pending = requested.filterNot { it.id in known }
        val first = pending.firstOrNull() ?: return
        val transfer = DownloadTransfer()
        val measure = pending.none { it.id.startsWithOpening() } && pending.size in 1..114 && (pending.size <= 8 || pending.all { it.id.ayahs == null })
        progress = ListeningDownloadProgress(playlist.id, first, requested.size - pending.size, requested.size, transfer,
            requested.sumOf { known[it.id] ?: 0L }, measuring = measure)
        errors = errors - playlist.id
        downloadJob = scope.launch(transfer) {
            try {
                val planned = if (measure) withTimeoutOrNull(20_000) {
                    val recordings = pending.associate { it.id to optionalDownloadMetadata { resolveParts(it.id) } }
                    val parts = recordings.values.filterNotNull().flatten()
                    if (recordings.values.all { it != null } && parts.size in 2..114) transfer.expect(measureParts(parts))
                    recordings
                }.orEmpty() else emptyMap()
                progress = progress?.copy(measuring = false)
                for (track in pending) {
                    progress = progress?.copy(track = track)
                    val bytes = store.download(playlist.id, track.id, sourceFor(track.id.sourceId)) { id ->
                        (planned[id] ?: resolveParts(id)).also { parts ->
                            withContext(Dispatchers.Main.immediate) {
                                progress = progress?.copy(singleBody = pending.size == 1 && parts.size == 1 && !id.startsWithOpening())
                            }
                        }
                    }
                    setInventory(playlist.id, inventory[playlist.id].orEmpty() + (track.id to bytes))
                    progress = progress?.let { it.copy(completed = it.completed + 1) }
                }
                transfer.complete()
            } catch (_: TimeoutCancellationException) {
                errors = errors + (playlist.id to "انتهت مهلة التنزيل. تحقّق من الاتصال ثم تابع.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors = errors + (playlist.id to error.downloadMessage("تعذّر تنزيل التلاوة. تحقّق من الاتصال والمساحة المتاحة."))
            } finally {
                withContext(NonCancellable) {
                    try {
                        setInventory(playlist.id, store.inventory(playlist))
                    } finally {
                        progress = null
                    }
                }
            }
        }
    }

    private suspend fun resolveParts(id: ListeningTrackId): List<Uri> {
        store.findRecording(id)?.let { return it.parts }
        val source = sourceFor(id.sourceId) ?: error("مصدر هذه التلاوة غير متاح.")
        return withTimeout(45_000) { source.recordingParts(id) }
    }

    private suspend fun measureParts(parts: List<Uri>): Long? = coroutineScope {
        val permits = Semaphore(6)
        val sizes = parts.distinct().map { uri ->
            async { uri to permits.withPermit { optionalDownloadMetadata { store.sizeOf(uri) } } }
        }.awaitAll().toMap()
        parts.map { sizes[it] ?: return@coroutineScope null }.sum()
    }

    private suspend fun <T> optionalDownloadMetadata(block: suspend () -> T): T? = try { block() }
        catch (_: TimeoutCancellationException) { null }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }

    fun pause() {
        val current = progress ?: return
        progress = current.copy(pausing = true)
        downloadJob?.cancel()
    }

    fun remove(playlist: ListeningPlaylist, track: ListeningTrackId? = null, beforeRemove: () -> Unit) {
        if (progress != null || removingId != null) return
        removingId = playlist.id
        errors = errors - playlist.id
        beforeRemove()
        scope.launch {
            try {
                store.delete(playlist.id, track)
                if (track == null) inventory = inventory - playlist.id
                else setInventory(playlist.id, inventory[playlist.id].orEmpty() - track)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                errors = errors + (playlist.id to error.downloadMessage("تعذّر حذف التنزيل. حاول مرة أخرى."))
                setInventory(playlist.id, store.inventory(playlist))
            } finally {
                removingId = null
            }
        }
    }

    suspend fun discardRemoved(previous: ListeningPlaylist, current: ListeningPlaylist?): Boolean {
        val remaining = current?.tracks?.map { it.id }?.toSet().orEmpty()
        val removed = previous.tracks.map { it.id }.filterNot { it in remaining }
        if (current != null && removed.isEmpty()) return true
        var deleted = true
        try {
            if (current == null) store.delete(previous.id)
            else removed.forEach { store.delete(previous.id, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            deleted = false
        }
        if (current == null) {
            inventory = inventory - previous.id
            errors = errors - previous.id
        } else {
            setInventory(current.id, inventory[current.id].orEmpty().filterKeys { it in remaining })
        }
        return deleted
    }

    private fun setInventory(id: String, tracks: Map<ListeningTrackId, Long>) {
        inventory = inventory + (id to tracks)
    }

    private fun Exception.downloadMessage(fallback: String): String =
        message?.takeIf { text -> text.any { it in '\u0600'..'\u06ff' } } ?: fallback
}
