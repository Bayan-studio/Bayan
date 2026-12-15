package com.bayan.studio.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.runtime.*
import com.bayan.studio.data.*
import com.bayan.studio.BayanApplication
import com.bayan.studio.ui.listening.ListeningTrack
import com.bayan.studio.ui.listening.ListeningTrackId
import com.bayan.studio.ui.listening.listeningProviders
import com.bayan.studio.ui.listening.ListeningLoad
import com.bayan.studio.ui.listening.ListeningPhase
import androidx.compose.runtime.snapshotFlow
import com.bayan.studio.studio.VideoExporter
import com.bayan.studio.studio.StudioPlaybackController
import com.bayan.studio.studio.TelevisionPlaybackService
import com.bayan.studio.studio.QuranSilenceAnalyzer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

class BayanViewModel @JvmOverloads constructor(
    application: Application,
    private val annotationLoader: suspend (Context, StudioProject, QuranRepository) -> Map<Int, VerseAnnotation> = ::prepareProjectAnnotations,
) : AndroidViewModel(application) {
    internal val listening get() = getApplication<BayanApplication>().listening
    val preferences = AppPreferences(application)
    private var savedThemeMode by mutableStateOf(preferences.themeMode())
    val themeMode: AppThemeMode get() = savedThemeMode
    fun setThemeMode(mode: AppThemeMode) { preferences.setThemeMode(mode); savedThemeMode = mode }
    internal var listeningExitBehavior by mutableStateOf(preferences.listeningExitBehavior())
        private set
    internal fun setListeningExitBehavior(behavior: ListeningExitBehavior) {
        preferences.setListeningExitBehavior(behavior)
        listeningExitBehavior = behavior
    }
    internal var listeningAyahFont by mutableStateOf(preferences.listeningAyahFont())
        private set
    internal fun setListeningAyahFont(font: QuranFontOption) {
        preferences.setListeningAyahFont(font)
        listeningAyahFont = font
    }
    internal var listeningWordHighlight by mutableStateOf(preferences.listeningWordHighlight())
        private set
    internal fun changeListeningWordHighlight(mode: ListeningWordHighlight) {
        preferences.setListeningWordHighlight(mode)
        listeningWordHighlight = mode
    }
    internal var underlineListeningWord by mutableStateOf(preferences.underlineListeningWord())
        private set
    internal fun changeUnderlineListeningWord(enabled: Boolean) {
        preferences.setUnderlineListeningWord(enabled)
        underlineListeningWord = enabled
    }
    internal var forceListeningVerseFollow by mutableStateOf(preferences.forceListeningVerseFollow())
        private set
    internal fun changeForceListeningVerseFollow(enabled: Boolean) {
        preferences.setForceListeningVerseFollow(enabled)
        forceListeningVerseFollow = enabled
    }
    internal var indexListeningReaderKey by mutableStateOf(preferences.indexListeningReaderKey())
        private set
    internal fun setIndexListeningReaderKey(key: String?) {
        preferences.setIndexListeningReaderKey(key)
        indexListeningReaderKey = key
    }
    val playback = StudioPlaybackController(application, viewModelScope)
    private var savedTelevisionBackgroundPlayback by mutableStateOf(preferences.televisionBackgroundPlayback())
    private var appInForeground = true
    val televisionBackgroundPlayback: Boolean get() = savedTelevisionBackgroundPlayback
    fun setTelevisionBackgroundPlayback(enabled: Boolean) {
        preferences.setTelevisionBackgroundPlayback(enabled)
        savedTelevisionBackgroundPlayback = enabled
        listening.televisionLifecycle(appInForeground, enabled)
        syncTelevisionBackgroundPlayback()
    }
    fun onAppStopped() {
        appInForeground = false
        listening.televisionLifecycle(false, televisionBackgroundPlayback)
        if (!televisionActive || !televisionBackgroundPlayback || !TelevisionPlaybackService.isAttached(playback)) stopPlayback()
    }
    fun onAppResumed() {
        appInForeground = true
        listening.televisionLifecycle(true, televisionBackgroundPlayback)
        syncTelevisionBackgroundPlayback()
    }
    private fun syncTelevisionBackgroundPlayback() {
        val session = television
        if (televisionBackgroundPlayback && session != null && session.state.value.active && !session.state.value.finished) {
            val started = TelevisionPlaybackService.attach(getApplication(), playback, session,
                description = { current ->
                    val chapter = repository?.surahs?.firstOrNull { it.id == current.chapterId }?.name
                    val reader = current.configuration?.let { it.studioReciter?.name ?: readerLabel(it.reciterId) }.orEmpty()
                    (chapter?.let { "تلفاز القرآن · $it" } ?: "تلفاز القرآن") to reader
                }, onStop = ::stopTelevision)
            if (!started) message = "تعذّر بدء خدمة صوت التلفاز. أبقِ التطبيق مفتوحًا أو أعد المحاولة من الإعدادات."
        } else TelevisionPlaybackService.detach(getApplication(), playback)
    }
    var selectedLayerId by mutableStateOf<String?>("verse")
    var previewEditing by mutableStateOf(true)
    private var selectedAyahOverride by mutableStateOf<Int?>(null)
    private var previewGestureBefore: StudioProject? = null
    private val redoHistory = ArrayDeque<StudioProject>()
    var canRedo by mutableStateOf(false); private set
    var audioPreparing by mutableStateOf(false); private set
    var audioPreparedPages by mutableIntStateOf(0); private set
    var audioTotalPages by mutableIntStateOf(0); private set
    var savingProject by mutableStateOf(false); private set
    private var pendingProjectSaves=0
    private val projectSaveMutex=Mutex()
    private val pendingProjectSnapshots=mutableMapOf<String,StudioProject>()
    var televisionLibrary by mutableStateOf<TelevisionLibraryController?>(null); private set
    var televisionLibraryState by mutableStateOf(TelevisionLibraryState()); private set
    fun downloadTelevision(queue: TelevisionQueue, name: String) {
        val reader = queue.studioReciter?.name ?: readerLabel(queue.reciterId)
        if (queue.recordedChapters == null) televisionLibrary?.download(queue, defaultSettings, reader, name)
        else televisionLibrary?.saveConfiguration(queue, defaultSettings, reader, name, ::downloadRecordingCycle)
    }
    fun saveAndStartTelevision(queue: TelevisionQueue, name: String, onSaved: () -> Unit) {
        televisionLibrary?.saveConfiguration(queue, defaultSettings, queue.studioReciter?.name ?: readerLabel(queue.reciterId), name) { cycle ->
            onSaved()
            if (televisionSetup && appInForeground) openTelevisionCycle(cycle)
        }
    }
    fun openTelevisionCycle(cycle: DownloadedTelevisionCycle) {
        if (televisionActive) stopTelevision()
        televisionPortrait = false
        val queue = cycle.configuration.copy(portrait = false)
        if (queue.recordedChapters != null) {
            startTelevisionPlaylist(cycle.name.ifBlank { cycle.reciterName }, recordingCycleTracks(queue, cycle.reciterName), repeat = queue.repeat)
        } else beginTelevision { session ->
            if (cycle.ready) session.startDownloaded(cycle.copy(configuration = queue))
            else session.start(queue, cycle.defaults)
        }
    }

    internal fun downloadRecordingCycle(cycle: DownloadedTelevisionCycle) {
        val tracks = recordingCycleTracks(cycle.configuration, cycle.reciterName)
        if (tracks.isNotEmpty()) listening.downloadRecordingCycle(cycle.id, cycle.name.ifBlank { cycle.reciterName }, tracks)
    }

    private fun recordingCycleTracks(queue: TelevisionQueue, reader: String): List<ListeningTrack> {
        val chapters = queue.recordedChapters ?: return emptyList()
        val edition = queue.studioReciter
        val publisher = edition?.sourceId ?: "quran.com"
        val source = listeningProviders.firstOrNull { it.id == publisher }?.name ?: publisher
        val names = repository?.surahs?.associate { it.id to it.name } ?: return emptyList()
        return (if (queue.reverse) chapters.asReversed() else chapters).map { chapter ->
            ListeningTrack(ListeningTrackId(publisher, edition?.editionId ?: queue.reciterId.toString(), chapter.toString()),
                names.getValue(chapter), reader, null, source)
        }
    }

    /** Null selects the synchronized page renderer. A finite list selects the exact recording queue. */
    internal suspend fun televisionRecordingChapters(nativeId: Int?, edition: StudioReciter?, first: Int, last: Int): List<Int>? {
        val native = studioReciters.firstOrNull { edition == null && it.id == nativeId }
        if (native != null && pageReciterAvailability(native, (first..last).toSet(), offlinePackages).available) return null
        val publisher = edition?.sourceId ?: "quran.com"
        val source = studioRecitationSources.sources[publisher] ?: error("مصدر التلاوة غير متاح.")
        val editionId = edition?.editionId ?: requireNotNull(nativeId).toString()
        val reader = source.catalog().readers.let { readers ->
            readers.firstOrNull { it.id == editionId } ?: readers.firstOrNull { it.ownsEditionKey("$publisher:$editionId") }
                ?.let { parent -> source.editions(parent).firstOrNull { it.id == editionId } }
        }
        val available = reader?.chapterIds ?: source.availableChapterIds(editionId)
        val chapters = (first..last).filter { it.toString() in available }
        check(chapters.isNotEmpty()) { "لا يوفّر هذا الإصدار تسجيلًا ضمن النطاق. اختر نطاق سور آخر." }
        if (edition != null && reader?.timing != null && chapters.size == last - first + 1) {
            val ranges = chapters.associateWith { 1..QuranStructure.ayahCount(it) }.toMutableMap()
            if (1 !in ranges && chapters.any { it != 9 }) ranges[1] = 1..1
            val timed = try {
                withTimeoutOrNull(20_000) { studioRecitationSources.validateStudioRanges(edition, ranges); true } == true
            } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
            if (timed) return null
        }
        return chapters
    }
    fun selectSceneLayer(id:String,ayah:Int?=null) { selectedLayerId=id; selectedAyahOverride=ayah }
    fun beginPreviewTransform(target:String,ayah:Int?=null) {
        val p=editor ?: return
        if(target=="verse" && (p.textLayerLocked || !p.textLayerVisible))return
        if(target!="verse" && p.mediaLayers.none {it.id==target && !it.locked && it.visible && !it.needsRelink})return
        stopPlayback(); selectSceneLayer(target,ayah); previewGestureBefore=editor
    }
    fun transformPreview(dx:Float,dy:Float,zoom:Float) {
        val p=editor ?: return
        if(selectedLayerId==null || selectedLayerId=="verse") {
            if(p.textLayerLocked || !p.textLayerVisible)return
            val ayah=selectedEffectAyah; val s=p.styleForAyah(ayah)
            updateProject(p.copy(verseStyles=p.verseStyles+(ayah to s.copy(textX=(s.textX+dx).coerceIn(-4f,4f),
                textY=(s.textY+dy).coerceIn(-4f,4f),textScale=(s.textScale*zoom).coerceIn(.1f,8f)))),recordHistory=false,persist=false)
        } else {
            val layer=p.mediaLayers.firstOrNull { it.id==selectedLayerId && !it.locked && it.visible && !it.needsRelink } ?: return
            updateProject(p.copy(mediaLayers=p.mediaLayers.map { if(it.id==layer.id)it.copy(x=(it.x+dx).coerceIn(-4f,4f),
                y=(it.y+dy).coerceIn(-4f,4f),scale=(it.scale*zoom).coerceIn(.1f,8f)) else it }),recordHistory=false,persist=false)
        }
    }
    fun endPreviewTransform() {
        val before=previewGestureBefore ?: return; previewGestureBefore=null
        if(editor!=before) { commitSliderEdit(before); saveCurrent(); if(televisionActive)editor?.let {television?.updateSettings(it)} }
    }
    fun moveSceneLayer(id:String,direction:Int) {
        val p=editor ?: return; val order=p.resolvedLayerOrder().toMutableList(); val index=order.indexOf(id)
        if(index<0)return
        val target=(index+direction).coerceIn(order.indices); if(target==index)return
        order.removeAt(index);order.add(target,id);updateProject(p.copy(layerOrder=order))
    }
    fun toggleSceneLayer(id:String) {
        val p=editor ?: return
        updateProject(if(id=="verse")p.copy(textLayerVisible=!p.textLayerVisible)
            else p.copy(mediaLayers=p.mediaLayers.map { if(it.id==id)it.copy(visible=!it.visible) else it }))
    }
    fun toggleSceneLayerLock(id:String) {
        val p=editor ?: return
        updateProject(if(id=="verse")p.copy(textLayerLocked=!p.textLayerLocked)
            else p.copy(mediaLayers=p.mediaLayers.map {if(it.id==id)it.copy(locked=!it.locked) else it}))
    }
    fun setBackgroundMedia(uri: Uri, video: Boolean, expectedProjectId: String) {
        val current = editor ?: return
        if (current.id != expectedProjectId) return
        updateProject(current.copy(
            backgroundImageUri = if (video) null else uri.toString(),
            backgroundVideoUri = if (video) uri.toString() else null,
            backgroundSettings = if (current.backgroundNeedsRelink) current.backgroundSettings else BackgroundSettings(),
            backgroundNeedsRelink = false,
        ))
    }
    fun importProjectFromUri(uri:Uri) {
        viewModelScope.launch {
            try {
                val decoded=withContext(Dispatchers.IO) {
                    val reader=getApplication<Application>().contentResolver.openInputStream(uri)?.bufferedReader() ?: error("ملف غير متاح.")
                    reader.use {
                        val text=StringBuilder();val buffer=CharArray(8192)
                        while(true){val count=it.read(buffer);if(count<0)break;require(text.length+count<=StudioProjectCodec.MAX_PROJECT_BYTES);text.append(buffer,0,count)}
                        StudioProjectCodec.decode(text.toString()) ?: error("ملف مشروع غير صالح.")
                    }
                }
                val imported=decoded.copy(id=java.util.UUID.randomUUID().toString(),audioUri=null,timingAudioUri=null,
                    sourceAudioPages=decoded.sourceAudioPages.map {it.copy(uri="")},sourceAudioComplete=false,
                    backgroundNeedsRelink=decoded.backgroundImageUri!=null || decoded.backgroundVideoUri!=null || decoded.backgroundNeedsRelink,
                    backgroundImageUri=null,backgroundVideoUri=null,
                    mediaLayers=decoded.mediaLayers.map {it.copy(uri="",needsRelink=true)})
                openProject(imported)
                if(imported.backgroundNeedsRelink || imported.mediaLayers.any {it.needsRelink})message="استُوردت الإعدادات والطبقات. أعد ربط الملفات المحلية من جهازك قبل التصدير."
            } catch(cancel:CancellationException){throw cancel}
            catch(error:Exception){message=error.message ?: "تعذّر استيراد المشروع."}
        }
    }
    fun addMediaLayers(uris:List<Uri>,replaceId:String?=null) {
        val before=editor ?: return
        viewModelScope.launch {
            try {
                val files=withContext(Dispatchers.IO) {
                    uris.map { uri ->
                        val resolver=getApplication<Application>().contentResolver
                        runCatching {resolver.takePersistableUriPermission(uri,android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                        val kind=if(resolver.getType(uri)?.startsWith("video/")==true)"video" else "image"
                        val name=resolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                            if(it.moveToFirst())it.getString(0) else null
                        } ?: "وسيط محلي"
                        val length=if(kind=="video")android.media.MediaMetadataRetriever().let {r->try {r.setDataSource(getApplication(),uri);r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: error("مدة فيديو غير متاحة.")}finally{r.release()} } else before.durationMs()
                        StudioMedia(uri=uri.toString(),kind=kind,name=name,endMs=length.coerceAtLeast(1),endAtProjectEnd=kind=="image")
                    }
                }
                val p=editor ?: return@launch;if(p.id!=before.id)return@launch
                val old=p.mediaLayers.firstOrNull {it.id==replaceId}
                val updated=if(old!=null && files.isNotEmpty())p.copy(mediaLayers=p.mediaLayers.map {
                    if(it.id==old.id)it.copy(uri=files.first().uri,kind=files.first().kind,name=files.first().name,needsRelink=false) else it
                }) else p.copy(mediaLayers=p.mediaLayers+files)
                updateProject(updated);selectSceneLayer(old?.id ?: files.lastOrNull()?.id ?: "verse")
            } catch(cancel:CancellationException){throw cancel}
            catch(error:Exception){message=error.message ?: "تعذّر فتح الوسائط المحلية."}
        }
    }
    fun applyCurrentVerseChangesToAll() {
        val p=editor ?: return; val style=selectedVerseStyle; val effects=p.verseEffects[selectedEffectAyah] ?: p.textEffects
        val next=p.withVerseStyle(style).copy(verseStyles=emptyMap(),textEffects=effects,verseEffects=emptyMap(),sourceLayoutFrames=emptyList())
        updateProject(next.copy(frames=framesForProject(next,p.frames.flatMap {it.words})));reloadProjectAnnotations()
    }
    fun applySelectedEffectToAll(property:String) {
        val p=editor ?: return; val selected=p.verseEffects[selectedEffectAyah] ?: p.textEffects
        fun apply(e:TextEffects):TextEffects=when(property) {
            "fadeInMs"->e.copy(fadeInMs=selected.fadeInMs);"fadeOutMs"->e.copy(fadeOutMs=selected.fadeOutMs)
            "strokeWidth"->e.copy(strokeWidth=selected.strokeWidth);"strokeColor"->e.copy(strokeColor=selected.strokeColor)
            "shadowRadius"->e.copy(shadowRadius=selected.shadowRadius);"shadowDx"->e.copy(shadowDx=selected.shadowDx)
            "shadowDy"->e.copy(shadowDy=selected.shadowDy);"shadowColor"->e.copy(shadowColor=selected.shadowColor)
            "entrance"->e.copy(entrance=selected.entrance);"entranceDurationMs"->e.copy(entranceDurationMs=selected.entranceDurationMs)
            else->e
        }
        updateProject(p.copy(textEffects=apply(p.textEffects),verseEffects=p.verseEffects.mapValues {apply(it.value)}))
    }
    var television by mutableStateOf<TelevisionSessionController?>(null); private set
    var televisionState by mutableStateOf(TelevisionSessionState()); private set
    var televisionSetup by mutableStateOf(false)
    var televisionFullscreen by mutableStateOf(false); private set
    var televisionPortrait by mutableStateOf(false); private set
    var televisionKeepScreenOn by mutableStateOf(preferences.televisionKeepScreenOn()); private set
    var playbackError by mutableStateOf<String?>(null); private set
    var playbackBuffering by mutableStateOf(false); private set
    var silenceAnalysisLoading by mutableStateOf(false); private set
    var silenceAnalysisProgress by mutableFloatStateOf(0f); private set
    var silenceAnalysisError by mutableStateOf<String?>(null); private set
    private var silenceAnalysisJob: Job? = null
    private var silenceGeneration = 0
    private fun cancelSilenceAnalysis() { silenceGeneration++; silenceAnalysisJob?.cancel(); silenceAnalysisLoading = false }
    private fun measureReciterSilence() {
        val project = editor ?: return
        if (!project.splitAtSilence || project.timingAudioUri == null) return
        cancelSilenceAnalysis(); val generation = silenceGeneration
        silenceAnalysisLoading = true; silenceAnalysisProgress = 0f; silenceAnalysisError = null
        silenceAnalysisJob = viewModelScope.launch {
            try {
                val gaps = QuranSilenceAnalyzer(getApplication()).analyze(project) { progress ->
                    viewModelScope.launch { if (generation == silenceGeneration) silenceAnalysisProgress = progress }
                }
                val latest = editor
                if (generation == silenceGeneration && latest?.id == project.id && latest.timingAudioUri == project.timingAudioUri &&
                    latest.leadInMs == project.leadInMs && latest.timingOffsetMs == project.timingOffsetMs && latest.splitAtSilence) {
                    updateProject(latest.copy(measuredSilenceGaps = gaps, measuredSilenceAnalyzed = true), recordHistory = false)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { if (generation == silenceGeneration) silenceAnalysisError = error.message ?: "تعذّر قياس السكوت من تلاوة القارئ." }
            finally { if (generation == silenceGeneration) silenceAnalysisLoading = false }
        }
    }
    fun retrySilenceAnalysis() { measureReciterSilence() }
    private var televisionPlaylist = emptyList<ListeningTrack>()
    private var televisionPlaylistJob: Job? = null
    internal var televisionPlaylistName by mutableStateOf<String?>(null); private set
    internal var televisionPlaylistIndex by mutableIntStateOf(0); private set
    private var televisionPlaylistRepeat = false
    private var televisionRecording by mutableStateOf(false)
    private var televisionSelecting by mutableStateOf(false)
    private var televisionSelectionError by mutableStateOf<String?>(null)
    private var televisionAppearance: StudioProject? = null
    val televisionActive: Boolean get() = televisionState.active || televisionRecording || televisionSelecting
    internal val televisionIsRecording: Boolean get() = televisionRecording
    internal val televisionQueueSize: Int get() = televisionPlaylist.size
    internal val televisionDisplayState: TelevisionSessionState get() {
        if (!televisionRecording && !televisionSelecting) return televisionState
        val audio = listening.playback
        return TelevisionSessionState(active = true, currentProject = editor,
            chapterId = audio.track?.id?.chapterId?.toIntOrNull(),
            preparing = televisionSelectionError == null && (televisionSelecting || audio.phase == ListeningPhase.LOADING),
            error = televisionSelectionError ?: audio.failure, finished = audio.phase == ListeningPhase.ENDED,
            pausedByUser = !audio.showsPause, status = "تجهيز التلاوة…")
    }
    internal fun startTelevisionPlaylist(name: String, tracks: List<ListeningTrack>, index: Int = 0, repeat: Boolean = false) {
        if (index !in tracks.indices) return
        saveCurrent()
        stopTelevision()
        televisionPortrait = false
        televisionPlaylist = tracks.toList()
        televisionPlaylistName = name
        televisionPlaylistRepeat = repeat
        televisionAppearance = null
        selectTelevisionTrack(index)
    }
    private fun selectTelevisionTrack(index: Int) {
        val track = televisionPlaylist.getOrNull(index) ?: return
        televisionPlaylistJob?.cancel()
        televisionAppearance = editor ?: televisionAppearance
        television?.stop()
        if (listening.televisionQueueName != null) listening.stopTelevisionQueue()
        listening.pausePlayback()
        listening.pageTelevisionOwnsAudio = true
        editor = null
        televisionRecording = false; televisionSelecting = true; televisionSelectionError = null
        televisionPlaylistIndex = index
        televisionSetup = false; televisionFullscreen = true
        televisionPlaylistJob = viewModelScope.launch {
            try {
                while (television == null && startupError == null) delay(50)
                val chapter = track.id.chapterId.toIntOrNull()?.takeIf { it in 1..114 }
                val range = chapter?.let { (track.id.ayahs?.first ?: 1)..(track.id.ayahs?.last ?: QuranStructure.ayahCount(it)) }
                val native = track.id.readerId.toIntOrNull().takeIf { track.id.sourceId == "quran.com" }
                val edition = if (native == null) StudioReciter(track.id.sourceId, track.id.readerId, track.readerName) else null
                val localPage = studioRecitationSources.pageStore.listeningRecording(track.id) != null
                val timed = chapter != null && range != null && (localPage || withTimeoutOrNull(20_000) {
                    try {
                        val source = studioRecitationSources.resolve(edition ?: StudioReciter("quran.com", native.toString(), track.readerName), chapter, range)
                        when (source) {
                            is StudioSourceAudio.VerseFiles -> true
                            is StudioSourceAudio.ChapterFile -> source.timings.map { it.number } == range.toList()
                        }
                    } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { false }
                } == true)
                televisionSelecting = false
                if (timed) {
                    val queue = TelevisionQueue(native ?: 0, chapter!!, chapter, repeat = false,
                        portrait = televisionPortrait, studioReciter = edition)
                    beginTelevision { it.startTrack(queue, defaultSettings, range!!, televisionAppearance) }
                } else {
                    televisionRecording = true
                    listening.pageTelevisionOwnsAudio = false
                    listening.playTelevisionQueue(televisionPlaylistName.orEmpty(), listOf(track), 0, false, televisionBackgroundPlayback)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { televisionSelecting = true; televisionSelectionError = error.message ?: "تعذّر تجهيز التلاوة." }
        }
    }
    internal fun nextTelevisionTrack() {
        val next = televisionPlaylistIndex + 1
        if (next in televisionPlaylist.indices) selectTelevisionTrack(next)
        else if (televisionPlaylistRepeat) selectTelevisionTrack(0)
    }
    internal fun previousTelevisionTrack() {
        if (televisionPlaylistIndex > 0) selectTelevisionTrack(televisionPlaylistIndex - 1)
    }
    internal fun toggleTelevisionPlayback() {
        if (televisionRecording) listening.playPause() else television?.togglePlayback()
    }
    internal fun retryTelevision() {
        if (televisionPlaylist.isNotEmpty() && televisionDisplayState.finished) selectTelevisionTrack(0)
        else if (televisionSelecting) selectTelevisionTrack(televisionPlaylistIndex)
        else if (televisionRecording) listening.resumePlayback() else television?.retry()
    }
    fun showTelevisionSetup() { stopPlayback(); televisionLibrary?.refresh(); televisionSetup = true }
    fun startTelevision(queue: TelevisionQueue) {
        if (televisionActive) stopTelevision()
        televisionPortrait = false
        if (queue.recordedChapters == null) beginTelevision { it.start(queue.copy(portrait = false), defaultSettings) }
        else {
            val reader = queue.studioReciter?.name ?: readerLabel(queue.reciterId)
            startTelevisionPlaylist(reader, recordingCycleTracks(queue, reader), repeat = queue.repeat)
        }
    }
    fun televisionDefaultsError(): String? {
        val defaults = defaultSettings.effective()
        return QuranFonts.unavailableReason(defaults.fontId)
            ?: "أكمل اختيار الترجمة من الإعدادات الافتراضية قبل تشغيل التلفاز.".takeIf {
                defaults.translationEnabled && defaults.translationMode == "ayah" && defaults.translationResourceId == null
            }
    }
    private fun beginTelevision(start: (TelevisionSessionController) -> Unit) {
        val session = television ?: return
        if (listening.televisionQueueName != null) listening.stopTelevisionQueue()
        listening.suspendForTelevision()
        listening.pageTelevisionOwnsAudio = true
        cancelSilenceAnalysis()
        cancelAnnotationLoad(); timingJob?.cancel(); timingLoading = false
        saveCurrent(); history.clear(); redoHistory.clear(); canUndo = false; canRedo = false; editor = null
        televisionSetup = false; televisionFullscreen = true
        start(session)
        syncTelevisionBackgroundPlayback()
    }
    fun showTelevision() { if (televisionActive) televisionFullscreen = true }
    fun showTelevisionTools() {
        if (editor != null) televisionFullscreen = false
        else if (televisionRecording) stopTelevision()
        else if (televisionState.preparing || televisionSelecting) stopTelevision()
    }
    fun toggleTelevisionOrientation() {
        if (!televisionActive && listening.televisionQueueName == null) return
        televisionPortrait = !televisionPortrait
        if (televisionActive) television?.setPortrait(televisionPortrait)
    }
    fun toggleTelevisionKeepScreenOn() {
        televisionKeepScreenOn = !televisionKeepScreenOn
        preferences.setTelevisionKeepScreenOn(televisionKeepScreenOn)
    }
    fun stopTelevision() {
        televisionPlaylistJob?.cancel(); televisionPlaylistJob = null
        televisionPlaylist = emptyList(); televisionPlaylistName = null
        televisionRecording = false; televisionSelecting = false; televisionSelectionError = null
        televisionAppearance = null
        if (listening.televisionQueueName != null) listening.stopTelevisionQueue()
        cancelSilenceAnalysis()
        television?.stop(); televisionFullscreen = false; televisionSetup = false
        TelevisionPlaybackService.detach(getApplication(), playback)
        listening.pageTelevisionOwnsAudio = false
        history.clear(); canUndo = false; editor = null
    }
    private var savedDefaults by mutableStateOf(preferences.defaultSettings())
    val defaultSettings:StudioDefaults get()=savedDefaults
    fun setDefaultSettings(value: StudioDefaults) { if(value.valid()) { preferences.setDefaultSettings(value); savedDefaults=value } }
    val selectedVerseStyle: VerseStyle get()=editor?.styleForAyah(selectedEffectAyah) ?: VerseStyle()
    var fontLoading by mutableStateOf(false); private set
    var fontError by mutableStateOf<String?>(null); private set
    fun updateSelectedStyle(style: VerseStyle) {
        if(!style.valid())return
        val p=editor ?: return
        val ayah=selectedEffectAyah
        val before=p.styleForAyah(ayah)
        var next=p.copy(verseStyles=p.verseStyles+(ayah to style))
        if(before.maxWordsPerFrame!=style.maxWordsPerFrame || before.wordLimitEnabled!=style.wordLimitEnabled || before.mergeVerses!=style.mergeVerses)
            next=next.copy(frames=regroupAyah(next,ayah))
        updateProject(next)
        if(before.fontId!=style.fontId || before.translationEnabled!=style.translationEnabled || before.translationResourceId!=style.translationResourceId || before.translationMode!=style.translationMode)
            reloadProjectAnnotations()
    }
    fun applySelectedStyleToAll(property: String) {
        val p=editor ?: return; val selected=selectedVerseStyle
        fun apply(s:VerseStyle):VerseStyle=when(property) {
            "fontId"->s.copy(fontId=selected.fontId)
            "fontSize"->s.copy(fontSize=selected.fontSize)
            "textColor"->s.copy(textColor=selected.textColor)
            "position"->s.copy(textX=selected.textX,textY=selected.textY,textScale=selected.textScale)
            "textX"->s.copy(textX=selected.textX);"textY"->s.copy(textY=selected.textY);"textScale"->s.copy(textScale=selected.textScale)
            "maxLines"->s.copy(maxLines=selected.maxLines)
            "autoFitText"->s.copy(autoFitText=selected.autoFitText)
            "verseNumberStyle"->s.copy(verseNumberStyle=selected.verseNumberStyle)
            "translation"->s.copy(translationEnabled=selected.translationEnabled,translationResourceId=selected.translationResourceId,translationMode=selected.translationMode)
            "translationSize"->s.copy(translationFontSize=selected.translationFontSize)
            "translationColor"->s.copy(translationColor=selected.translationColor)
            "translationMode"->s.copy(translationMode=selected.translationMode)
            "translationEnabled"->s.copy(translationEnabled=selected.translationEnabled)
            "translationResourceId"->s.copy(translationResourceId=selected.translationResourceId)
            "wordLimitEnabled"->s.copy(wordLimitEnabled=selected.wordLimitEnabled)
            "maxWordsPerFrame"->s.copy(maxWordsPerFrame=selected.maxWordsPerFrame)
            "mergeVerses"->s.copy(mergeVerses=selected.mergeVerses)
            "segmentation"->s.copy(wordLimitEnabled=selected.wordLimitEnabled,maxWordsPerFrame=selected.maxWordsPerFrame,mergeVerses=selected.mergeVerses)
            else->s
        }
        var next=p.withVerseStyle(apply(p.defaultVerseStyle())).copy(verseStyles=p.verseStyles.mapValues { apply(it.value) })
        if(property in setOf("segmentation","wordLimitEnabled","maxWordsPerFrame","mergeVerses"))next=next.copy(frames=framesForProject(next,p.frames.flatMap { it.words }),sourceLayoutFrames=emptyList())
        updateProject(next)
        if(property in setOf("translation","translationMode","translationEnabled","translationResourceId","fontId"))reloadProjectAnnotations()
    }
    private fun regroupAyah(p:StudioProject,ayah:Int):List<StudioFrame> {
        val first=p.frames.indexOfFirst { f->f.words.any { it.ayahNumber==ayah } };if(first<0)return p.frames
        val last=p.frames.indexOfLast { f->f.words.any { it.ayahNumber==ayah } }
        val region=p.frames.subList(first,last+1).flatMap { it.words }
        val a=region.indexOfFirst { it.ayahNumber==ayah };val b=region.indexOfLast { it.ayahNumber==ayah }
        fun frame(words:List<TimedWord>)=words.takeIf { it.isNotEmpty() }?.let { StudioFrame(words=it,startMs=it.first().startMs,endMs=it.maxOf { w->w.endMs }) }
        return p.frames.take(first)+listOfNotNull(frame(region.take(a)))+framesForProject(p,region.subList(a,b+1))+listOfNotNull(frame(region.drop(b+1)))+p.frames.drop(last+1)
    }
    var repository: QuranRepository? by mutableStateOf(null); private set
    var startupError: String? by mutableStateOf(null); private set
    var startupLoaded by mutableIntStateOf(0); private set
    var startupTotal by mutableIntStateOf(115); private set
    var projectOpening by mutableStateOf(false); private set
    var projectOpenError by mutableStateOf<String?>(null)
    private var projectOpenJob: Job? = null
    var offlinePackages by mutableStateOf<List<OfflinePackage>>(emptyList()); private set
    var offlineBusy by mutableStateOf(false); private set
    var offlineDeleting by mutableStateOf(false); private set
    internal var offlineTransfer by mutableStateOf<DownloadTransfer?>(null); private set
    var offlineSingleBody by mutableStateOf(false); private set
    var offlineProgress by mutableStateOf<Float?>(null); private set
    var offlineStatus by mutableStateOf<String?>(null); private set
    var offlineError by mutableStateOf<String?>(null); private set
    private var offlineJob: Job? = null
    private suspend fun readOfflinePackages() = QuranOfflineStore(getApplication()).packages().filter { it.kind in setOf("text", "timing", "audio", "translation") }

    private var offlineRefresh: Job? = null
    fun refreshOfflinePackages() {
        if (offlineBusy || offlineDeleting) return
        offlineRefresh?.cancel()
        offlineRefresh = viewModelScope.launch { offlinePackages = readOfflinePackages() }
    }
    fun clearOfflineResult() {
        if (offlineBusy || offlineDeleting) return
        offlineProgress = null
        offlineTransfer = null
        offlineStatus = null
        offlineError = null
    }
    fun downloadOffline(surahId: Int, reciterId: Int, includeText: Boolean, includeTiming: Boolean, includeAudio: Boolean, translationId: Int?, includeBasmalah: Boolean = false) {
        if (offlineBusy || offlineDeleting) return
        val repo = repository ?: return
        offlineRefresh?.cancel()
        offlineBusy=true; offlineProgress=null; offlineError=null; offlineStatus="تجهيز التنزيل…"
        val withPrefix = includeBasmalah && surahId !in setOf(1, 9)
        offlineSingleBody = !withPrefix && !includeTiming && !includeAudio && (includeText xor (translationId != null))
        val transfer = DownloadTransfer()
        offlineTransfer = transfer
        offlineJob=viewModelScope.launch(transfer) {
            try {
                val downloader=QuranOfflineDownloader(getApplication())
                val name = studioReciters.firstOrNull { it.id == reciterId }?.presentation()?.name
                downloader.download(repo,surahId,reciterId,includeText,includeTiming,includeAudio,translationId, finalBatch = !withPrefix, reciterName = name) { fraction,status ->
                    withContext(Dispatchers.Main.immediate) { offlineProgress=fraction?.let { if(withPrefix) it/2 else it }; offlineStatus=status }
                }
                if(withPrefix) downloader.download(repo,1,reciterId,includeText,includeTiming,includeAudio,translationId, reciterName = name) { fraction,status ->
                    withContext(Dispatchers.Main.immediate) { offlineProgress=fraction?.let { .5f+it/2 }; offlineStatus="البسملة · $status" }
                }
                transfer.complete()
                offlineStatus="اكتمل تنزيل البيانات المختارة."; offlineProgress=1f
            } catch (cancel: CancellationException) { offlineStatus="أُلغي التنزيل. بقيت الأجزاء المكتملة محفوظة."; throw cancel }
            catch (error: Exception) { offlineError=error.message ?: "تعذّر تنزيل البيانات. أعد المحاولة."; offlineStatus=null }
            finally { withContext(NonCancellable) { offlinePackages=readOfflinePackages(); offlineBusy=false } }
        }
    }
    fun cancelOfflineDownload() { offlineJob?.cancel() }
    fun deleteOfflinePackages(ids: List<String>) {
        if (offlineBusy || offlineDeleting || ids.isEmpty()) return
        offlineRefresh?.cancel()
        offlineProgress = null
        offlineDeleting = true
        offlineError = null
        offlineStatus = null
        offlineTransfer = null
        viewModelScope.launch {
            try {
                QuranOfflineStore(getApplication()).remove(ids)
                offlineStatus = if (ids.size == 1) "حُذف التنزيل من الجهاز." else "حُذفت تنزيلات السورة من الجهاز."
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { offlineError=e.message ?: "تعذّر حذف التنزيل." }
            finally { withContext(NonCancellable) { offlinePackages=readOfflinePackages(); offlineDeleting=false } }
        }
    }
    var projects by mutableStateOf(preferences.projects()); private set
    fun refreshProjects() {viewModelScope.launch {projects=withContext(Dispatchers.IO){preferences.projects().filterNot {preferences.isProjectDeleted(it.id)}}}}
    var editor by mutableStateOf<StudioProject?>(null); private set
    var previewIndex by mutableIntStateOf(0)
    var previewPlaying by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var exportProgress by mutableStateOf<Int?>(null); private set
    var exportedUri by mutableStateOf<Uri?>(null)
    var exportError by mutableStateOf<String?>(null)
    var exportJob: Job? = null; private set
    private val history = ArrayDeque<StudioProject>()
    var canUndo by mutableStateOf(false); private set
    var timelineMs by mutableLongStateOf(0L)
    var timingLoading by mutableStateOf(false); private set
    var timingError by mutableStateOf<String?>(null)
    private var timingJob: Job? = null
    private var audioCleanupJob: Job? = null
    private val connectivity = application.getSystemService(ConnectivityManager::class.java)
    var online by mutableStateOf(hasInternet()); private set
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refreshConnection()
        override fun onLost(network: Network) = refreshConnection()
    }
    private var startupJob: Job? = null
    var studioReciters by mutableStateOf<List<QuranChapterReciter>>(emptyList()); private set
    internal val studioRecitationSources by lazy { StudioSourceAudioResolver(getApplication()) }
    private val publisherAssets by lazy { PublicAssetCache.from(getApplication()) }
    internal var studioCatalogWindow by mutableLongStateOf(-1L); private set
    internal val studioWordTimings by lazy { StudioWordTimingVerifier(studioRecitationSources) }
    private var changingReader: Job? = null
    internal suspend fun hasStudioWords(id: Int?, edition: StudioReciter?, ranges: Map<Int, IntRange>): Boolean {
        val quran = repository ?: return false
        val native = if (edition == null && id != null) studioReciters.firstOrNull { it.id == id }
            ?: catalogAudio.publishedChapterReciters().firstOrNull { it.id == id } else null
        return studioWordTimings.verify(native, edition, ranges, quran)
    }
    private val catalogAudio by lazy { QuranAudioRepository(getApplication()) }
    private val nativeTimingCoverage = mutableMapOf<Pair<Int, Int>, Set<Int>>()
    internal suspend fun verifyNativeReciter(id: Int, ranges: Map<Int, IntRange>) {
        val reader = studioReciters.firstOrNull { it.id == id } ?: error("قارئ المشروع غير متاح.")
        if (reader.pageRecitationId != null || ranges.isEmpty()) return
        val savedPages = QuranPageAudioRepository(getApplication()).listeningInventory().map { it.trackId }
            .filter { it.sourceId == "quran.com" && it.readerId == id.toString() }
        coroutineScope {
            val permits = Semaphore(4)
            ranges.map { (chapter, range) -> async {
                val key = id to chapter
                val local = savedPages.any { track -> track.chapterId == chapter.toString() &&
                    (track.ayahs == null || range.first >= track.ayahs.first && range.last <= track.ayahs.last) }
                if (local || nativeTimingCoverage[key]?.containsAll(range.toList()) == true) return@async
                permits.withPermit {
                    val available = studioRecitationSources.localChapter(id, chapter)?.timings?.takeIf { it.isNotEmpty() }
                        ?.map { it.number }?.toSet() ?: withTimeoutOrNull(40_000) { catalogAudio.timedAyahs(id, chapter) }
                        ?: error("انتهت مهلة التحقق من توقيت السورة $chapter.")
                    check(range.all { it in available }) { "لا تتوفر توقيتات جميع الآيات المطلوبة في السورة $chapter لهذا الإصدار." }
                    nativeTimingCoverage[key] = available
                }
            } }.awaitAll()
        }
    }
    var recitersLoading by mutableStateOf(false); private set
    var recitersError by mutableStateOf<String?>(null); private set
    var translationResources by mutableStateOf<List<QuranTranslationResource>>(emptyList()); private set
    private var translationCatalogLoading by mutableStateOf(false)
    private var translationTextLoading by mutableStateOf(false)
    private var translationCatalogError by mutableStateOf<String?>(null)
    private var translationTextError by mutableStateOf<String?>(null)
    val translationsLoading: Boolean get() = translationCatalogLoading || translationTextLoading
    val translationError: String? get() = translationTextError ?: translationCatalogError
    private var translationGeneration = 0
    private var translationJob: Job? = null
    val selectedEffectAyah: Int get() = selectedAyahOverride ?: editor?.frames?.getOrNull(previewIndex)?.words?.firstOrNull()?.ayahNumber ?: 0
    fun setSelectedVerseEffects(effects: TextEffects) {
        val p = editor ?: return
        updateProject(p.copy(verseEffects = p.verseEffects + (selectedEffectAyah to effects)))
    }
    fun applySelectedEffectsToAll() {
        val p = editor ?: return
        updateProject(p.copy(textEffects = p.verseEffects[selectedEffectAyah] ?: p.textEffects, verseEffects = emptyMap()))
    }
    fun setWordLimitEnabled(enabled: Boolean) {
        val p = editor ?: return
        val next = p.copy(wordLimitEnabled = enabled)
        updateProject(next.copy(frames = framesForProject(next, p.frames.flatMap { it.words })))
        selectFrame(0)
    }
    fun loadTranslationResources() {
        if (translationCatalogLoading) return
        translationCatalogLoading = true; translationCatalogError = null
        viewModelScope.launch {
            try { translationResources = QuranTranslationRepository(getApplication()).resources() }
            catch (cancel: CancellationException) { throw cancel }
            catch (e: Exception) { translationCatalogError = e.message ?: "تعذّر تحميل قائمة الترجمات." }
            finally { translationCatalogLoading = false }
        }
    }
    fun setTranslationEnabled(enabled: Boolean) = updateSelectedStyle(selectedVerseStyle.copy(translationEnabled=enabled))
    fun selectTranslationResource(id: Int) = updateSelectedStyle(selectedVerseStyle.copy(translationResourceId=id,translationEnabled=true,translationMode="ayah"))
    private fun cancelAnnotationLoad() {
        translationGeneration++
        translationJob?.cancel(); translationJob=null
        translationTextLoading=false; fontLoading=false
        translationTextError=null; fontError=null
    }
    fun reloadProjectAnnotations() {
        cancelAnnotationLoad(); val generation=translationGeneration
        translationTextLoading=true; translationTextError=null; fontLoading=true; fontError=null
        translationJob=viewModelScope.launch {
            try { prepareTranslation(generation) }
            catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) { if(generation==translationGeneration) { translationTextError=error.message ?: "تعذّر تجهيز بيانات العرض.";fontError=translationTextError } }
            finally { if(generation==translationGeneration) { translationTextLoading=false;fontLoading=false } }
        }
    }
    private suspend fun prepareTranslation(generation:Int=translationGeneration) {
        val p=editor ?: return; val repo=repository ?: return
        val readyAyahs=p.frames.flatMap { it.words }.map { it.ayahNumber }.filter { it>0 }.distinct()
        if(readyAyahs.isEmpty())return
        val preparedScope=if(!p.sourceAudioComplete)p.copy(startAyah=readyAyahs.min(),endAyah=readyAyahs.max()) else p
        val info=annotationLoader(getApplication(),preparedScope,repo)
        if(generation!=translationGeneration || editor?.id!=p.id)return
        val latest=editor ?: return
        if(!annotationSourcesMatch(p,latest))return
        updateProject(latest.copy(verseAnnotations=latest.verseAnnotations+info),recordHistory=false)
    }
    private fun annotationSourcesMatch(first:StudioProject,second:StudioProject):Boolean {
        if(first.surahId!=second.surahId || first.startAyah!=second.startAyah || first.endAyah!=second.endAyah || first.includeBasmalah!=second.includeBasmalah)return false
        val ayahs=(first.startAyah..first.endAyah).toList()+if(first.includeBasmalah && first.startAyah==1 && first.surahId !in setOf(1,9))listOf(0) else emptyList()
        return ayahs.all { ayah ->
            val a=first.styleForAyah(ayah); val b=second.styleForAyah(ayah)
            a.fontId==b.fontId && a.translationEnabled==b.translationEnabled &&
                a.translationResourceId==b.translationResourceId && a.translationMode==b.translationMode
        }
    }

    init {
        viewModelScope.launch {
            snapshotFlow { televisionRecording to listening.playback }.collect { (recording, audio) ->
                if (recording) {
                    previewPlaying = audio.phase == ListeningPhase.PLAYING
                    playbackBuffering = audio.phase == ListeningPhase.LOADING
                    if (audio.canReadVerseTiming) listening.loadVersePositions()
                    if (audio.phase == ListeningPhase.ENDED) nextTelevisionTrack()
                }
            }
        }
        viewModelScope.launch {
            playback.state.collect { state ->
                // Preparation can finish after ON_STOP; it must obey the same opt-in as existing audio.
                if (state.playing && !appInForeground && (!televisionActive || !televisionBackgroundPlayback || !TelevisionPlaybackService.isAttached(playback))) {
                    playback.pause()
                    return@collect
                }
                if (televisionRecording) return@collect
                previewPlaying = state.playing
                playbackError = state.error
                playbackBuffering = state.buffering
                syncPlaybackPosition(state.positionMs)
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 24) connectivity.registerDefaultNetworkCallback(networkCallback)
        else connectivity.registerNetworkCallback(android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback)
        if (cleanedOldAudio.compareAndSet(false, true)) audioCleanupJob = viewModelScope.launch { QuranTimingRepository.clearTemporaryAudio(getApplication()) }
        loadQuran(); refreshOfflinePackages()
    }
    private fun hasInternet(): Boolean = connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.let {
        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } == true
    fun refreshConnection() {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            online = hasInternet()
            // Downloaded source packages and prepared local media continue working without a network.
        }
    }
    fun loadReciters() {
        if (recitersLoading) return
        publisherAssets.refreshPublishers()
        requestReciterCatalog()
    }

    private fun requestReciterCatalog() {
        if (recitersLoading) return
        studioCatalogWindow = publisherAssets.publisherWindow()
        nativeTimingCoverage.clear()
        recitersLoading = true; recitersError = null
        viewModelScope.launch {
            try {
                try {
                    val readers = catalogAudio.chapterReciters()
                    if (readers != studioReciters) DeviceRecordingChanges.changed()
                    studioReciters = readers
                }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) {
                    if (publisherAssets.isOnline()) studioReciters = emptyList()
                    recitersError = "تعذّر تحميل قائمة قرّاء الاستوديو. أعد المحاولة."
                }
            } finally { recitersLoading = false }
        }
    }
    fun ensureStudioReciters() {
        if (studioCatalogWindow != publisherAssets.publisherWindow() || studioReciters.isEmpty() && recitersError == null) requestReciterCatalog()
    }
    fun selectStudioReciter(id: Int?, reciter: StudioReciter? = null) {
        val p = editor ?: return
        changingReader?.cancel()
        if (reciter == null && (id == null || televisionActive && studioReciters.none { it.id == id })) return
        if (p.studioReciter == reciter && (reciter != null || p.reciterId == id)) return
        if (!televisionActive) {
            changingReader = viewModelScope.launch {
                try {
                    if (!hasStudioWords(id, reciter, p.requiredStudioRanges())) { message = missingStudioWords; return@launch }
                    val current = editor ?: return@launch
                    if (current.id == p.id && !televisionActive && current.requiredStudioRanges() == p.requiredStudioRanges())
                        applyStudioReciter(current, id, reciter)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { message = "تعذّر التحقق من توقيت كلمات هذا الإصدار. أعد المحاولة." }
            }
        } else {
            val active = televisionState.configuration ?: return
            changingReader = viewModelScope.launch {
                try {
                    val recorded = televisionRecordingChapters(id, reciter, active.startChapter, active.endChapter)
                    val current = editor ?: return@launch
                    if (!televisionActive || televisionState.configuration != active) return@launch
                    if (recorded == null) applyStudioReciter(current, id, reciter)
                    else {
                        val queue = active.copy(reciterId = id ?: 0, studioReciter = reciter, recordedChapters = recorded)
                        val name = reciter?.name ?: readerLabel(queue.reciterId)
                        val tracks = recordingCycleTracks(queue, name)
                        val index = tracks.indexOfFirst { track ->
                            val chapter = track.id.chapterId.toInt()
                            if (queue.reverse) chapter <= current.surahId else chapter >= current.surahId
                        }
                        startTelevisionPlaylist(name, tracks, index.coerceAtLeast(0), queue.repeat)
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (error: Exception) { message = error.message ?: "تعذّر التحقق من تسجيلات القارئ." }
            }
        }
    }
    private fun applyStudioReciter(p: StudioProject, id: Int?, reciter: StudioReciter?) {
        stopPlayback(); timingJob?.cancel(); timingJob = null; timingLoading = false; timingError = null
        updateProject(p.copy(reciterId = id ?: 7, studioReciter = reciter, audioUri = null, includeRecitation = true,
            requireWordTiming = !televisionActive,
            reciterDisplayName = reciter?.name ?: readerLabel(id ?: 7), sourceAudioPages = emptyList(),
            sourceAudioManifestKey = null, sourceAudioComplete = false, frames = emptyList(),
            sourceLayoutFrames = p.sourceLayoutFrames.ifEmpty { p.frames }, timingAudioUri = null, timingOffsetMs = 0,
            timingSource = "manual", usesQuaTiming = false, measuredSilenceGaps = emptyList(), measuredSilenceAnalyzed = false))
        if (televisionActive) { television?.retry(); return }
        loadExactTiming()
    }
    fun setIncludeBasmalah(include: Boolean) {
        val p = editor ?: return
        if (televisionActive || p.includeBasmalah == include) return
        stopPlayback(); timingJob?.cancel(); timingJob = null; timingLoading = false
        updateProject(p.copy(includeBasmalah = include, requireWordTiming = true,
            sourceAudioPages = emptyList(), sourceAudioManifestKey = null, sourceAudioComplete = false,
            timingAudioUri = null, timingOffsetMs = 0, timingSource = "manual", usesQuaTiming = false,
            measuredSilenceGaps = emptyList(), measuredSilenceAnalyzed = false,
            frames = if (include) p.frames else p.frames.mapNotNull { f ->
                val words = f.words.filter { it.ayahNumber > 0 }
                words.takeIf { it.isNotEmpty() }?.let { f.copy(words = it, startMs = it.first().startMs, endMs = it.maxOf { word -> word.endMs }) }
            }))
        loadExactTiming()
        reloadProjectAnnotations()
    }
    fun loadQuran() {
        if (startupJob?.isActive == true) return
        startupError = null; startupLoaded = 0
        startupJob = viewModelScope.launch {
            try {
                val repo = QuranRepository(getApplication())
                startupTotal = 1
                repo.initializeChapters()
                startupLoaded = 1
                repository = repo
                if(televisionLibrary==null) {
                    val library=TelevisionLibraryController(getApplication(),viewModelScope,repo)
                    televisionLibrary=library
                    viewModelScope.launch { library.state.collect { televisionLibraryState=it } }
                }
                if (television == null) {
                    val session = TelevisionSessionController(getApplication(), viewModelScope, repo, playback)
                    television = session
                    viewModelScope.launch {
                        session.state.collect { state ->
                            televisionState = state
                            if (state.finished && televisionPlaylist.isNotEmpty()) { nextTelevisionTrack(); return@collect }
                            syncTelevisionBackgroundPlayback()
                            val project = state.currentProject
                            if (state.active && project != null && editor != project) {
                                val newPage=editor?.id!=project.id
                                cancelAnnotationLoad(); timingJob?.cancel(); timingLoading = false; timingError = null
                                if(newPage) { history.clear();redoHistory.clear();canUndo=false;canRedo=false;selectedAyahOverride=null }
                                editor=project.copy(reciterDisplayName=readerLabel(project))
                                syncPlaybackPosition(playback.state.value.positionMs)
                            }
                        }
                    }
                }
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { startupError = error.message ?: "تعذّر جلب الفهرس من Quran.com. اتصل بالإنترنت وأعد المحاولة." }
        }
    }
    private fun readerLabel(id:Int):String=studioReciters.firstOrNull { it.id==id }?.presentation()?.name.orEmpty()
    private fun readerLabel(project: StudioProject): String = project.studioReciter?.name ?: readerLabel(project.reciterId)
    fun reciterUnavailableReason(id:Int,requiredChapters:Set<Int> = emptySet()):String? {
        val reciter=studioReciters.firstOrNull {it.id==id}
            ?:return if(recitersLoading)"انتظر اكتمال تحميل القرّاء." else "القارئ المحدد غير متاح. أعد تحميل قائمة القرّاء."
        val availability=pageReciterAvailability(reciter,requiredChapters,offlinePackages)
        return availability.reason.takeUnless {availability.available}
    }
    fun createProject(project: StudioProject) {
        if (projectOpening) return
        projectOpening = true
        projectOpenError = null
        projectOpenJob = viewModelScope.launch {
            val strict = project.copy(requireWordTiming = true)
            try {
                if (!hasStudioWords(strict.reciterId.takeIf { strict.studioReciter == null }, strict.studioReciter, strict.requiredStudioRanges())) {
                    projectOpenError = missingStudioWords
                    return@launch
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { projectOpenError = "تعذّر التحقق من توقيت كلمات المشروع. أعد المحاولة."; return@launch }
            finally { projectOpening = false }
            openProject(strict)
        }
    }
    fun openProject(project: StudioProject) {
        if(project.sourceMode==ProjectSourceMode.MANUAL) {projectOpenError="استوديو الصوت والتوقيت اليدوي منفصل، ولم يُفعّل في هذه النسخة بعد.";return}
        if (projectOpening) return
        if (televisionActive) stopTelevision()
        val repo=repository ?: return
        ensureStudioReciters()
        val ready=runCatching { repo.verses(project.surahId); if(project.includeBasmalah && project.startAyah==1 && project.surahId !in setOf(1,9)) repo.verse(1,1) }.isSuccess
        // Old manual-audio projects migrate to the selected Quran.com recitation.
        val sourceProject=project.copy(audioUri=null, timingAudioUri=project.timingAudioUri.takeIf { project.audioUri==null })
        if(ready) { hydrateProject(sourceProject); return }
        projectOpening=true; projectOpenError=null
        projectOpenJob=viewModelScope.launch {
            try {
                repo.ensureChapter(project.surahId)
                if(project.includeBasmalah && project.startAyah==1 && project.surahId !in setOf(1,9)) repo.ensureChapter(1)
                hydrateProject(sourceProject)
            } catch(cancel: CancellationException) { throw cancel }
            catch(error: Exception) { projectOpenError=error.message ?: "حمّل نص السورة أو اتصل بالإنترنت لفتح المشروع." }
            finally { projectOpening=false }
        }
    }
    private fun hydrateProject(project: StudioProject) {
        if(project.includeRecitation && project.sourceMode==ProjectSourceMode.QURAN_COM) {
            cancelSilenceAnalysis();cancelAnnotationLoad();stopPlayback();timingJob?.cancel()
            history.clear();redoHistory.clear();canUndo=false;canRedo=false;selectedAyahOverride=null
            editor=project.copy(frames=emptyList(),sourceLayoutFrames=project.sourceLayoutFrames.ifEmpty { project.frames },
                sourceAudioPages=emptyList(),sourceAudioComplete=false,timingAudioUri=null,timingOffsetMs=0,
                measuredSilenceGaps=emptyList(),measuredSilenceAnalyzed=false,timingSource="manual",usesQuaTiming=false,
                reciterDisplayName=readerLabel(project))
            previewIndex=0;timelineMs=0;playback.setProject(editor)
            saveCurrent();loadExactTiming();return
        }
        cancelSilenceAnalysis()
        cancelAnnotationLoad()
        stopAudio(); history.clear(); redoHistory.clear(); canUndo = false; canRedo = false
        timingJob?.cancel(); timingLoading = false; timingError = null
        val verses = repository?.verses(project.surahId)?.filter { it.number in project.startAyah..project.endAyah }.orEmpty()
        // Reconcile saved text with the current Quran.com source rather than retaining an old publisher's text.
        val canonical = verses.flatMap { verse -> verse.publisherTokens().mapIndexed { i, text -> Triple(verse.number, i + 1, text) } }
        val actual = project.frames.flatMap { it.words }.filter { it.ayahNumber != 0 }
        val canonicalByKey = canonical.associate { (a, w, text) -> (a to w) to text }
        val actualKeys=actual.map { it.ayahNumber to it.wordIndex }
        val sameWords = actualKeys.toSet()==canonicalByKey.keys && actual.all { it.surahId==project.surahId } &&
            actual.zipWithNext().all { (a,b) -> a.startMs<=b.startMs }
        val verseWordCounts = canonical.groupingBy { it.first }.eachCount()
        val basmalah = if(project.includeBasmalah && project.startAyah==1 && project.surahId !in setOf(1,9)) repository?.verse(1, 1)?.publisherTokens().orEmpty() else emptyList()
        val sourceFrames = if (sameWords) project.frames.map { f -> f.copy(words = f.words.map { word -> word.copy(
            text = if (word.ayahNumber == 0) basmalah.getOrNull(word.wordIndex - 1) ?: "" else canonicalByKey.getValue(word.ayahNumber to word.wordIndex),
            isVerseEnd = word.ayahNumber > 0 && word.wordIndex == verseWordCounts[word.ayahNumber],
        ) }) } else emptyList()
        val timingFileExists = project.timingAudioUri?.let { uri -> !uri.startsWith("file:") || java.io.File(Uri.parse(uri).path.orEmpty()).isFile } == true
        editor = if (sourceFrames.isEmpty() && verses.isNotEmpty()) project.copy(
            frames = shiftFrames(framesForProject(project, manualTimedWords(verses, project.secondsPerVerse)),project.leadInMs),
            timingAudioUri = null, timingOffsetMs = 0, timingSource = "manual",
        ) else project.copy(frames = sourceFrames,
            timingAudioUri = project.timingAudioUri.takeIf { timingFileExists },
            timingSource = if (timingFileExists) project.timingSource else "manual")
        repository?.let { editor = editor?.copy(verseAnnotations = annotations(it, project.surahId)) }
        timelineMs = 0; previewIndex = 0; previewPlaying = false; exportError = null; exportedUri = null
        playback.setProject(editor, positionMs = 0)
        saveCurrent()
        reloadProjectAnnotations()
    }
    fun updateProject(project: StudioProject, recordHistory: Boolean = true, persist:Boolean = true) {
        val previous = editor ?: return
        if (previous == project) return
        if (recordHistory) { history.addLast(previous); while (history.size > 30) history.removeFirst();redoHistory.clear();canRedo=false }
        canUndo = history.isNotEmpty()
        var next=if (televisionActive) project.copy(includeRecitation = true) else project
        if(recordHistory && previous.frames!==next.frames && previous.leadInMs==next.leadInMs &&
            previous.reciterId==next.reciterId && previous.studioReciter==next.studioReciter &&
            previous.sourceLayoutFrames===next.sourceLayoutFrames) {
            val tail=remainingReferenceGroups(previous.sourceLayoutFrames,previous.frames.sumOf {it.words.size})
            next=next.copy(sourceLayoutFrames=next.frames+tail)
        }
        if(previous.leadInMs!=next.leadInMs) {
            val delta = next.leadInMs-previous.leadInMs
            next=next.copy(frames=shiftFrames(next.frames,delta), measuredSilenceGaps=next.measuredSilenceGaps.map { it.copy(startMs=it.startMs+delta,endMs=it.endMs+delta) })
        }
        if(previous.splitAtSilence!=next.splitAtSilence || previous.silenceGapMs!=next.silenceGapMs || previous.measuredSilenceGaps!=next.measuredSilenceGaps)
            next=next.copy(frames=framesForProject(next,next.frames.flatMap { it.words }))
        next=next.copy(layerOrder=next.resolvedLayerOrder())
        editor = next.copy(updatedAt = System.currentTimeMillis())
        if(previous.timingAudioUri!=next.timingAudioUri || previous.sourceAudioPages!=next.sourceAudioPages ||
            previous.includeRecitation!=next.includeRecitation || previous.leadInMs!=next.leadInMs || previous.tailOutMs!=next.tailOutMs ||
            previous.sourceAudioComplete!=next.sourceAudioComplete || (previous.frames!==next.frames && previous.sourceEndMs()!=next.sourceEndMs()))playback.setProject(editor)
        if (persist && televisionActive) editor?.let { television?.updateSettings(it) }
        if(persist)saveCurrent()
        if (!next.splitAtSilence || previous.timingAudioUri != next.timingAudioUri) cancelSilenceAnalysis()
        if (next.splitAtSilence && !next.measuredSilenceAnalyzed &&
            (previous.splitAtSilence!=next.splitAtSilence || previous.timingAudioUri!=next.timingAudioUri || previous.leadInMs != next.leadInMs)) measureReciterSilence()
    }
    fun undo() {
        if (history.isEmpty()) return
        val previous=editor ?: return
        val snapshot=history.removeLast()
        redoHistory.addLast(previous);while(redoHistory.size>30)redoHistory.removeFirst()
        restoreHistory(snapshot,previous)
    }
    fun commitSliderEdit(previous: StudioProject) {
        val current=editor ?: return
        if (editableHistoryState(current)==editableHistoryState(previous)) return
        history.addLast(previous)
        while (history.size > 30) history.removeFirst()
        canUndo = true
        redoHistory.clear();canRedo=false
    }
    fun redo() {
        val current=editor ?: return; if(redoHistory.isEmpty())return
        val snapshot=redoHistory.removeLast();history.addLast(current);while(history.size>30)history.removeFirst()
        restoreHistory(snapshot,current)
    }
    /** Source preparation is not an edit: restoring preferences keeps newer verified media and clocks. */
    private fun restoreHistory(snapshot:StudioProject,current:StudioProject) {
        cancelSilenceAnalysis()
        val sameSource=sameHistorySource(snapshot,current)
        val restored=if(sameSource)historyWithPreparedSource(snapshot,current) else snapshot.copy(updatedAt=System.currentTimeMillis())
        val refresh=translationTextLoading || fontLoading || translationTextError!=null || fontError!=null || !annotationSourcesMatch(current,restored)
        if(!sameSource) { timingJob?.cancel();timingJob=null;timingLoading=false;audioPreparing=false;cancelAnnotationLoad() }
        stopPlayback();editor=restored;canUndo=history.isNotEmpty();canRedo=redoHistory.isNotEmpty()
        if(selectedLayerId !in setOf(null,"verse","background") && restored.mediaLayers.none {it.id==selectedLayerId})selectedLayerId="verse"
        seekTimeline(timelineMs)
        if(televisionActive)television?.updateSettings(restored)
        saveCurrent()
        if(!sameSource && restored.sourceMode==ProjectSourceMode.QURAN_COM && restored.includeRecitation)loadExactTiming()
        else if(refresh)reloadProjectAnnotations()
        if(sameSource && restored.splitAtSilence && !restored.measuredSilenceAnalyzed)measureReciterSilence()
    }
    private fun sameHistorySource(first:StudioProject,second:StudioProject):Boolean =
        first.id==second.id && first.surahId==second.surahId && (televisionActive || (first.startAyah==second.startAyah && first.endAyah==second.endAyah)) &&
            first.reciterId==second.reciterId && first.studioReciter==second.studioReciter &&
            first.includeBasmalah==second.includeBasmalah && first.sourceMode==second.sourceMode
    private fun historyWithPreparedSource(snapshot:StudioProject,current:StudioProject):StudioProject {
        if(current.sourceMode!=ProjectSourceMode.QURAN_COM || current.timingSource !in setOf("quran-api","quran-mixed-api") || current.frames.isEmpty())
            return snapshot.copy(updatedAt=System.currentTimeMillis())
        val words=shiftFrames(current.frames,-current.leadInMs).flatMap {it.words}
        val source=snapshot.copy(startAyah=if(televisionActive)current.startAyah else snapshot.startAyah,endAyah=if(televisionActive)current.endAyah else snapshot.endAyah,
            sourceAudioPages=current.sourceAudioPages,sourceAudioManifestKey=current.sourceAudioManifestKey,
            sourceAudioComplete=current.sourceAudioComplete,timingAudioUri=current.timingAudioUri,timingOffsetMs=current.timingOffsetMs,
            timingSource=current.timingSource,usesQuaTiming=current.usesQuaTiming,reciterDisplayName=current.reciterDisplayName,
            measuredSilenceGaps=shiftSilenceGaps(current.measuredSilenceGaps,snapshot.leadInMs-current.leadInMs),
            measuredSilenceAnalyzed=current.measuredSilenceAnalyzed,updatedAt=System.currentTimeMillis())
        var seed=if(televisionActive)snapshot.frames else snapshot.sourceLayoutFrames.ifEmpty {snapshot.frames}
        if(televisionActive && words.isNotEmpty()) {
            val first=words.first()
            val skip=seed.flatMap {it.words}.indexOfFirst { word -> word.surahId==first.surahId && word.ayahNumber==first.ayahNumber &&
                word.wordIndex==first.wordIndex && word.startMs-snapshot.leadInMs==first.startMs && word.endMs-snapshot.leadInMs==first.endMs }
            if(skip>0)seed=remainingReferenceGroups(seed,skip)
        }
        val references=readyReferenceGroups(seed,words,source)
        val frames=shiftFrames(if(references.isEmpty())framesForProject(source,words) else retimeFramesForProject(source,references,words),snapshot.leadInMs)
        val info=current.verseAnnotations.mapValues { (ayah,annotation) ->
            val old=current.styleForAyah(ayah);val restored=snapshot.styleForAyah(ayah);val historic=snapshot.verseAnnotations[ayah]
            val sameTranslation=old.translationEnabled==restored.translationEnabled && old.translationResourceId==restored.translationResourceId && old.translationMode==restored.translationMode
            annotation.copy(translation=if(sameTranslation)annotation.translation else historic?.translation.orEmpty(),
                wordTranslations=if(sameTranslation)annotation.wordTranslations else historic?.wordTranslations.orEmpty(),
                wordGlyphs=if(old.fontId==restored.fontId)annotation.wordGlyphs else historic?.wordGlyphs ?: annotation.wordGlyphs)
        }
        return source.copy(frames=frames,sourceLayoutFrames=frames+remainingReferenceGroups(seed,words.size),verseAnnotations=info)
    }
    private fun editableHistoryState(project:StudioProject):StudioProject = project.copy(updatedAt=0,frames=emptyList(),sourceLayoutFrames=emptyList(),
        sourceAudioPages=emptyList(),sourceAudioManifestKey=null,sourceAudioComplete=false,timingAudioUri=null,timingOffsetMs=0,timingSource="manual",
        reciterDisplayName="",usesQuaTiming=false,measuredSilenceGaps=emptyList(),measuredSilenceAnalyzed=false,verseAnnotations=emptyMap())
    fun saveCurrent() {
        if (televisionActive) return
        val snapshot=editor ?: return
        pendingProjectSnapshots[snapshot.id]=snapshot
        publishSavedProjects(projects)
        pendingProjectSaves++;savingProject=true
        viewModelScope.launch {
            try {
                projectSaveMutex.withLock {
                    val saved=withContext(Dispatchers.IO) { preferences.saveProject(snapshot);preferences.projects() }
                    if(pendingProjectSnapshots[snapshot.id]===snapshot)pendingProjectSnapshots.remove(snapshot.id)
                    publishSavedProjects(saved)
                }
            } catch(cancel:CancellationException){throw cancel}
            catch (_:Exception){message="تعذّر حفظ المشروع. صدّر ملفه للاحتفاظ بالتعديلات."}
            finally {pendingProjectSaves--;savingProject=pendingProjectSaves>0}
        }
    }
    private fun publishSavedProjects(saved:List<StudioProject>) {
        projects=(pendingProjectSnapshots.values+saved).distinctBy {it.id}
            .filterNot {preferences.isProjectDeleted(it.id)}.sortedByDescending {it.updatedAt}
    }
    fun closeEditor() {
        cancelSilenceAnalysis()
        if (televisionActive) { stopTelevision(); return }
        cancelAnnotationLoad()
        stopAudio(); timingJob?.cancel(); timingLoading = false; previewPlaying = false; saveCurrent(); editor = null
        playback.setProject(null)
        audioCleanupJob = viewModelScope.launch { QuranTimingRepository.clearTemporaryAudio(getApplication()) }
    }
    fun seekTimeline(time: Long) {
        syncPlaybackPosition(time)
        val target = timelineMs
        val resume = previewPlaying
        playback.setProject(editor)
        playback.seek(target, resume = resume)
        syncPlaybackPosition(target)
    }
    private fun syncPlaybackPosition(time: Long) {
        val frames = editor?.frames.orEmpty()
        val p=editor
        val minimum=if(televisionActive)frames.minOfOrNull {it.startMs} ?: 0L else 0L
        timelineMs = time.coerceIn(minimum,p?.durationMs() ?: minimum)
        previewIndex = frames.indexOfLast { timelineMs >= it.startMs }.coerceAtLeast(0)
    }
    fun selectFrame(index: Int) {
        stopPlayback()
        editor?.frames?.getOrNull(index)?.let { seekTimeline(it.startMs) }
    }
    fun resetSelectedSegmentation() {
        val project = editor ?: return
        updateProject(project.copy(frames = regroupAyah(project, selectedEffectAyah)))
    }
    fun regroup(wordsPerFrame: Int, merge: Boolean) {
        val p = editor ?: return
        val words = p.frames.flatMap { it.words }.sortedBy { it.startMs }
        val next = p.copy(maxWordsPerFrame = wordsPerFrame.coerceIn(1,100), mergeVerses = merge)
        updateProject(next.copy(frames = framesForProject(next, words)))
        selectFrame(0)
    }
    fun setSelectedWordCount(count: Int) {
        val p = editor ?: return
        if (count < 1) return
        val selected = p.frames.getOrNull(previewIndex) ?: return
        if (isAyahTimedFrame(selected)) { message="هذه الآية تستخدم توقيت الآية الرسمي لعدم توفر توقيت كل كلماتها؛ تبقى كاملة في إطار واحد."; return }
        var frames = p.frames
        while (frames.first { it.id == selected.id }.wordCount < count && frames.indexOfFirst { it.id == selected.id } < frames.lastIndex) frames = mergeWithNext(frames, selected.id)
        val merged = frames.first { it.id == selected.id }
        if (count < merged.wordCount) frames = try { splitFrameAtWord(frames, selected.id, count) }
        catch (error: IllegalArgumentException) { message=error.message ?: "لا يمكن تقسيم هذا التوقيت."; return }
        updateProject(p.copy(frames = frames)); selectFrame(frames.indexOfFirst { it.id == selected.id })
    }
    fun mergeSelectedFrame() {
        val p = editor ?: return
        val frame = p.frames.getOrNull(previewIndex) ?: return
        updateProject(p.copy(frames = mergeWithNext(p.frames, frame.id)))
    }
    fun loadExactTiming() {
        if (televisionActive) { television?.retry(); return }
        if (timingJob?.isActive==true) return
        timingJob = viewModelScope.launch {
            try { prepareExactTiming() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { timingError = error.message ?: "تعذّر تحميل توقيت الكلمات. تحقق من الاتصال وأعد المحاولة." }
            finally { timingLoading = false }
        }
    }
    private suspend fun prepareExactTiming() {
        val original=editor ?: return;val repo=repository ?: return
        if(original.sourceMode!=ProjectSourceMode.QURAN_COM)error("مصدر التوقيت اليدوي مستقل عن Quran.com.")
        stopPlayback();timingLoading=true;audioPreparing=true;timingError=null
        val provider=QuranPageAudioRepository(getApplication())
        val specs=provider.pages(original,repo);audioTotalPages=specs.size;audioPreparedPages=0
        val words=mutableListOf<TimedWord>();val pages=mutableListOf<SourceAudioPage>();val measured=mutableListOf<SourceSilenceGap>()
        var cursor=0L;var allMeasured=true;var mixed=false;var usesQua=false
        val initialSeed=original.sourceLayoutFrames.ifEmpty { original.frames }
        try {
            for(spec in specs) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val before=editor ?: return
                if(!sameHistorySource(before,original))return
                val ready=provider.loadPage(before,repo,spec,AudioPageOwnership.Project)
                val timing=ready.timing;val wordBase=words.size
                words+=timing.words.map { it.copy(startMs=it.startMs+cursor,endMs=it.endMs+cursor) }
                pages+=timing.sourcePages.single().copy(startMs = cursor)
                measured+=timing.measuredSilenceGaps.map { it.copy(beforeWordIndex=it.beforeWordIndex+wordBase,startMs=it.startMs+cursor,endMs=it.endMs+cursor) }
                allMeasured=allMeasured&&timing.measuredSilenceAnalyzed
                mixed=mixed || timing.source=="quran-mixed-api" || (spec.startAyah..spec.endAyah).any { it !in ready.wordTimedAyahs }
                usesQua = usesQua || timing.usesQuaTiming
                cursor+=timing.durationMs
                val latest=editor ?: return
                if(!sameHistorySource(latest,original))return
                val sourceProject=latest.copy(sourceAudioPages=pages.toList(),sourceAudioComplete=pages.size==specs.size,
                    sourceAudioManifestKey=pages.first().key,timingAudioUri=pages.first().uri,timingOffsetMs=0,
                    timingSource=if(mixed)"quran-mixed-api" else "quran-api",usesQuaTiming=usesQua,reciterDisplayName=readerLabel(latest),
                    measuredSilenceGaps=measured.map {it.copy(startMs=it.startMs+latest.leadInMs,endMs=it.endMs+latest.leadInMs)},measuredSilenceAnalyzed=allMeasured)
                val seedChanged=latest.verseStyles!=original.verseStyles || latest.defaultVerseStyle()!=original.defaultVerseStyle()
                val referenced=readyReferenceGroups(latest.sourceLayoutFrames.ifEmpty {if(seedChanged)latest.frames else initialSeed},words.toList(),sourceProject)
                val rebound=if(referenced.isEmpty())framesForProject(sourceProject,words.toList())
                    else retimeFramesForProject(sourceProject,referenced,words.toList())
                val actual=sourceProject.copy(frames=shiftFrames(rebound,latest.leadInMs))
                val ayahs=words.map {it.ayahNumber}.filter {it>0}.distinct()
                val displayScope=actual.copy(startAyah=ayahs.min(),endAyah=ayahs.max())
                val annotations=annotationLoader(getApplication(),displayScope,repo)
                val current=editor ?: return
                if(!sameHistorySource(current,original))return
                // Real source preparation is not an undoable styling edit.
                val dataSource=current.copy(sourceAudioPages=actual.sourceAudioPages,sourceAudioComplete=actual.sourceAudioComplete,
                    sourceAudioManifestKey=actual.sourceAudioManifestKey,timingAudioUri=actual.timingAudioUri,timingOffsetMs=0,timingSource=actual.timingSource,
                    reciterDisplayName=readerLabel(current),usesQuaTiming=actual.usesQuaTiming,
                    measuredSilenceGaps=measured.map {it.copy(startMs=it.startMs+current.leadInMs,endMs=it.endMs+current.leadInMs)},
                    measuredSilenceAnalyzed=allMeasured,verseAnnotations=if(annotationSourcesMatch(actual,current))current.verseAnnotations+annotations else current.verseAnnotations)
                // Loading fonts/translations may suspend while the user changes grouping.
                val currentSeedChanged=current.verseStyles!=original.verseStyles || current.defaultVerseStyle()!=original.defaultVerseStyle()
                val currentReferences=readyReferenceGroups(current.sourceLayoutFrames.ifEmpty {if(currentSeedChanged)current.frames else initialSeed},words.toList(),dataSource)
                val currentFrames=if(currentReferences.isEmpty())framesForProject(dataSource,words.toList())
                    else retimeFramesForProject(dataSource,currentReferences,words.toList())
                val data=dataSource.copy(frames=shiftFrames(currentFrames,current.leadInMs))
                updateProject(data,recordHistory=false)
                if(!annotationSourcesMatch(actual,current))reloadProjectAnnotations()
                audioPreparedPages=pages.size;timingLoading=false
            }
        } finally { audioPreparing=false;timingLoading=false }
    }
    private fun readyReferenceGroups(seed:List<StudioFrame>,words:List<TimedWord>,project:StudioProject):List<StudioFrame> {
        val original=seed.flatMap {it.words}
        fun key(w:TimedWord)=Triple(w.surahId,w.ayahNumber,w.wordIndex)
        val count=minOf(original.size,words.size)
        if(count==0 || original.take(count).map(::key)!=words.take(count).map(::key))return emptyList()
        var remaining=count
        val groups=seed.mapNotNull { frame ->
            if(remaining<=0)null else frame.words.take(remaining).also {remaining-=it.size}.let {frame.copy(words=it)}
        }
        if(count==words.size)return groups
        val metadata=project.copy(frames=listOf(StudioFrame(words=words,startMs=words.first().startMs,endMs=words.maxOf {it.endMs})))
        return groups+framesForProject(metadata,words.drop(count))
    }
    private fun remainingReferenceGroups(seed:List<StudioFrame>,count:Int):List<StudioFrame> {
        var skip=count
        return seed.mapNotNull { f ->
            if(skip>=f.words.size) {skip-=f.words.size;null}
            else f.words.drop(skip).also {skip=0}.let {f.copy(id=java.util.UUID.randomUUID().toString(),words=it)}
        }
    }
    fun deleteProject(id: String) {
        pendingProjectSnapshots.remove(id)
        preferences.deleteProject(id)
        publishSavedProjects(preferences.projects())
    }
    fun stopAudio() { playback.pause(); previewPlaying = false }
    fun stopPlayback() {
        if (televisionActive) television?.setPlaying(false) else playback.pause()
        previewPlaying = false
    }
    fun playPlayback() {
        if (televisionActive) { television?.setPlaying(true); return }
        if (editor?.includeRecitation == true && editor?.timingAudioUri == null) { loadExactTiming(); return }
        playback.setProject(editor)
        playback.play()
    }
    fun export(destination: Uri? = null) {
        val project = editor ?: return
        val repo = repository ?: return
        if(televisionActive) {message="التلفاز يستخدم نافذة صفحات مؤقتة؛ أنشئ مشروع استوديو للنطاق الذي تريد تصديره.";return}
        if(project.includeRecitation && !project.sourceAudioComplete) {message="انتظر اكتمال تجهيز صفحات المشروع قبل التصدير.";return}
        if(project.backgroundNeedsRelink || project.mediaLayers.any { it.needsRelink }) {message="أعد ربط الوسائط المحلية قبل التصدير.";return}
        if (exportJob?.isActive == true) return
        stopPlayback(); exportError = null; exportedUri = null; exportProgress = 0
        saveCurrent()
        exportJob = viewModelScope.launch {
            try {
                if (project.includeRecitation && project.audioUri == null && project.timingAudioUri == null) prepareExactTiming()
                translationJob?.join(); prepareTranslation()
                val current = editor ?: return@launch
                val verses = repo.verses(current.surahId).filter { it.number in current.startAyah..current.endAyah }
                exportedUri = VideoExporter(getApplication()).export(current, repo.surahs.first { it.id == current.surahId }.name, verses, destination) { exportProgress = it }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { exportError = error.message ?: "تعذّر تصدير الفيديو. حاول مجددًا." }
            finally { exportProgress = null; timingLoading = false }
        }
    }
    fun cancelExport() { exportJob?.cancel() }
    override fun onCleared() {
        TelevisionPlaybackService.detach(getApplication(), playback)
        television?.stop()
        listening.pageTelevisionOwnsAudio = false
        playback.release()
        connectivity.unregisterNetworkCallback(networkCallback)
    }
    companion object { private val cleanedOldAudio = java.util.concurrent.atomic.AtomicBoolean(false) }
}
