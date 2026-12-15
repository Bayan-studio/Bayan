package com.bayan.studio.ui.listening

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.PUBLISHER_METADATA_AGE_MS
import com.bayan.studio.data.ReaderTimingLookup
import com.bayan.studio.data.QuranPageAudioRepository
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.StoredPagePlayback
import com.bayan.studio.data.quranWordTokens
import com.bayan.studio.data.publishedQuranWords
import com.bayan.studio.data.quranPublisherTokens
import com.bayan.studio.data.independentWordClocks
import com.bayan.studio.studio.ListeningPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.random.Random

internal sealed interface ListeningLoad<out T> {
    data object Idle : ListeningLoad<Nothing>
    data object Loading : ListeningLoad<Nothing>
    data class Ready<T>(val value: T) : ListeningLoad<T>
    data class Error(val message: String) : ListeningLoad<Nothing>
}

internal enum class ListeningPhase { LOADING, PLAYING, PAUSED, ENDED, ERROR }

internal data class ListeningArchiveState(
    val page: ListeningArchivePage? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val visited: Set<String> = emptySet(),
)

internal data class ListeningPlayback(
    val track: ListeningTrack? = null,
    val phase: ListeningPhase = ListeningPhase.PAUSED,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val willPlay: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val canSeek: Boolean = false,
    val failure: String? = null,
    val partNumber: Int? = null,
    val partCount: Int? = null,
    val awaitingResume: Boolean = false,
    val inOpening: Boolean = false,
    val openingBlocked: Boolean = false,
) {
    val showsPause: Boolean get() = phase == ListeningPhase.PLAYING || phase == ListeningPhase.LOADING && willPlay
    val canChooseVerse: Boolean get() = openingBlocked || !awaitingResume && phase != ListeningPhase.ERROR && (canSeek || partNumber != null)
    val canReadVerseTiming: Boolean get() = !awaitingResume && phase != ListeningPhase.ERROR &&
        (phase != ListeningPhase.LOADING || durationMs > 0 || partNumber != null)
}

internal data class ListeningSyncedVerse(val timing: ListeningVerseTiming, val text: String, val words: List<String>) {
    val hasWordTiming: Boolean get() = timing.words.isNotEmpty()

    fun withPublisherText(chapter: Int, published: List<String>?): ListeningSyncedVerse {
        val grouped = published?.let { publishedQuranWords(text, it) } ?: quranPublisherTokens(chapter, timing.number, words)
        val compound = grouped.indexOfFirst { ' ' in it && quranWordTokens(it).size > 1 }
        val positions = if (compound >= 0) timing.words.map { it.wordIndex }.toSet() else emptySet()
        val lexical = if (compound >= 0) grouped.flatMap(::quranWordTokens) else grouped
        fun complete(size: Int) = positions.size == size && positions.all { it in 1..size }
        val separate = compound >= 0 && complete(lexical.size)
        val tokens = if (separate) lexical else grouped
        val valid = timing.words.takeIf { independentWordClocks(tokens, it) }.orEmpty()
        if (tokens == words && valid == timing.words) return this
        return copy(timing = timing.copy(words = valid), words = tokens)
    }
}

internal fun List<ListeningSyncedVerse>.activeAt(state: ListeningPlayback): ListeningSyncedVerse? {
    val item = (state.partNumber ?: 1) - 1
    val position = state.positionMs
    val index = indexOfLast { it.timing.mediaItemIndex == item && it.timing.startMs <= position }
    val closest = if (index >= 0) index else indexOfFirst { it.timing.mediaItemIndex == item }
    if (closest < 0) return null
    var active: ListeningSyncedVerse? = null
    var latestStart = -1L
    // A word can begin before its own ayah summary or continue after it.
    for (candidate in maxOf(0, closest - 1)..minOf(lastIndex, closest + 1)) {
        val verse = this[candidate]
        if (verse.timing.mediaItemIndex != item) continue
        for (word in verse.timing.words) {
            if (word.startMs >= latestStart && position in word.startMs until word.endMs) {
                latestStart = word.startMs
                active = verse
            }
        }
    }
    return active ?: getOrNull(index)
}

