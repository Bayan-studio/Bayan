package com.bayan.studio.data

import android.content.Context
import com.bayan.studio.studio.QuranSilenceAnalyzer
import com.bayan.studio.studio.StudioPlaybackController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class TelevisionSessionState(
    val active: Boolean = false,
    val configuration: TelevisionQueue? = null,
    val chapterId: Int? = null,
    val currentProject: StudioProject? = null,
    val currentPage: QuranAudioPageSpec? = null,
    val downloadedCycleId: String? = null,
    val retainedPages: Int = 0,
    val preparing: Boolean = false,
    val prefetching: Boolean = false,
    val waitingForNext: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val finished: Boolean = false,
    val pausedByUser: Boolean = false,
)

/** Local page playlists keep one successor ready and only five rolling page packages. */
class TelevisionSessionController(context: Context, private val scope: CoroutineScope,
    private val repository: QuranRepository, private val playback: StudioPlaybackController) {
    private val context = context.applicationContext
    private val pageAudio = QuranPageAudioRepository(this.context)
    private val mutableState = MutableStateFlow(TelevisionSessionState())
    val state: StateFlow<TelevisionSessionState> = mutableState.asStateFlow()
    private var generation = 0
    private var revision = 0
    private var template: StudioProject? = null
    private var sessionDefaults = StudioDefaults()
    private var selectedRange: IntRange? = null
    private var downloadedCycle: DownloadedTelevisionCycle? = null
    private var activePage: PreparedPage? = null
    private var nextReady: PreparedPage? = null
    private var firstJob: Job? = null
    private var restartPreparation = false
    private var nextJob: Job? = null
    private var renderJob: Job? = null
    private var handoffJob: Job? = null
    private val retained = ArrayDeque<PreparedPage>()
    private val pageWindow = TelevisionPageWindow(5)
    private var rollingLease = 0L
    private var chapterStyles = emptyMap<Int, VerseStyle>()
    private var chapterEffects = emptyMap<Int, TextEffects>()
    private var chapterAnnotations = emptyMap<Int, VerseAnnotation>()
    private var editedFrames = emptyList<StudioFrame>()
    private var editedLeadMs = 0L

    init {
        scope.launch {
            playback.state.collect { player ->
                val current = mutableState.value
                if (!current.active || current.preparing) return@collect
                val active = activePage ?: return@collect
                val project = current.currentProject ?: return@collect
                val waiting = player.playing && player.buffering && nextReady == null &&
                    player.positionMs >= active.sourceStartMs + active.timing.durationMs + project.leadInMs
                if (player.error != null || waiting != current.waitingForNext) {
                    mutableState.value = current.copy(error = player.error ?: current.error, waitingForNext = waiting)
                }
                val observed = retained.firstOrNull { player.sourcePageKey == it.key && player.sourcePageStartMs == it.sourceStartMs }
                    ?: nextReady?.takeIf { !project.includeRecitation && player.playing && player.positionMs >= it.sourceStartMs + project.leadInMs }
                if (observed != null && activePage?.sameOccurrence(observed) != true) {
                    handoff(observed)
                } else if (player.ended && current.currentPage != null && !hasSuccessor(current.currentPage, current.configuration!!)) {
                    mutableState.value = mutableState.value.copy(finished = true)
                }
            }
        }
    }

    fun start(configuration: TelevisionQueue, defaults: StudioDefaults) = begin(configuration, defaults, null)
    internal fun startTrack(configuration: TelevisionQueue, defaults: StudioDefaults, range: IntRange, appearance: StudioProject?) =
        begin(configuration, defaults, null, range, appearance)
    fun startDownloaded(cycle: DownloadedTelevisionCycle) {
        require(cycle.ready) { "استكمل تنزيل الدورة أولًا." }
        begin(cycle.configuration, cycle.defaults, cycle)
    }

    private fun begin(configuration: TelevisionQueue, defaults: StudioDefaults, cycle: DownloadedTelevisionCycle?,
        range: IntRange? = null, appearance: StudioProject? = null) {
        stop()
        selectedRange = range
        rollingLease = latestRollingLease.incrementAndGet()
        downloadedCycle = cycle
        sessionDefaults = defaults
        val chapter = configuration.firstChapter
        template = (appearance ?: defaults.applyTo(StudioProject(title = "تلفاز القرآن", surahId = chapter, startAyah = 1,
            endAyah = QuranStructure.ayahCount(chapter), portrait = configuration.portrait)))
            .copy(reciterId = configuration.reciterId, studioReciter = configuration.studioReciter,
                includeRecitation = true, includeBasmalah = true, portrait = configuration.portrait)
        revision++
        mutableState.value = TelevisionSessionState(active = true, configuration = configuration, chapterId = chapter,
            downloadedCycleId = cycle?.id, preparing = true, status = "تجهيز الصفحة الأولى…")
        val token = generation
        firstJob = scope.launch {
            try {
                val spec = cycle?.pages?.firstOrNull()?.spec() ?: pageAudio.pages(fullChapter(chapter, configuration), repository).first()
                val page = preparePage(spec, 0, token)
                if (token != generation) return@launch
                retain(page)
                activate(page, initial = true)
                prepareNext(token)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { fail(error, token) }
        }
    }

    fun setPortrait(portrait: Boolean) {
        val current = mutableState.value
        val configuration = current.configuration ?: return
        template = template?.copy(portrait = portrait)
        mutableState.value = current.copy(configuration = configuration.copy(portrait = portrait),
            currentProject = current.currentProject?.copy(portrait = portrait))
    }

    /** A render edit does not re-seek the decoder or copy ayah overrides into a different chapter. */
    fun updateSettings(project: StudioProject) {
        val current = mutableState.value
        if (!current.active || current.currentProject?.id != project.id) return
        chapterStyles = project.verseStyles
        chapterEffects = project.verseEffects
        chapterAnnotations = project.verseAnnotations
        editedFrames = project.frames
        editedLeadMs = project.leadInMs
        val nextTemplate = project.copy(id = "television-template", title = "تلفاز القرآن", surahId = 1, startAyah = 1, endAyah = 7,
            includeRecitation = true,
            frames = emptyList(), sourceLayoutFrames = emptyList(), sourceAudioPages = emptyList(), sourceAudioManifestKey = null,
            sourceAudioComplete = true, audioUri = null, timingAudioUri = null, timingOffsetMs = 0, timingSource = "manual",
            measuredSilenceGaps = emptyList(), measuredSilenceAnalyzed = false, verseAnnotations = emptyMap(),
            verseStyles = emptyMap(), verseEffects = emptyMap(), updatedAt = 0)
        if (template != nextTemplate) { template = nextTemplate; revision++ }
        mutableState.value = current.copy(currentProject = project, configuration = current.configuration?.copy(
            reciterId = project.reciterId, studioReciter = project.studioReciter, portrait = project.portrait))
        if (nextReady != null) refreshNextRendering()
    }

    fun retry() {
        val current = mutableState.value
        if (!current.active || current.preparing) return
        if (current.finished) { begin(current.configuration!!, sessionDefaults, downloadedCycle, selectedRange, template); return }
        val sourceChanged = activePage?.let { it.project.reciterId != current.configuration?.reciterId ||
            it.project.studioReciter != current.configuration?.studioReciter ||
            it.project.includeBasmalah != template?.includeBasmalah } == true
        val active = activePage ?: run { begin(current.configuration!!, sessionDefaults, downloadedCycle, selectedRange, template); return }
        if (!sourceChanged && current.error != null && nextReady == null && playback.state.value.error == null &&
            hasSuccessor(active.spec, current.configuration!!)) {
            prepareNext(generation)
            return
        }
        val token = ++generation
        rollingLease = latestRollingLease.incrementAndGet()
        nextJob?.cancel(); renderJob?.cancel(); handoffJob?.cancel()
        nextReady = null
        retained.clear(); pageWindow.clear(); chapterAnnotations = emptyMap(); editedFrames = emptyList()
        playback.setProject(null)
        mutableState.value = current.copy(preparing = true, waitingForNext = false, error = null, status = "تجهيز تلاوة الصفحة…")
        firstJob = scope.launch {
            try {
                val page = preparePage(active.spec, active.sourceStartMs, token)
                if (token != generation) return@launch
                retain(page); activate(page, initial = true); prepareNext(token)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { fail(error, token) }
        }
    }

    fun togglePlayback() {
        val current = mutableState.value
        if (!current.active || current.finished || current.error != null) return
        if (current.pausedByUser || !current.preparing && !playback.state.value.playing) {
            setPlaying(true)
        } else {
            // A user pause keeps the scene, decoder and in-flight page preparation in this session.
            mutableState.value = current.copy(pausedByUser = true)
            playback.pause()
        }
    }

    fun setPlaying(play: Boolean) {
        val current = mutableState.value
        if (!current.active || current.finished) return
        if (play) {
            mutableState.value = current.copy(pausedByUser = false)
            if (restartPreparation) {
                restartPreparation = false
                if (activePage == null) begin(requireNotNull(current.configuration), sessionDefaults, downloadedCycle, selectedRange, template)
                else retry()
            } else if (current.currentProject != null) {
                playback.play()
                if (nextReady == null && !current.preparing) prepareNext(generation)
            }
            return
        }
        playback.pause()
        if (current.preparing && firstJob?.isActive == true && handoffJob?.isActive != true) {
            restartPreparation = true
            generation++
            firstJob?.cancel()
            firstJob = null
        }
        nextJob?.cancel()
        nextJob = null
        mutableState.value = current.copy(pausedByUser = true, prefetching = false, waitingForNext = false,
            preparing = current.preparing && !restartPreparation)
    }

    fun stop() {
        val token = ++generation
        val lease = rollingLease
        val jobs = listOfNotNull(firstJob, nextJob, renderJob, handoffJob)
        jobs.forEach { it.cancel() }
        firstJob = null; nextJob = null; renderJob = null; handoffJob = null
        activePage = null; nextReady = null; downloadedCycle = null; selectedRange = null
        restartPreparation = false
        retained.clear(); pageWindow.clear(); chapterStyles = emptyMap(); chapterEffects = emptyMap(); chapterAnnotations = emptyMap(); editedFrames = emptyList()
        playback.stop(); playback.setProject(null)
        mutableState.value = TelevisionSessionState()
        scope.launch(NonCancellable) {
            jobs.forEach { it.join() }
            pageAudio.releaseRollingBefore(emptySet()) { token == generation && !mutableState.value.active && latestRollingLease.get() == lease }
        }
    }

    private fun handoff(page: PreparedPage) {
        if (handoffJob?.isActive == true || activePage?.sameOccurrence(page) == true) return
        val token = generation
        mutableState.value = mutableState.value.copy(preparing = true, error = null, status = "تجهيز عرض الصفحة…")
        handoffJob = scope.launch {
            try {
                val ready = refresh(page, token)
                if (token != generation) return@launch
                replace(ready)
                nextReady = null
                activate(ready, initial = false)
                prepareNext(token)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { fail(error, token) }
        }
    }

    private fun activate(page: PreparedPage, initial: Boolean) {
        if (activePage?.project?.let { it.reciterId != page.project.reciterId || it.studioReciter != page.project.studioReciter } == true) {
            retained.removeAll { it.project.reciterId != page.project.reciterId || it.project.studioReciter != page.project.studioReciter }
            editedFrames = emptyList()
        }
        if (activePage?.spec?.surahId != page.spec.surahId) {
            chapterStyles = emptyMap(); chapterEffects = emptyMap(); chapterAnnotations = emptyMap(); editedFrames = emptyList()
        }
        activePage = page
        val project = windowProject(page)
        val continuePlaying = !mutableState.value.pausedByUser && (initial || playback.state.value.playing)
        mutableState.value = mutableState.value.copy(currentProject = project, currentPage = page.spec, chapterId = page.spec.surahId,
            retainedPages = retained.map { it.key }.distinct().size, preparing = false, waitingForNext = false,
            error = null, status = null, finished = false)
        // Already queued page activation preserves the native playlist position and the global source clock.
        if (initial) playback.setProject(project, positionMs = if (page.sourceStartMs == 0L) 0 else page.sourceStartMs + project.leadInMs, keepPlaying = continuePlaying)
        else if (project.includeRecitation && playback.state.value.sourcePageKey == page.key &&
            playback.state.value.sourcePageStartMs == page.sourceStartMs) playback.setProject(project, keepPlaying = continuePlaying)
        else if (project.includeRecitation) playback.setProject(project, positionMs = page.sourceStartMs + project.leadInMs, keepPlaying = continuePlaying)
        else playback.setProject(project, positionMs = playback.state.value.positionMs, keepPlaying = continuePlaying)
    }

    private fun prepareNext(token: Int) {
        if (nextJob?.isActive == true || mutableState.value.pausedByUser) return
        val active = activePage ?: return
        val queue = mutableState.value.configuration ?: return
        if (!hasSuccessor(active.spec, queue)) return
        mutableState.value = mutableState.value.copy(prefetching = true, error = null)
        nextJob = scope.launch {
            var preparedHere: PreparedPage? = null
            try {
                val spec = followingSpec(active.spec, queue) ?: return@launch
                val start = active.sourceStartMs + active.timing.durationMs
                val existing = retained.firstOrNull { it.spec == spec && it.sourceStartMs == start }
                val prepared = refresh(existing ?: preparePage(spec, start, token), token)
                if (token != generation) return@launch
                if (activePage?.sameOccurrence(active) != true) {
                    evictRolling(token)
                    return@launch
                }
                preparedHere = prepared
                retain(prepared)
                nextReady = prepared
                playback.queueNextPage(prepared.sourcePage())
                val currentPage = activePage ?: return@launch
                val project = windowProject(currentPage)
                mutableState.value = mutableState.value.copy(currentProject = project, prefetching = false, waitingForNext = false,
                    retainedPages = retained.map { it.key }.distinct().size)
                playback.setProject(project)
                evictRolling(token)
                repository.retainChapters(retained.map { it.spec.surahId }.toSet() + 1)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (token == generation) mutableState.value = mutableState.value.copy(prefetching = false,
                    error = error.message ?: "تعذّر تجهيز الصفحة التالية. أعد المحاولة.")
            }
            finally {
                if (nextJob == currentCoroutineContext()[Job]) nextJob = null
                if (token == generation && nextReady == null && activePage != null &&
                    (preparedHere != null || activePage?.sameOccurrence(active) != true)) prepareNext(token)
            }
        }
    }

    private fun refreshNextRendering() {
        val page = nextReady ?: return
        val token = generation
        renderJob?.cancel()
        renderJob = scope.launch {
            try {
                val updated = refresh(page, token)
                if (token == generation && nextReady?.sameOccurrence(page) == true) {
                    nextReady = updated; replace(updated)
                    activePage?.let { mutableState.value = mutableState.value.copy(currentProject = windowProject(it)) }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { if (token == generation) mutableState.value = mutableState.value.copy(error = error.message) }
        }
    }

    private suspend fun preparePage(spec: QuranAudioPageSpec, sourceStart: Long, token: Int): PreparedPage {
        val queue = mutableState.value.configuration ?: error("انتهت جلسة التلفاز.")
        val settings = template ?: error("إعدادات التلفاز غير متاحة.")
        val project = pageProject(spec, queue, settings)
        val pinned = downloadedCycle?.takeIf { it.configuration.reciterId == queue.reciterId &&
            it.configuration.studioReciter == queue.studioReciter }?.pages
            ?.firstOrNull { it.referenceKey == spec.referenceKey() }?.audioKey?.let { pageAudio.restore(it) }
            ?.takeIf(::televisionOpeningReady)
        val prepared = pinned ?: pageAudio.loadPage(project, repository, spec, AudioPageOwnership.Rolling)
        if (token != generation) throw CancellationException()
        return refresh(PreparedPage(spec, prepared.key, prepared.timing, project, sourceStart, -1), token)
    }

    private suspend fun refresh(page: PreparedPage, token: Int): PreparedPage {
        var result = page
        while (result.revision != revision) {
            currentCoroutineContext().ensureActive()
            val snapshot = revision
            val settings = template ?: error("انتهت جلسة التلفاز.")
            val queue = mutableState.value.configuration ?: error("انتهت جلسة التلفاز.")
            val project = pageProject(result.spec, queue, settings)
            if (result.project.reciterId != queue.reciterId || result.project.studioReciter != queue.studioReciter ||
                result.project.includeBasmalah != project.includeBasmalah) {
                val prepared = pageAudio.loadPage(project, repository, result.spec, AudioPageOwnership.Rolling)
                result = result.copy(key = prepared.key, timing = prepared.timing)
            }
            var timing = result.timing
            if (project.splitAtSilence && !timing.measuredSilenceAnalyzed) timing = timing.copy(
                measuredSilenceGaps = QuranSilenceAnalyzer(context).analyzeSource(timing.audioUri, timing.offsetMs, timing.durationMs, timing.words),
                measuredSilenceAnalyzed = true)
            val delta = result.sourceStartMs + project.leadInMs
            val measured = project.copy(measuredSilenceAnalyzed = timing.measuredSilenceAnalyzed,
                measuredSilenceGaps = shiftSilenceGaps(timing.measuredSilenceGaps, delta))
            val frames = shiftFrames(framesForProject(measured, timing.words), delta)
            val timed = measured.copy(frames = frames, sourceLayoutFrames = frames, timingAudioUri = timing.audioUri,
                timingOffsetMs = 0, timingSource = timing.source, sourceAudioManifestKey = result.key,
                sourceAudioPages = listOf(timing.sourcePages.single().copy(startMs = result.sourceStartMs)),
                sourceAudioComplete = !hasSuccessor(result.spec, queue))
            val info = prepareProjectAnnotations(context, timed, repository)
            if (token != generation) throw CancellationException()
            result = result.copy(timing = timing, project = timed.copy(verseAnnotations = info), revision = snapshot)
        }
        return result
    }

    private fun windowProject(current: PreparedPage): StudioProject {
        val settings = template ?: current.project
        val sameChapter = retained.filter { it.spec.surahId == current.spec.surahId }.sortedBy { it.sourceStartMs }
        val pageFrames = sameChapter.associateWith { shiftFrames(it.project.frames, settings.leadInMs - it.project.leadInMs) }
        val words = sameChapter.flatMap { pageFrames.getValue(it).flatMap { frame -> frame.words } }
        val ayahs = words.map { it.ayahNumber }.toSet()
        chapterStyles = chapterStyles.filterKeys { it in ayahs }
        chapterEffects = chapterEffects.filterKeys { it in ayahs }
        chapterAnnotations = chapterAnnotations.filterKeys { it in ayahs }
        var offset = 0
        val gaps = sameChapter.flatMap { page ->
            val measured = shiftSilenceGaps(page.project.measuredSilenceGaps, settings.leadInMs - page.project.leadInMs)
                .map { it.copy(beforeWordIndex = it.beforeWordIndex + offset) }
            offset += pageFrames.getValue(page).sumOf { it.words.size }; measured
        }
        val frames = preserveEditedGroups(pageFrames.values.flatten(), settings.leadInMs)
        return settings.copy(id = current.project.id, title = current.project.title, surahId = current.spec.surahId,
            includeRecitation = true,
            startAyah = sameChapter.minOf { it.spec.startAyah }, endAyah = sameChapter.maxOf { it.spec.endAyah },
            timingAudioUri = current.timing.audioUri, timingOffsetMs = 0, timingSource = current.timing.source,
            frames = frames, sourceLayoutFrames = pageFrames.values.flatten(),
            sourceAudioPages = retained.sortedBy { it.sourceStartMs }.map { it.sourcePage() },
            sourceAudioManifestKey = current.key, sourceAudioComplete = !hasSuccessor(current.spec, mutableState.value.configuration!!),
            verseStyles = chapterStyles, verseEffects = chapterEffects,
            verseAnnotations = sameChapter.flatMap { it.project.verseAnnotations.entries }.associate { it.toPair() } + chapterAnnotations,
            measuredSilenceGaps = gaps, measuredSilenceAnalyzed = sameChapter.all { it.timing.measuredSilenceAnalyzed },
            leadInMs = settings.leadInMs, tailOutMs = settings.tailOutMs)
    }

    private fun preserveEditedGroups(sourceFrames: List<StudioFrame>, leadMs: Long): List<StudioFrame> {
        data class Identity(val surah: Int, val ayah: Int, val word: Int, val start: Long, val end: Long)
        fun identity(word: TimedWord) = Identity(word.surahId, word.ayahNumber, word.wordIndex, word.startMs, word.endMs)
        val remaining = sourceFrames.flatMap { it.words }.groupBy(::identity).mapValues { ArrayDeque(it.value) }.toMutableMap()
        fun take(word: TimedWord): TimedWord? = remaining[identity(word)]?.removeFirstOrNull()
        fun rebound(frame: StudioFrame): StudioFrame? = frame.words.mapNotNull(::take).takeIf { it.isNotEmpty() }?.let {
            frame.copy(words = it, startMs = it.first().startMs, endMs = it.maxOf { word -> word.endMs })
        }
        val edited = shiftFrames(editedFrames, leadMs - editedLeadMs).mapNotNull(::rebound)
        return (edited + sourceFrames.mapNotNull(::rebound)).sortedBy { it.startMs }
    }

    private fun retain(page: PreparedPage) {
        val kept = pageWindow.include(page.occurrenceId()).toSet()
        replace(page)
        retained.removeAll { it.occurrenceId() !in kept }
    }
    private fun replace(page: PreparedPage) {
        val list = retained.map { if (it.sameOccurrence(page)) page else it }.toMutableList()
        if (list.none { it.sameOccurrence(page) }) list.add(page)
        retained.clear(); retained.addAll(list.sortedBy { it.sourceStartMs })
    }
    private suspend fun evictRolling(token: Int) {
        val lease = rollingLease
        pageAudio.releaseRollingBefore(retained.map { it.key }.toSet()) { token == generation && latestRollingLease.get() == lease }
    }
    private suspend fun followingSpec(spec: QuranAudioPageSpec, queue: TelevisionQueue): QuranAudioPageSpec? {
        downloadedCycle?.pages?.let { pages ->
            val index = pages.indexOfFirst { it.referenceKey == spec.referenceKey() }
            if (index >= 0) return pages.getOrNull(index + 1)?.spec() ?: pages.firstOrNull()?.takeIf { queue.repeat }?.spec()
        }
        val pages = pageAudio.pages(fullChapter(spec.surahId, queue), repository)
        val index = pages.indexOf(spec)
        if (index < 0) error("مراجع صفحة التلفاز لا تطابق مصدر السورة.")
        return pages.getOrNull(index + 1) ?: queue.nextChapter(spec.surahId)?.let { pageAudio.pages(fullChapter(it, queue), repository).first() }
    }
    private fun fullChapter(chapter: Int, queue: TelevisionQueue): StudioProject = (template ?: error("إعدادات التلفاز غير متاحة.")).copy(
        surahId = chapter, startAyah = selectedRange?.first ?: 1,
        endAyah = selectedRange?.last ?: QuranStructure.ayahCount(chapter), reciterId = queue.reciterId, studioReciter = queue.studioReciter)
    private fun pageProject(spec: QuranAudioPageSpec, queue: TelevisionQueue, settings: StudioProject): StudioProject = settings.copy(
        id = UUID.randomUUID().toString(), title = "تلفاز · ${repository.surahs.first { it.id == spec.surahId }.name} · صفحة ${spec.page}",
        surahId = spec.surahId, startAyah = spec.startAyah, endAyah = spec.endAyah, reciterId = queue.reciterId, studioReciter = queue.studioReciter, portrait = queue.portrait, includeBasmalah = true,
        frames = emptyList(), sourceLayoutFrames = emptyList(), sourceAudioPages = emptyList(), sourceAudioManifestKey = null,
        verseAnnotations = emptyMap(), verseStyles = emptyMap(), verseEffects = emptyMap(), audioUri = null, timingAudioUri = null,
        timingOffsetMs = 0, timingSource = "manual", measuredSilenceGaps = emptyList(), measuredSilenceAnalyzed = false, includeRecitation = true)
    private fun hasSuccessor(spec: QuranAudioPageSpec, queue: TelevisionQueue): Boolean =
        spec.endAyah < (selectedRange?.last ?: QuranStructure.ayahCount(spec.surahId)) || queue.nextChapter(spec.surahId) != null
    private fun fail(error: Exception, token: Int) { if (token == generation) mutableState.value = mutableState.value.copy(
        preparing = false, prefetching = false, status = null, error = error.message ?: "تعذّر تجهيز صفحة التلاوة. أعد المحاولة.") }
    private fun TelevisionCyclePage.spec() = QuranAudioPageSpec(page, surahId, startAyah, endAyah)
    private fun QuranAudioPageSpec.referenceKey() = "$surahId-$page-$startAyah-$endAyah"
    private data class PreparedPage(val spec: QuranAudioPageSpec, val key: String, val timing: TimedChapter,
        val project: StudioProject, val sourceStartMs: Long, val revision: Int) {
        fun sourcePage() = timing.sourcePages.single().copy(startMs = sourceStartMs)
        fun sameOccurrence(other: PreparedPage) = spec == other.spec && sourceStartMs == other.sourceStartMs
        fun occurrenceId() = "${spec.surahId}-${spec.page}-${spec.startAyah}-${spec.endAyah}@$sourceStartMs"
    }
    companion object { private val latestRollingLease = AtomicLong() }
}