internal class ListeningViewModel(
    application: Application,
    private val currentSources: () -> Map<String, ListeningSource>,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, ListeningSourceDirectory.from(application)::current)

    private val sources get() = currentSources()
    val listeningProviders = com.bayan.studio.ui.listening.listeningProviders
    private val loadedCatalogs = mutableMapOf<String, ListeningCatalog>()
    private val catalogCheckedAt = mutableMapOf<String, Long>()
    private val catalogPermits = Semaphore(3)
    private val textRepository = QuranRepository(application)
    private val pageAudio = QuranPageAudioRepository(application)
    private val openingResolver = ListeningOpeningResolver(application, pageAudio, textRepository)
    private var opening: ListeningOpening? = null
    private var requestedInteriorTime: Long? = null
    val openingText: String? get() {
        if (playback.inOpening) return opening?.caption(playback.positionMs)
        if ((playback.partNumber ?: 1) != 1) return null
        val first = (synchronizedText as? ListeningLoad.Ready)?.value?.firstOrNull()?.timing ?: downloadedClocks.firstOrNull()
        return first?.recordingOpening?.caption(playback.positionMs)?.takeIf { first.number == 1 }
    }
    val canPickSourceTime get() = playback.openingBlocked && recordingLayout == "recording"
    private val openingItems: Int get() = opening?.itemCount ?: 0
    private fun isIntro(player: Player): Boolean {
        val intro = opening ?: return false
        return if (intro.original) player.currentMediaItemIndex == 0 && player.currentPosition < intro.bodyStart
            else player.currentMediaItemIndex in 0 until intro.itemCount
    }
    private fun partIndex(player: Player) = (player.currentMediaItemIndex - openingItems).coerceAtLeast(0)
    private fun bodyOffset(player: Player) = opening?.takeUnless { it.original }?.let {
        when (player.currentMediaItemIndex) { openingItems -> it.bodyStart; 1 -> it.leadMs; else -> 0L }
    } ?: 0L
    private fun logicalPosition(player: Player) = player.currentPosition.coerceAtLeast(0) + bodyOffset(player)
    private var pagePlayback: StoredPagePlayback? = null
    private val publicAssets = PublicAssetCache.from(application)
    private val playlistStore = ListeningPlaylistStore(application)
    private val resumeStore = ListeningResumeStore(application)
    private var sessionToken: String? = null
    private var pendingResume: ListeningResumePoint? = null
    private var recordingLayout: String? = null
    private var lastSavedPoint: ListeningResumePoint? = null
    private var lastCheckpointAt = 0L
    var loadingResume by mutableStateOf(true)
        private set
    var openRestoredPlayer by mutableStateOf(false)
        private set
    private val deviceDownloads = ListeningDownloadStore(application)
    val downloads = ListeningDownloads(deviceDownloads, viewModelScope) { sources[it] }
    private var player: ExoPlayer? = null
    private var queue: List<ListeningTrack> = emptyList()
    private var queueIndex = 0
    var televisionQueueName by mutableStateOf<String?>(null)
        private set
    private var repeatTelevisionQueue = false
    private var foreground = true
    private var televisionBackground by mutableStateOf(false)
    internal var pageTelevisionOwnsAudio by mutableStateOf(false)
    val usesMediaService: Boolean get() = !pageTelevisionOwnsAudio && (televisionQueueName == null || televisionBackground)
    private var requestId = 0L
    private var mediaRequest: Job? = null
    private var verseRequest: Job? = null
    private var wordFormsRequest: Job? = null
    private var recordingOrigin: String? = null
    private var recordingPartOrigins: List<Uri> = emptyList()
    private var downloadedClocks: List<ListeningVerseTiming> = emptyList()
    var synchronizedTextVisible = false
    private val readerRequests = mutableMapOf<String, Job>()
    private val archives = mutableStateMapOf<String, ListeningArchiveState>()
    fun archiveState(reader: ListeningReader) = archives[reader.key] ?: ListeningArchiveState()
    var catalogWindow by mutableLongStateOf(publicAssets.publisherWindow())
        private set
    private var playlistRequest: Job? = null
    private var discoveryRequest: Job? = null
    private var positionUpdates: Job? = null

    var catalog by mutableStateOf<ListeningLoad<ListeningCatalog>>(ListeningLoad.Idle)
        private set
    var catalogChecks by mutableStateOf(emptyMap<String, ListeningCatalogCheck>())
        private set
    val catalogPendingSourceIds by derivedStateOf { catalogChecks.filterValues { it == ListeningCatalogCheck.LOADING }.keys }
    val catalogUnavailableSourceIds by derivedStateOf { catalogChecks.filterValues { it == ListeningCatalogCheck.FAILED }.keys }
    val catalogSourceIds get() = sources.keys
    var readerEditions by mutableStateOf<Map<String, ListeningLoad<List<ListeningReader>>>>(emptyMap())
        private set
    var readerChapters by mutableStateOf<Map<String, ListeningLoad<Set<String>>>>(emptyMap())
        private set
    var playlists by mutableStateOf<ListeningLoad<List<ListeningPlaylist>>>(ListeningLoad.Idle)
        private set
    var playingSavedPlaylistId by mutableStateOf<String?>(null)
        private set
    var playlistSaving by mutableStateOf(false)
        private set
    var playlistNotice by mutableStateOf<String?>(null)
        private set
    var playlistWriteError by mutableStateOf<String?>(null)
        private set
    var playback by mutableStateOf(ListeningPlayback())
        private set
    var versePositions by mutableStateOf<ListeningLoad<List<ListeningVersePosition>>>(ListeningLoad.Idle)
        private set
    var synchronizedText by mutableStateOf<ListeningLoad<List<ListeningSyncedVerse>>>(ListeningLoad.Idle)
        private set
    val hasPlayback by derivedStateOf { playback.track != null }
    val playbackQueue: List<ListeningTrack> get() = queue
    val playbackQueueIndex: Int get() = queueIndex
    var discoveryStart by mutableStateOf<ListeningLoad<Unit>>(ListeningLoad.Idle)
        private set
    var discoverySourceId by mutableStateOf<String?>(null)
        private set

    init { restoreListeningSession(openPlayer = true) }

    private fun restoreListeningSession(openPlayer: Boolean) {
        val generation = requestId
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { resumeStore.read() }
            if (saved != null && requestId == generation && televisionQueueName == null) {
                val point = saved.point
                sessionToken = saved.token
                queue = saved.queue
                queueIndex = point.index
                playingSavedPlaylistId = saved.playlistId
                pendingResume = point
                lastSavedPoint = point
                playback = ListeningPlayback(queue[queueIndex], ListeningPhase.PAUSED, point.positionMs, point.durationMs,
                    hasPrevious = queueIndex > 0, hasNext = queueIndex < queue.lastIndex,
                    partNumber = (point.part + 1).takeIf { point.partCount > 1 },
                    partCount = point.partCount.takeIf { it > 1 }, awaitingResume = true)
                openRestoredPlayer = openPlayer
            }
            loadingResume = false
        }
    }

    fun restoredPlayerOpened() { openRestoredPlayer = false }

    fun savePlaybackPosition(durable: Boolean = false) {
        val token = sessionToken ?: return
        val point = pendingResume ?: run {
            val current = player?.takeIf { it.currentMediaItem?.mediaId == requestId.toString() &&
                it.playbackState != Player.STATE_ENDED } ?: return
            val part = partIndex(current)
            val position = logicalPosition(current)
            val isOpening = isIntro(current)
            val timings = (versePositions as? ListeningLoad.Ready)?.value
            val ayah = timings?.lastOrNull { it.mediaItemIndex == part && it.positionMs <= position }
                ?: pagePlayback?.verses?.lastOrNull { it.timing.mediaItemIndex == part && it.timing.startMs <= position }?.timing?.seekPosition()
                ?: downloadedClocks.lastOrNull { it.mediaItemIndex == part && it.startMs <= position }?.seekPosition()
                ?: if (recordingLayout == "ayahs") ListeningVersePosition((playback.track?.id?.ayahs?.first ?: 1) + part) else null
            ListeningResumePoint(queueIndex, part, position, current.duration.coerceAtLeast(0) + bodyOffset(current),
                (current.mediaItemCount - openingItems).coerceAtLeast(1), recordingLayout, ayah?.number.takeUnless { isOpening },
                ayah?.let { position - it.positionMs } ?: 0, isOpening)
        }
        resumeStore.save(token, point, durable)
        lastSavedPoint = point
        lastCheckpointAt = SystemClock.elapsedRealtime()
    }

    fun taskRemoved() {
        if (televisionQueueName != null) { stopTelevisionQueue(); return }
        if (!hasPlayback || playback.phase == ListeningPhase.ENDED) return
        pausePlayback()
        savePlaybackPosition(durable = true)
        openRestoredPlayer = true
    }

    fun enter() {
        loadPlaylists()
    }

    fun stopPlayback() {
        if (televisionQueueName != null) {
            stopTelevisionQueue()
            return
        }
        resumeStore.clear()
        sessionToken = null
        pendingResume = null
        lastSavedPoint = null
        openRestoredPlayer = false
        releasePlayback()
    }

    private fun releasePlayback() {
        playingSavedPlaylistId = null
        requestId++
        mediaRequest?.cancel()
        clearVersePositions()
        positionUpdates?.cancel()
        player?.release()
        player = null
        cancelDiscoverySetup()
        queue = emptyList()
        playback = ListeningPlayback()
    }

    fun cancelDiscoverySetup() {
        discoveryRequest?.cancel()
        discoveryStart = ListeningLoad.Idle
        discoverySourceId = null
    }

    fun pausePlayback() {
        playback = playback.copy(willPlay = false, phase = if (playback.phase == ListeningPhase.PLAYING)
            ListeningPhase.PAUSED else playback.phase)
        player?.pause()
        savePlaybackPosition()
    }

    /** A pending source request must not acquire focus after the TV decoder takes ownership. */
    internal fun suspendForTelevision() {
        pausePlayback()
        savePlaybackPosition(durable = true)
        requestId++
        mediaRequest?.cancel(); mediaRequest = null
        positionUpdates?.cancel(); positionUpdates = null
        player?.pause()
    }

    fun loadCatalog() {
        val initial = sources.values.filter { it.publishesChapterIndex }.mapTo(linkedSetOf()) { it.id }
        playback.track?.let { initial.add(it.id.sourceId) }
        loadSources(initial.ifEmpty { sources.keys })
    }

    fun loadFullCatalog() = loadSources(sources.keys)

    suspend fun readerTiming(reader: ListeningReader, chapter: Int? = null): ReaderTiming? =
        sources[reader.sourceId]?.let { ReaderTimingLookup.timing(it, reader, chapter) }

    fun loadCatalogSource(id: String) = loadSources(setOf(id))

    fun retryCatalogSource(id: String) {
        publicAssets.refreshPublishers()
        catalogCheckedAt.remove(id)
        loadSources(setOf(id), retry = true)
    }

    fun retryUnavailableSources() {
        val failed = catalogUnavailableSourceIds
        publicAssets.refreshPublishers()
        failed.forEach(catalogCheckedAt::remove)
        loadSources(failed, retry = true)
    }

    private fun refreshReaderDetails() {
        val current = publicAssets.publisherWindow()
        if (catalogWindow == current) return
        readerRequests.values.forEach(Job::cancel)
        readerRequests.clear()
        archives.clear()
        readerEditions = emptyMap()
        readerChapters = emptyMap()
        catalogWindow = current
    }

    private fun loadSources(sourceIds: Set<String>, retry: Boolean = false) {
        refreshReaderDetails()
        val now = android.os.SystemClock.elapsedRealtime()
        val requested = sourceIds.filter { sourceId ->
            sourceId in sources && sourceId !in catalogPendingSourceIds &&
                (catalogCheckedAt[sourceId]?.let { now - it >= PUBLISHER_METADATA_AGE_MS } != false ||
                    retry && sourceId in catalogUnavailableSourceIds)
        }
        if (requested.isEmpty()) return
        catalogChecks += requested.associateWith { ListeningCatalogCheck.LOADING }
        if (loadedCatalogs.isEmpty()) catalog = ListeningLoad.Loading
        requested.forEach { sourceId ->
            viewModelScope.launch {
                val result = try {
                    catalogPermits.withPermit {
                        withTimeout(30_000) { sources.getValue(sourceId).catalog() }
                    }
                } catch (_: TimeoutCancellationException) { null }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { null }
                catalogCheckedAt[sourceId] = android.os.SystemClock.elapsedRealtime()
                if (result != null) {
                    loadedCatalogs[sourceId] = result
                    catalogChecks += sourceId to ListeningCatalogCheck.READY
                    updateCatalog()
                } else {
                    catalogChecks += sourceId to ListeningCatalogCheck.FAILED
                    if (loadedCatalogs.isEmpty() && catalogPendingSourceIds.isEmpty()) {
                        catalog = ListeningLoad.Error("تعذّر تحميل فهرس التلاوات. تحقق من الاتصال.")
                    }
                }
            }
        }
    }

    private fun updateCatalog() {
        val catalogs = sources.keys.mapNotNull(loadedCatalogs::get)
        val readers = catalogs.flatMap { it.readers }.distinctBy { it.key }.withPublishedPeople()
        val portraits = readers.filter { it.portraitUrl != null }.associateBy { it.personKey }
        catalog = ListeningLoad.Ready(ListeningCatalog(
            catalogs.flatMap { it.chapters }.distinctBy { it.id }.sortedBy { it.id.toIntOrNull() },
            readers.map { reader -> if (reader.portraitUrl != null) reader else
                reader.copy(portraitUrl = portraits[reader.personKey]?.portraitUrl) },
        ))
        val directory = readers.associateBy { it.key }
        fun updated(track: ListeningTrack): ListeningTrack {
            val reader = directory["${track.id.sourceId}:${track.id.readerId}"]
            if (reader != null) return track.withDownloadedReader(reader)
            if (track.id.sourceId != "quran.com" || track.id.sourceId !in loadedCatalogs) return track
            val detail = track.readerDetail?.split(" · ")?.filterNot { it == "تجريبي — وسم من Quran.com" }?.joinToString(" · ")?.ifBlank { null }
            return track.copy(readerDetail = detail)
        }
        queue = queue.map(::updated)
        playback.track?.let { track -> playback = playback.copy(track = updated(track)) }
        (playlists as? ListeningLoad.Ready)?.value?.let { saved ->
            playlists = ListeningLoad.Ready(saved.map { it.copy(tracks = it.tracks.map(::updated)) })
        }
    }

    fun loadEditions(reader: ListeningReader) {
        refreshReaderDetails()
        val current = readerEditions[reader.key]
        if (current is ListeningLoad.Loading || current is ListeningLoad.Ready) return
        readerEditions = readerEditions + (reader.key to ListeningLoad.Loading)
        readerRequests["editions:${reader.key}"] = viewModelScope.launch {
            val result = try {
                val editions = withTimeout(20_000) { sources.getValue(reader.sourceId).editions(reader) }
                ListeningLoad.Ready(editions.map { edition ->
                    edition.copy(portraitUrl = edition.portraitUrl ?: reader.portraitUrl)
                })
            } catch (_: TimeoutCancellationException) {
                ListeningLoad.Error("انتهت مهلة تحميل إصدارات القارئ.")
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) {
                ListeningLoad.Error("تعذّر تحميل إصدارات القارئ من المصدر.")
            }
            readerEditions = readerEditions + (reader.key to result)
        }
    }

    fun loadReader(reader: ListeningReader) {
        refreshReaderDetails()
        if (reader.isArchive) {
            if (!reader.needsEditions && archives[reader.key]?.page == null) loadArchivePage(reader)
            return
        }
        if (readerRequests[reader.key]?.isActive == true || readerChapters[reader.key] is ListeningLoad.Ready) return
        if (reader.chapterIds != null) {
            readerChapters = readerChapters + (reader.key to ListeningLoad.Ready(reader.chapterIds))
            return
        }
        readerChapters = readerChapters + (reader.key to ListeningLoad.Loading)
        readerRequests[reader.key] = viewModelScope.launch {
            val result = try {
                val ids = withTimeout(30_000) { sources.getValue(reader.sourceId).availableChapterIds(reader.id) }
                ListeningLoad.Ready(ids)
            } catch (_: TimeoutCancellationException) {
                ListeningLoad.Error("انتهت مهلة تحميل تلاوات القارئ. تحقق من الاتصال.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ListeningLoad.Error("تعذّر تحميل تلاوات هذا القارئ من المصدر.")
            }
            readerChapters = readerChapters + (reader.key to result)
        }
    }

    fun loadPlaylists() {
        if (playlistRequest?.isActive == true || playlists is ListeningLoad.Ready) return
        playlists = ListeningLoad.Loading
        playlistRequest = viewModelScope.launch {
            playlists = try {
                val saved = playlistStore.load()
                downloads.restore(saved)
                ListeningLoad.Ready(saved)
            }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { ListeningLoad.Error("تعذّر فتح القوائم المحفوظة على الجهاز.") }
            if (loadedCatalogs.isNotEmpty()) updateCatalog()
        }
    }

    fun loadArchivePage(reader: ListeningReader) {
        refreshReaderDetails()
        if (!reader.isArchive || reader.needsEditions) return
        val previous = archiveState(reader)
        if (previous.loading) return
        val cursor = previous.page?.let { it.nextCursor ?: return }
        archives[reader.key] = previous.copy(loading = true, error = null)
        readerRequests[reader.key] = viewModelScope.launch {
            try {
                val next = withTimeout(30_000) { sources.getValue(reader.sourceId).archivePage(reader, cursor) }
                    ?: throw java.io.IOException("لم يتوفر فهرس الأرشيف.")
                require(next.tracks.all { it.id.sourceId == reader.sourceId && it.id.readerId == reader.id })
                val visited = if (cursor == null) previous.visited else previous.visited + cursor
                val items = (previous.page?.tracks.orEmpty() + next.tracks).distinctBy { it.id }
                val nextCursor = next.nextCursor?.takeIf { it.isNotBlank() && it !in visited }
                archives[reader.key] = ListeningArchiveState(ListeningArchivePage(items, nextCursor), visited = visited)
            } catch (changed: StaleListeningArchiveCursor) {
                archives[reader.key] = ListeningArchiveState(error = changed.message)
            } catch (_: TimeoutCancellationException) {
                archives[reader.key] = previous.copy(loading = false, error = "انتهت مهلة تحميل تسجيلات الأرشيف.")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                archives[reader.key] = previous.copy(loading = false, error = "تعذّر تحميل تسجيلات الأرشيف من المصدر.")
            }
        }
    }

    fun recordingsForReader(
        reader: ListeningReader,
        sourceChapters: List<ListeningChapter> = (catalog as? ListeningLoad.Ready)?.value?.chapters.orEmpty(),
    ): ListeningLoad<List<ListeningTrack>> {
        if (reader.isArchive) {
            val state = archiveState(reader)
            return when {
                state.page != null -> ListeningLoad.Ready(state.page.tracks)
                state.error != null -> ListeningLoad.Error(state.error)
                state.loading -> ListeningLoad.Loading
                else -> ListeningLoad.Idle
            }
        }
        return when (val chapters = readerChapters[reader.key]) {
            null, ListeningLoad.Idle -> ListeningLoad.Idle
            ListeningLoad.Loading -> ListeningLoad.Loading
            is ListeningLoad.Error -> chapters
            is ListeningLoad.Ready -> {
                val tracks = sourceChapters.filter { it.id in chapters.value }.map(reader::track)
                when {
                    tracks.size == chapters.value.size -> ListeningLoad.Ready(tracks)
                    catalogPendingSourceIds.isNotEmpty() -> ListeningLoad.Loading
                    else -> ListeningLoad.Error("تعذّر تحميل فهرس السور الكامل.")
                }
            }
        }
    }

    fun nameError(name: String, existingId: String?): String? {
        val list = (playlists as? ListeningLoad.Ready)?.value.orEmpty()
        return if (list.any { it.id != existingId && it.name.equals(name.trim(), ignoreCase = true) })
            "هذا الاسم مستخدم في قائمة أخرى." else null
    }

    fun savePlaylist(name: String, existingId: String?, tracks: List<ListeningTrack>, onSaved: (String) -> Unit) {
        val trimmed = name.trim()
        if (trimmed.isBlank() || trimmed.length > 80 || nameError(trimmed, existingId) != null) return
        val id = existingId ?: UUID.randomUUID().toString()
        val notice = if (existingId == null && tracks.size == 1) "أُضيفت التلاوة إلى «$trimmed»." else "حُفظت القائمة «$trimmed»."
        editPlaylists(notice, { onSaved(id) }) { list ->
            if (existingId == null) listOf(ListeningPlaylist(id, trimmed, tracks.distinctBy { it.id })) + list
            else list.map { if (it.id == id) it.copy(name = trimmed) else it }
        }
    }

    fun deletePlaylist(id: String, onDeleted: () -> Unit) {
        editPlaylists("حُذفت القائمة.", onDeleted) { list -> list.filterNot { it.id == id } }
    }

    fun addTracks(id: String, tracks: List<ListeningTrack>, onAdded: () -> Unit) {
        val notice = if (tracks.size == 1) "أُضيفت التلاوة إلى القائمة." else "أُضيفت تسجيلات القارئ إلى القائمة."
        editPlaylists(notice, onAdded) { list ->
            list.map { playlist ->
                if (playlist.id == id) playlist.copy(tracks = (playlist.tracks + tracks).distinctBy { it.id })
                else playlist
            }
        }
    }

    fun removeTrack(id: String, track: ListeningTrackId) {
        editPlaylists("أُزيلت التلاوة من القائمة.") { list ->
            list.map { if (it.id == id) it.copy(tracks = it.tracks.filterNot { entry -> entry.id == track }) else it }
        }
    }

    fun clearPlaylistNotice() { playlistNotice = null }
    fun clearPlaylistWriteError() { playlistWriteError = null }

    fun downloadPlaylist(id: String) {
        if (playlistSaving) return
        savedPlaylist(id)?.let(downloads::start)
    }

    fun downloadRecordingCycle(id: String, name: String, tracks: List<ListeningTrack>) {
        loadPlaylists()
        viewModelScope.launch {
            playlistRequest?.join()
            if (playlists !is ListeningLoad.Ready || playlistSaving || downloadsBusy) {
                playlistNotice = "تعذّر بدء تنزيل الدورة الآن. أعد المحاولة بعد إكمال العملية الجارية."
                return@launch
            }
            val existing = savedPlaylist(id)
            // A cycle owns a normal, visible playlist. Keep tracks the user may have added there.
            val complete = (existing?.tracks.orEmpty() + tracks).distinctBy { it.id }
            val wanted = tracks.mapTo(mutableSetOf()) { it.id }
            fun download() { savedPlaylist(id)?.let { downloads.startSelection(it, it.tracks.filter { track -> track.id in wanted }) } }
            if (existing != null && complete == existing.tracks) { download(); return@launch }
            val saved = ListeningPlaylist(id, existing?.name ?: name.trim().ifEmpty { "دورة تلفاز القرآن" }.take(80), complete)
            editPlaylists("حُفظت تلاوات الدورة في القوائم.", ::download) { list -> listOf(saved) + list.filterNot { it.id == id } }
        }
    }

    fun removePlaylistDownload(id: String, track: ListeningTrackId? = null) {
        if (playlistSaving) return
        val playlist = savedPlaylist(id) ?: return
        downloads.remove(playlist, track) {
            if (playingSavedPlaylistId == id && (track == null || playback.track?.id == track)) stopPlayback()
        }
    }

    fun playSavedPlaylist(id: String, index: Int = 0) {
        if (downloads.removingId == id) return
        val playlist = savedPlaylist(id) ?: return
        playQueue(playlist.tracks, index, id)
    }

    private fun savedPlaylist(id: String): ListeningPlaylist? =
        (playlists as? ListeningLoad.Ready)?.value?.firstOrNull { it.id == id }

    private fun editPlaylists(message: String, onSaved: () -> Unit = {}, transform: (List<ListeningPlaylist>) -> List<ListeningPlaylist>) {
        val current = (playlists as? ListeningLoad.Ready)?.value ?: return
        if (playlistSaving) return
        val next = transform(current)
        if (next == current) return
        val nextById = next.associateBy { it.id }
        val removed = current.filter { old ->
            val updated = nextById[old.id] ?: return@filter true
            if (updated.tracks == old.tracks) return@filter false
            val ids = updated.tracks.map { it.id }.toSet()
            old.tracks.any { it.id !in ids }
        }
        if (current.any { old -> downloads.locksPlaylist(old.id) && nextById[old.id]?.tracks != old.tracks }) return
        playlistWriteError = null
        playlistSaving = true
        viewModelScope.launch {
            try {
                playlistStore.save(next)
                playlists = ListeningLoad.Ready(next)
                var cleaned = true
                for (previous in removed) {
                    val updated = nextById[previous.id]
                    val activeTrack = playback.track?.id
                    val removedPlayingTrack = activeTrack != null && activeTrack in downloads.inventory[previous.id].orEmpty() &&
                        updated?.tracks?.none { it.id == activeTrack } == true
                    if (playingSavedPlaylistId == previous.id && (updated == null || removedPlayingTrack)) stopPlayback()
                    if (!downloads.discardRemoved(previous, updated)) cleaned = false
                }
                playlistNotice = if (cleaned) message else "$message تعذّر حذف بعض ملفات التنزيل."
                onSaved()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val failure = "تعذّر حفظ التغييرات. حاول مرة أخرى."
                playlistWriteError = failure
                playlistNotice = failure
            } finally {
                playlistSaving = false
            }
        }
    }

    fun play(tracks: List<ListeningTrack>, index: Int = 0) = playQueue(tracks, index, null)

    fun playDownloadedTrack(track: ListeningTrack) {
        val owner = downloads.inventory.entries.firstOrNull { track.id in it.value }?.key
        if (owner != null && downloads.removingId == owner) return
        playQueue(listOf(track), 0, owner)
    }

    fun playTelevisionQueue(name: String, tracks: List<ListeningTrack>, index: Int, repeat: Boolean, background: Boolean) {
        if (index !in tracks.indices) return
        if (televisionQueueName == null) {
            pausePlayback()
            savePlaybackPosition(durable = true)
        }
        televisionBackground = background
        televisionQueueName = name
        repeatTelevisionQueue = repeat
        playingSavedPlaylistId = null
        sessionToken = null
        lastSavedPoint = null
        openRestoredPlayer = false
        cancelDiscoverySetup()
        queue = tracks.toList()
        playIndex(index)
    }

    fun stopTelevisionQueue() {
        if (televisionQueueName == null) return
        releasePlayback()
        televisionQueueName = null
        repeatTelevisionQueue = false
        pendingResume = null
        lastSavedPoint = null
        restoreListeningSession(openPlayer = false)
    }

    fun televisionLifecycle(inForeground: Boolean, background: Boolean) {
        foreground = inForeground
        val newlyEnabled = background && !televisionBackground
        televisionBackground = background
        if (televisionQueueName == null) return
        if (!inForeground && !background) pausePlayback()
        else if (newlyEnabled && playback.showsPause) allowBackgroundPlayback()
    }

    private fun playQueue(tracks: List<ListeningTrack>, index: Int, playlistId: String?) {
        if (index !in tracks.indices) return
        televisionQueueName = null
        repeatTelevisionQueue = false
        playingSavedPlaylistId = playlistId
        cancelDiscoverySetup()
        queue = tracks.toList()
        openRestoredPlayer = false
        sessionToken = resumeStore.newQueue(queue, playlistId)
        playIndex(index)
    }

    fun playRandomReader(sourceId: String? = null, onStarted: () -> Unit) {
        val initialCatalog = (catalog as? ListeningLoad.Ready)?.value ?: return
        cancelDiscoverySetup()
        discoverySourceId = sourceId
        discoveryStart = ListeningLoad.Loading
        discoveryRequest = viewModelScope.launch {
            if (sourceId == null) {
                loadFullCatalog()
                withTimeoutOrNull(12_000) { snapshotFlow { catalogPendingSourceIds.isEmpty() }.first { it } }
            }
            val contents = (catalog as? ListeningLoad.Ready)?.value ?: initialCatalog
            val chapters = contents.chapters.associateBy { it.id }
            val people = contents.readers
                .filter { !it.isArchive && (sourceId == null || it.sourceId == sourceId) }
                .groupBy { it.personKey }.values.shuffled()
            val chosen = withTimeoutOrNull(20_000) {
                people.asSequence().take(10).firstNotNullOfOrNull { editions ->
                    editions.shuffled().firstNotNullOfOrNull { reader ->
                        withTimeoutOrNull(5_000) { randomTrack(reader, chapters) }
                    }
                }
            }
            if (chosen == null) {
                discoveryStart = ListeningLoad.Error("لم تتوفر تلاوة عشوائية الآن. تحقق من الاتصال وأعد المحاولة.")
                return@launch
            }
            discoveryStart = ListeningLoad.Ready(Unit)
            playingSavedPlaylistId = null
            queue = listOf(chosen)
            playIndex(0)
            onStarted()
        }
    }

    private suspend fun randomTrack(reader: ListeningReader, chapters: Map<String, ListeningChapter>): ListeningTrack? {
        val source = sources.getValue(reader.sourceId)
        return try {
            val editions = if (reader.needsEditions) {
                val loaded = (readerEditions[reader.key] as? ListeningLoad.Ready)?.value
                    ?: source.editions(reader).also { readerEditions = readerEditions + (reader.key to ListeningLoad.Ready(it)) }
                loaded.shuffled()
            } else listOf(reader)
            editions.firstNotNullOfOrNull { edition ->
                val sampleFirst = Random.nextBoolean()
                fun trackFor(id: ListeningTrackId): ListeningTrack =
                    edition.track(chapters.getValue(id.chapterId)).copy(id = id)
                suspend fun excerpt(): ListeningTrackId? = try {
                    withTimeoutOrNull(3_000) { source.randomExcerpt(edition.id, chapters.keys, Random.Default) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                if (sampleFirst) excerpt()?.let {
                    return@firstNotNullOfOrNull trackFor(it)
                }
                val available = edition.chapterIds
                    ?: (readerChapters[edition.key] as? ListeningLoad.Ready)?.value
                    ?: source.availableChapterIds(edition.id).also {
                        readerChapters = readerChapters + (edition.key to ListeningLoad.Ready(it))
                    }
                val chapter = available.filter(chapters::containsKey).randomOrNull()
                if (chapter != null) edition.track(chapters.getValue(chapter))
                else if (!sampleFirst) excerpt()?.let(::trackFor)
                else null
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    fun portraitFor(track: ListeningTrack): String? = portraitFor(track.reciterPortrait())

    fun portraitFor(reciter: ReciterPortrait): String? =
        (catalog as? ListeningLoad.Ready)?.value?.readers.orEmpty().publishedPortrait(reciter)

    fun playPause() {
        if (playback.showsPause) pausePlayback() else resumePlayback()
    }

    fun resumePlayback() {
        if (playback.track == null) return
        if (playback.awaitingResume || playback.phase == ListeningPhase.ERROR) {
            playIndex(queueIndex, pendingResume)
            return
        }
        if (!allowBackgroundPlayback()) return
        when (playback.phase) {
            ListeningPhase.ENDED -> playIndex(queueIndex)
            ListeningPhase.LOADING -> {
                playback = playback.copy(willPlay = true)
                player?.takeIf { it.currentMediaItem?.mediaId == requestId.toString() }?.playWhenReady = true
            }
            ListeningPhase.PAUSED, ListeningPhase.PLAYING -> player?.play()
            ListeningPhase.ERROR -> Unit
        }
    }

    fun previous() {
        if (playback.awaitingResume && ((playback.partNumber ?: 1) > 1 || playback.positionMs > 3_000 || !playback.hasPrevious)) {
            val point = pendingResume ?: return
            val start = point.copy(part = 0, positionMs = 0, durationMs = if (point.part == 0) point.durationMs else 0,
                ayah = null, ayahOffsetMs = 0)
            pendingResume = start
            playback = playback.copy(positionMs = 0, durationMs = start.durationMs, partNumber = playback.partNumber?.let { 1 })
            savePlaybackPosition()
            return
        }
        if ((playback.partNumber ?: 1) > 1 || playback.canSeek && playback.positionMs > 3_000L)
            player?.seekToDefaultPosition(0)
        else if (queueIndex > 0) playIndex(queueIndex - 1)
        else player?.seekToDefaultPosition(0)
    }

    fun next() {
        if (queueIndex >= queue.lastIndex) return
        playIndex(queueIndex + 1)
    }

    fun playFromQueue(index: Int) {
        if (index in queue.indices && index != queueIndex) playIndex(index)
    }

    fun seek(position: Long) {
        val current = player ?: return
        if (!playback.canSeek) return
        val target = position.coerceIn(0, playback.durationMs)
        if (isIntro(current) && opening?.original == false) {
            val (index, time) = checkNotNull(opening).itemAt(target)
            current.seekTo(index, time)
        } else current.seekTo((target - bodyOffset(current)).coerceAtLeast(0))
        playback = playback.copy(positionMs = target, inOpening = isIntro(current))
        savePlaybackPosition()
    }

    fun loadVersePositions() {
        val state = playback
        val track = state.track ?: return
        if (track.id.chapterId.chapterOrdinal() == null) {
            versePositions = ListeningLoad.Ready(emptyList())
            synchronizedText = ListeningLoad.Ready(emptyList())
            return
        }
        pagePlayback?.let { pages ->
            if (synchronizedText !is ListeningLoad.Ready) {
                publishVerseText(requestId, track.id.chapterId.chapterOrdinal(), pages.verses)
                versePositions = ListeningLoad.Ready(pages.verses.map { it.timing.seekPosition() })
            }
            return
        }
        if (!state.canReadVerseTiming || synchronizedText is ListeningLoad.Ready || verseRequest?.isActive == true) return
        val origin = recordingOrigin
        val partOrigins = recordingPartOrigins
        val source = sources[track.id.sourceId] ?: return
        val id = requestId
        val parts = state.partCount
        val knownPositions = versePositions as? ListeningLoad.Ready
        if (knownPositions == null) versePositions = ListeningLoad.Loading
        synchronizedText = ListeningLoad.Loading
        verseRequest = viewModelScope.launch {
            try {
                withTimeout(45_000) {
                    val published = when {
                        downloadedClocks.isNotEmpty() -> downloadedClocks
                        parts != null || track.id.ayahs != null -> {
                            val wordClocks = publicAssets.everyAyahPublishedTiming(track.id, partOrigins)
                                .associateBy { it.number }
                            listeningVerseParts(track.id, parts ?: 1).map { part ->
                                wordClocks[part.number] ?: ListeningVerseTiming(part.number, startMs = 0,
                                    endMs = null, mediaItemIndex = part.mediaItemIndex)
                            }
                        }
                        origin != null -> source.synchronizedVerses(track.id, origin)
                            .filter { state.durationMs == 0L || it.startMs < state.durationMs }
                        else -> emptyList()
                    }
                    if (requestId != id) return@withTimeout
                    versePositions = ListeningLoad.Ready(published.map(ListeningVerseTiming::seekPosition))
                    val chapter = track.id.chapterId.chapterOrdinal()
                    val canonicalText = published.isNotEmpty() &&
                        (downloadedClocks.isNotEmpty() || published.all(ListeningVerseTiming::usesQuaTiming) || source.usesCanonicalText(track.id))
                    val verses = if (chapter == null || !canonicalText) emptyList() else {
                        textRepository.ensureChapter(chapter)
                        val textByVerse = textRepository.verses(chapter)
                        withContext(Dispatchers.Default) {
                            published.map { timing ->
                                val text = textByVerse[timing.number - 1].text
                                val tokens = quranWordTokens(text)
                                ListeningSyncedVerse(timing, text, tokens)
                            }
                        }
                    }
                    if (requestId == id) publishVerseText(id, chapter, verses)
                }
            } catch (_: TimeoutCancellationException) {
                synchronizationFailed(id, "انتهت مهلة تحميل توقيت الآيات.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                synchronizationFailed(id, "تعذّر تحميل بيانات المزامنة من المصدر.")
            }
        }
    }

    private fun publishVerseText(id: Long, chapter: Int?, verses: List<ListeningSyncedVerse>) {
        synchronizedText = ListeningLoad.Ready(if (chapter == null) verses else verses.map { it.withPublisherText(chapter, null) })
        if (chapter == null || verses.isEmpty()) return
        wordFormsRequest?.cancel()
        wordFormsRequest = viewModelScope.launch {
            val enriched = try {
                val forms = withTimeoutOrNull(15_000) { textRepository.publishedWords(chapter) } ?: return@launch
                withContext(Dispatchers.Default) { verses.map { it.withPublisherText(chapter, forms[it.timing.number]) } }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { return@launch }
            if (requestId == id) synchronizedText = ListeningLoad.Ready(enriched)
        }
    }

    private fun synchronizationFailed(id: Long, message: String) {
        if (requestId != id) return
        val error = ListeningLoad.Error(message)
        if (versePositions !is ListeningLoad.Ready) versePositions = error
        synchronizedText = error
    }

    fun seekVerse(track: ListeningTrackId, verse: ListeningVersePosition) {
        if (playback.track?.id != track || !playback.canChooseVerse ||
            verse !in (versePositions as? ListeningLoad.Ready)?.value.orEmpty()) return
        if (playback.openingBlocked) {
            if (verse.number > 1) playIndex(queueIndex, ListeningResumePoint(queueIndex, verse.mediaItemIndex,
                verse.positionMs, partCount = playback.partCount ?: 1, layout = recordingLayout, ayah = verse.number))
            return
        }
        val current = player ?: return
        val offset = opening?.takeUnless { it.original }?.bodyStart?.takeIf { verse.mediaItemIndex == 0 } ?: 0
        val target = if (verse.mediaItemIndex == 0 && verse.number == 1) maxOf(verse.positionMs, opening?.bodyStart ?: 0) else verse.positionMs
        current.seekTo(verse.mediaItemIndex + openingItems, (target - offset).coerceAtLeast(0))
        playback = playback.copy(positionMs = target, inOpening = false,
            partNumber = playback.partCount?.let { verse.mediaItemIndex + 1 })
        savePlaybackPosition()
    }

    fun playFromSourceTime(track: ListeningTrackId, seconds: Long) {
        if (playback.track?.id != track || !canPickSourceTime || seconds !in 1 until 86_400) return
        val position = seconds * 1_000
        playIndex(queueIndex, ListeningResumePoint(queueIndex, positionMs = position, layout = "recording"), interiorTime = position)
    }

    private fun clearVersePositions() {
        verseRequest?.cancel()
        wordFormsRequest?.cancel()
        verseRequest = null
        recordingOrigin = null
        recordingPartOrigins = emptyList()
        pagePlayback = null
        opening = null
        downloadedClocks = emptyList()
        versePositions = ListeningLoad.Idle
        synchronizedText = ListeningLoad.Idle
    }

    private fun playIndex(index: Int, resume: ListeningResumePoint? = null, interiorTime: Long? = null) {
        val track = queue.getOrNull(index) ?: return
        queueIndex = index
        val id = ++requestId
        mediaRequest?.cancel()
        clearVersePositions()
        requestedInteriorTime = interiorTime
        positionUpdates?.cancel()
        player?.apply { stop(); clearMediaItems() }
        recordingLayout = null
        pendingResume = resume ?: ListeningResumePoint(index)
        if (sessionToken == null && televisionQueueName == null) sessionToken = resumeStore.newQueue(queue, playingSavedPlaylistId)
        savePlaybackPosition()
        playback = ListeningPlayback(track, ListeningPhase.LOADING, willPlay = true,
            hasPrevious = index > 0, hasNext = index < queue.lastIndex)
        if (!allowBackgroundPlayback()) return
        mediaRequest = viewModelScope.launch {
            try {
                val savedPages = if (resume?.layout?.startsWith("pages:") == true) pageAudio.listeningRecording(track.id) else null
                val local = if (savedPages == null) deviceDownloads.findRecording(track.id, playingSavedPlaylistId) else null
                val pages = savedPages ?: if (local == null) pageAudio.listeningRecording(track.id) else null
                val source = sources[track.id.sourceId]
                val parts = local?.parts ?: pages?.parts?.map { it.uri } ?: withTimeout(30_000) {
                    (source ?: error("مصدر هذه التلاوة غير متاح.")).recordingParts(track.id)
                }
                val origin = if (pages != null) null else local?.origin ?: parts.singleOrNull()?.let { source?.recordingOrigin(track.id, it) }
                if (id != requestId) return@launch
                if (parts.isEmpty()) throw java.io.IOException("لا يحتوي المصدر على ملفات لهذه السورة.")
                recordingOrigin = origin
                recordingPartOrigins = local?.partOrigins ?: if (pages == null) parts else emptyList()
                downloadedClocks = local?.timings.orEmpty()
                pagePlayback = pages
                val layout = when {
                    pages != null -> "pages:" + pages.parts.joinToString("|") {
                        "${it.verses.first().timing.number}-${it.verses.last().timing.number}:${it.startMs}-${it.endMs}"
                    }
                    parts.size > 1 || track.id.ayahs != null && track.id.sourceId in setOf("everyayah.com", "alquran.cloud") -> "ayahs"
                    else -> "recording"
                }
                recordingLayout = layout
                val needsOpening = track.id.startsAtFirstAyah() && (resume == null || resume.inOpening ||
                    resume.part == 0 && resume.positionMs == 0L && (resume.ayah ?: 1) == 1)
                if (needsOpening) opening = resolveOpening(track.id, layout, parts, origin, pages, local, source, id)
                val seek = if (resume == null || resume.inOpening) ListeningVersePosition(1) else {
                    val clocks = when {
                        resume.layout == layout && resume.partCount == parts.size -> emptyList()
                        pages != null -> pages.verses.map(ListeningSyncedVerse::timing)
                        downloadedClocks.isNotEmpty() -> downloadedClocks
                        layout == "ayahs" -> listeningVerseParts(track.id, parts.size).map {
                            ListeningVerseTiming(it.number, 0, null, it.mediaItemIndex)
                        }
                        resume.ayah != null && origin != null && source != null ->
                            withTimeout(30_000) { source.synchronizedVerses(track.id, origin) }
                        else -> emptyList()
                    }
                    resume.target(layout, parts.size, clocks)
                        ?: error("تغيّرت ملفات التسجيل وتعذّر مطابقة الموضع المحفوظ. اختر التلاوة من قائمتها للبدء من جديد.")
                }
                if (id != requestId) return@launch
                val autoPlay = playback.willPlay
                audioPlayer().apply {
                    val body = pages?.mediaItems(id.toString()) ?: parts.map { uri -> MediaItem.Builder().setMediaId(id.toString()).setUri(uri).build() }
                    val intro = opening
                    if (intro == null || intro.original) setMediaItems(body, seek.mediaItemIndex,
                        if (intro != null && resume?.inOpening == true) resume.positionMs else seek.positionMs)
                    else {
                        val (item, time) = intro.itemAt(if (resume?.inOpening == true) resume.positionMs else 0L)
                        setMediaItems(intro.items(body.first(), id.toString()) + intro.body(body), item, time)
                    }
                    prepare()
                    playWhenReady = autoPlay && interiorTime == null
                }
            } catch (error: UnverifiedOpening) {
                if (id == requestId) {
                    val positions = (versePositions as? ListeningLoad.Ready)?.value.orEmpty()
                    versePositions = ListeningLoad.Ready(positions)
                    playbackFailed(error.message ?: missingOpeningBoundary)
                    playback = playback.copy(openingBlocked = true,
                        partCount = if (recordingLayout == "ayahs") positions.size else null)
                }
            } catch (_: TimeoutCancellationException) {
                if (id == requestId) playbackFailed("انتهت مهلة تحميل التلاوة. تحقق من الاتصال.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (id == requestId) playbackFailed(error.message?.takeIf { it.any { ch -> ch in '\u0600'..'\u06ff' } }
                    ?: "تعذّر فتح التلاوة من المصدر. تحقق من الاتصال ثم أعد المحاولة.")
            }
        }
    }

    private suspend fun resolveOpening(
        track: ListeningTrackId, layout: String, parts: List<Uri>, origin: String?,
        pages: StoredPagePlayback?, local: LocalListeningRecording?, source: ListeningSource?, id: Long,
    ): ListeningOpening? {
        if (layout == "ayahs") versePositions = ListeningLoad.Ready(listeningVerseParts(track, parts.size))
        try {
            return withTimeout(45_000) {
                if (layout == "ayahs") {
                    val separate = local?.opening?.takeIf { it.publisherPrelude }
                        ?: openingResolver.publisherPrelude(track, recordingPartOrigins.firstOrNull())
                    if (separate != null) return@withTimeout if (local == null || separate.uri.scheme == "file") separate
                        else deviceDownloads.retainOpening(track, local, separate)
                }
                val clocks = when {
                    pages != null -> pages.verses.map(ListeningSyncedVerse::timing)
                    downloadedClocks.isNotEmpty() -> downloadedClocks
                    layout == "ayahs" -> publicAssets.everyAyahPublishedTiming(track, recordingPartOrigins)
                    origin != null && source != null -> source.synchronizedVerses(track, origin)
                    else -> emptyList()
                }
                if (clocks.isNotEmpty() && id == requestId) {
                    versePositions = ListeningLoad.Ready(clocks.map(ListeningVerseTiming::seekPosition))
                    if (pages == null && (clocks.all(ListeningVerseTiming::usesQuaTiming) || source?.usesCanonicalText(track) == true)) {
                        downloadedClocks = clocks
                        if (local != null) deviceDownloads.retainVerseTiming(track, local, clocks)
                    }
                }
                val first = clocks.firstOrNull()
                val cut = firstRecitedWordStart(first) ?: return@withTimeout first?.takeIf {
                    it.number == 1 && it.mediaItemIndex == 0 && it.startMs > 0
                }?.let { verse ->
                    // A positive ayah boundary keeps this prelude audible on the uncut recording.
                    // It cannot identify what is said there or authorize borrowing a basmalah.
                    val base = pages?.parts?.first()?.startMs ?: 0L
                    ListeningOpening(parts.first(), base, base + verse.startMs, verse.startMs, "", original = true)
                }
                if (cut == 0L && !track.startsWithOpening()) return@withTimeout null
                val resolved = openingResolver.opening(track, cut, parts.first(), first, pages?.parts?.first()?.startMs ?: 0L) {
                    local?.opening?.takeUnless { it.original } ?: deviceDownloads.savedEditionOpening(track, cut)
                }
                if (local == null || resolved.original) resolved else withTimeoutOrNull(8_000) { deviceDownloads.retainOpening(track, local, resolved) } ?: resolved
            }
        } catch (timeout: TimeoutCancellationException) {
            return null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            return null
        }
    }

    private fun allowBackgroundPlayback(): Boolean {
        if (pageTelevisionOwnsAudio) return false
        if (!usesMediaService) {
            if (!foreground) pausePlayback()
            return foreground
        }
        if (ListeningPlaybackService.start(getApplication<Application>())) return true
        playbackFailed("تعذّر بدء خدمة صوت المشغّل. افتح المشغّل وأعد المحاولة.")
        return false
    }

    private fun audioPlayer(): ExoPlayer = player ?: ExoPlayer.Builder(getApplication<Application>())
        .setWakeMode(C.WAKE_MODE_NETWORK).build().also { created ->
        player = created
        created.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        created.setHandleAudioBecomingNoisy(true)
        created.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player.currentMediaItem?.mediaId != requestId.toString() || player.playerError != null) return
                if (player.playbackState == Player.STATE_ENDED && playback.phase != ListeningPhase.ENDED &&
                    !playback.openingBlocked && requestedInteriorTime == null && player.playWhenReady &&
                    (playback.hasNext || repeatTelevisionQueue)) {
                    playIndex(if (playback.hasNext) queueIndex + 1 else 0)
                } else updatePlayback(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (created.currentMediaItem?.mediaId == requestId.toString()) {
                    playbackFailed("تعذّر تشغيل التلاوة. تحقق من الاتصال ثم أعد المحاولة.")
                }
            }
        })
    }

    private fun updatePlayback(player: Player) {
        if (playback.openingBlocked && playback.phase == ListeningPhase.ERROR) return
        val requested = requestedInteriorTime
        if (requested != null && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED)) {
            requestedInteriorTime = null
            val outside = player.duration > 0 && requested >= player.duration
            if (outside || !player.isCurrentMediaItemSeekable || player.currentPosition < requested - 250) {
                pendingResume = ListeningResumePoint(queueIndex)
                savePlaybackPosition()
                playback = playback.copy(phase = ListeningPhase.ERROR, willPlay = false, openingBlocked = true,
                    canSeek = false, durationMs = player.duration.coerceAtLeast(0), failure = if (outside)
                        "الوقت المختار يتجاوز مدة التسجيل (${timecode(player.duration)}). اختر وقتًا أقصر."
                    else "تعذّر الانتقال إلى هذا الموضع في التسجيل. اختر تلاوة أخرى.")
                player.pause()
                return
            }
            if (playback.willPlay) player.play()
        }
        val phase = when {
            player.playbackState == Player.STATE_BUFFERING -> ListeningPhase.LOADING
            player.playbackState == Player.STATE_ENDED -> ListeningPhase.ENDED
            player.isPlaying -> ListeningPhase.PLAYING
            player.playbackState == Player.STATE_READY -> ListeningPhase.PAUSED
            else -> return
        }
        val bodyCount = player.mediaItemCount - openingItems
        val separatedAyahs = bodyCount > 1
        val changedPart = (playback.partNumber ?: 1) != partIndex(player) + 1 || playback.inOpening != isIntro(player)
        playback = playback.copy(phase = phase, positionMs = logicalPosition(player),
            durationMs = player.duration.coerceAtLeast(0) + bodyOffset(player),
            willPlay = if (requestedInteriorTime == null) player.playWhenReady else playback.willPlay,
            canSeek = player.duration > 0 && player.isCurrentMediaItemSeekable,
            partNumber = (partIndex(player) + 1).takeIf { separatedAyahs }, inOpening = isIntro(player),
            partCount = bodyCount.takeIf { separatedAyahs })
        if (phase == ListeningPhase.ENDED) {
            if (sessionToken != null) resumeStore.clear()
            sessionToken = null
            pendingResume = null
            lastSavedPoint = null
        } else if (player.playbackState == Player.STATE_READY) {
            val prepared = pendingResume != null
            pendingResume = null
            if (prepared || changedPart || phase == ListeningPhase.PAUSED) savePlaybackPosition()
        }
        if (phase == ListeningPhase.PLAYING && positionUpdates?.isActive != true) {
            positionUpdates = viewModelScope.launch {
                while (player.isPlaying && player.currentMediaItem?.mediaId == requestId.toString()) {
                    val wordTiming = synchronizedTextVisible &&
                        (synchronizedText as? ListeningLoad.Ready)?.value?.any(ListeningSyncedVerse::hasWordTiming) == true
                    delay(if (wordTiming) 32L else 250L)
                    if (player.isPlaying && player.currentMediaItem?.mediaId == requestId.toString()) {
                        playback = playback.copy(positionMs = logicalPosition(player), inOpening = isIntro(player))
                        if (SystemClock.elapsedRealtime() - lastCheckpointAt >= 1_000) savePlaybackPosition()
                    }
                }
            }
        }
    }

    private fun playbackFailed(message: String) {
        if (pendingResume == null) {
            savePlaybackPosition()
            pendingResume = lastSavedPoint
        }
        playback = playback.copy(phase = ListeningPhase.ERROR, willPlay = false, canSeek = false, failure = message)
    }

    override fun onCleared() {
        savePlaybackPosition(durable = true)
        releasePlayback()
    }
}
