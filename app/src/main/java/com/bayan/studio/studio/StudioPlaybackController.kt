package com.bayan.studio.studio

import android.content.Context
import android.os.SystemClock
import com.bayan.studio.data.StudioProject
import com.bayan.studio.data.SourceAudioPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class StudioPlaybackState(
    val positionMs:Long = 0,
    val durationMs:Long = 0,
    val playing:Boolean = false,
    val buffering:Boolean = false,
    val error:String? = null,
    val ended:Boolean = false,
    val sourcePageKey:String? = null,
    val sourcePageStartMs:Long? = null,
)

/** The source clip excludes project padding and retains the publisher's original audio offset. */
internal data class StudioAudioClip(val uri:String,val startMs:Long,val endMs:Long,val pages:List<SourceAudioPage> = emptyList())

internal data class PlaybackWindow(val leadMs:Long,val sourceDurationMs:Long,val tailMs:Long) {
    val audioEndMs:Long get()=leadMs+sourceDurationMs
    val durationMs:Long get()=audioEndMs+tailMs
    fun audioPosition(timelineMs:Long):Long=(timelineMs-leadMs).coerceIn(0,sourceDurationMs)
    fun timelinePosition(audioMs:Long):Long=leadMs+audioMs.coerceIn(0,sourceDurationMs)
    fun inAudio(timelineMs:Long):Boolean=timelineMs>=leadMs && timelineMs<audioEndMs
}

internal interface StudioAudioEngine {
    val positionMs:Long
    val buffering:Boolean
    val ended:Boolean
    var onChanged:(()->Unit)?
    var onError:((String)->Unit)?
    var onInterrupted:(()->Unit)?
    fun prepare(clip:StudioAudioClip)
    fun play()
    fun pause()
    fun seek(positionMs:Long)
    fun clear()
    fun release()
    val sourcePage:SourceAudioPage? get()=null
    fun queuePage(page:SourceAudioPage):Boolean=false
    fun activateQueuedPage(page:SourceAudioPage):Boolean=false
    fun updatePages(pages:List<SourceAudioPage>):Boolean=false
    fun hasSuccessor(page:SourceAudioPage?):Boolean=false
}

/** One lifecycle-owned narration player. Views and frame changes never own or re-seek its decoder.
 * Invoke commands on the owning (normally main) thread and release from the ViewModel lifecycle. */
class StudioPlaybackController internal constructor(
    private val scope:CoroutineScope,
    private val audio:StudioAudioEngine,
    private val elapsedRealtime:()->Long,
) {
    constructor(context:Context,scope:CoroutineScope):this(scope,ExoStudioAudioEngine(context),SystemClock::elapsedRealtime)

    private val mutableState=MutableStateFlow(StudioPlaybackState())
    val state:StateFlow<StudioPlaybackState> = mutableState.asStateFlow()
    private var projectId:String?=null
    private var window=PlaybackWindow(0,0,0)
    private var clip:StudioAudioClip?=null
    private var needsNarration=false
    private var sourceComplete=true
    private var ticker:Job?=null
    private var audioRunning=false
    private var silentAnchorMs=0L
    private var silentAnchorRealtime=0L
    private var released=false
    private var updating=false

    init {
        audio.onChanged={ poll() }
        audio.onError={ error -> fail(error) }
        audio.onInterrupted={ pause() }
    }

    /** Equal source windows are an intentional no-op, including annotation/overlay updates. */
    fun setProject(project:StudioProject?,positionMs:Long?=null,keepPlaying:Boolean=false) {
        if(released)return
        if(project==null) {
            ticker?.cancel();ticker=null;audioRunning=false;projectId=null;clip=null
            window=PlaybackWindow(0,0,0);needsNarration=false
            audio.clear();mutableState.value=StudioPlaybackState();return
        }
        val end=project.sourceAudioPages.maxOfOrNull { it.startMs+it.durationMs }?.plus(project.leadInMs)
            ?: (project.frames.maxOfOrNull { it.endMs } ?: project.leadInMs)
        val nextWindow=PlaybackWindow(project.leadInMs,(end-project.leadInMs).coerceAtLeast(0),project.tailOutMs)
        val pages=project.sourceAudioPages
        val nextClip=(pages.firstOrNull()?.uri ?: project.timingAudioUri)?.takeIf { project.includeRecitation && nextWindow.sourceDurationMs>0 }
            ?.let { StudioAudioClip(it,if(pages.isEmpty())project.timingOffsetMs else 0,
                if(pages.isEmpty())project.timingOffsetMs+nextWindow.sourceDurationMs else pages.last().startMs+pages.last().durationMs,pages) }
        val desired=keepPlaying || state.value.playing
        val nativePage=audio.sourcePage
        val manifest=project.sourceAudioManifestKey
        val requested=positionMs?.minus(project.leadInMs)
        val queuedTarget=if(requested!=null)pages.firstOrNull { it.key==manifest && requested in it.startMs..(it.startMs+it.durationMs) }
            else pages.firstOrNull { it.key==manifest && it.startMs==nativePage?.startMs } ?: pages.lastOrNull { it.key==manifest }
        if(nextClip!=null && nextClip.pages.isNotEmpty() && projectId!=project.id &&
            queuedTarget!=null && audio.activateQueuedPage(queuedTarget)) {
            audio.updatePages(nextClip.pages)
            projectId=project.id;window=nextWindow;clip=nextClip;sourceComplete=project.sourceAudioComplete;needsNarration=project.includeRecitation
            val current=audio.sourcePage
            mutableState.value=state.value.copy(positionMs=nextWindow.leadMs+audio.positionMs,durationMs=nextWindow.durationMs,
                playing=desired,buffering=audio.buffering,ended=false,error=null,sourcePageKey=current?.key,sourcePageStartMs=current?.startMs)
            audioRunning=desired
            if(desired)audio.play() else audio.pause()
            if(desired)ensureTicker()
            return
        }
        val sameProject=projectId==project.id
        if(sameProject && nextClip!=null && nextClip.pages.isNotEmpty() && clip?.pages?.isNotEmpty()==true &&
            nextWindow.leadMs==window.leadMs && audio.updatePages(nextClip.pages)) {
            clip=nextClip;window=nextWindow;sourceComplete=project.sourceAudioComplete
            mutableState.value=state.value.copy(durationMs=nextWindow.durationMs,ended=false)
            poll();return
        }
        val sameSource=clip==nextClip && needsNarration==project.includeRecitation
        if(sameProject && sameSource && window==nextWindow) {
            sourceComplete=project.sourceAudioComplete
            if(positionMs!=null && positionMs!=state.value.positionMs)seek(positionMs,keepPlaying || state.value.playing)
            return
        }
        poll()
        val before=state.value
        val preservePlayback=sameProject && sameSource && before.playing
        val previousWindow=window
        ticker?.cancel();ticker=null
        audioRunning=false
        mutableState.value=before.copy(playing=false,buffering=false)
        audio.pause()
        projectId=project.id;window=nextWindow;needsNarration=project.includeRecitation;sourceComplete=project.sourceAudioComplete
        clip=nextClip
        val target=positionMs ?: if(sameProject) {
            if(previousWindow.inAudio(before.positionMs))before.positionMs+nextWindow.leadMs-previousWindow.leadMs else before.positionMs
        } else (pages.firstOrNull()?.startMs ?: 0L)+nextWindow.leadMs
        mutableState.value=StudioPlaybackState(target.coerceIn(0,nextWindow.durationMs),nextWindow.durationMs)
        if(!sameSource) {
            if(nextClip!=null)audio.prepare(nextClip) else audio.clear()
        }
        positionAudio()
        if(keepPlaying || preservePlayback)play()
    }

    fun play() {
        if(released || projectId==null || state.value.playing)return
        if(window.durationMs<=0) { fail("المعاينة تحتاج إطارات بتوقيت صالح.");return }
        if(needsNarration && clip==null) { fail("جهّز تلاوة القارئ وتوقيتها قبل التشغيل.");return }
        if(state.value.error!=null)clip?.let { audio.prepare(it) }
        var target=state.value.positionMs
        if(target>=window.durationMs)target=0
        mutableState.value=state.value.copy(positionMs=target,playing=true,error=null,ended=false)
        positionAudio()
        if(!state.value.playing)return
        startClockAt(target)
        if(!state.value.playing)return
        poll()
        ticker?.cancel()
        ticker=scope.launch { while(state.value.playing && !released) { delay(40);poll() } }
    }

    fun pause() {
        if(released)return
        poll()
        ticker?.cancel();ticker=null;audioRunning=false
        mutableState.value=state.value.copy(playing=false,buffering=false)
        audio.pause()
    }

    fun toggle() { if(state.value.playing)pause() else play() }

    /** A user seek is the only regular operation that seeks the narration decoder. */
    fun seek(positionMs:Long,resume:Boolean=false) {
        if(released || projectId==null)return
        ticker?.cancel();ticker=null;audioRunning=false
        val target=positionMs.coerceIn(0,window.durationMs)
        mutableState.value=state.value.copy(positionMs=target,playing=false,buffering=false,error=null,ended=false)
        audio.pause()
        positionAudio()
        if(resume)play()
    }

    fun stop() { pause();seek(0) }

    /** Only fully downloaded local pages may enter the decoder queue. */
    fun queueNextPage(page:SourceAudioPage):Boolean {
        if(released)return false
        val queued=audio.queuePage(page)
        if(queued)poll()
        return queued
    }

    fun release() {
        if(released)return
        released=true;ticker?.cancel();ticker=null
        audio.onChanged=null;audio.onError=null;audio.onInterrupted=null
        audio.release()
        mutableState.value=state.value.copy(playing=false,buffering=false)
    }

    private fun positionAudio() {
        if(clip==null)return
        val target=window.audioPosition(state.value.positionMs)
        if(audio.positionMs!=target)audio.seek(target)
    }
    private fun ensureTicker() {
        if(ticker?.isActive==true)return
        ticker=scope.launch { while(state.value.playing && !released) { delay(40);poll() } }
    }

    private fun startClockAt(position:Long) {
        silentAnchorMs=position;silentAnchorRealtime=elapsedRealtime()
        if(clip!=null && window.inAudio(position)) { audioRunning=true;audio.play() }
    }

    private fun fail(message:String) {
        ticker?.cancel();ticker=null;audioRunning=false
        mutableState.value=state.value.copy(playing=false,buffering=false,error=message,ended=false)
        audio.pause()
    }

    private fun poll() {
        if(released || updating || projectId==null)return
        updating=true
        try {
            val before=state.value
            val page=audio.sourcePage
            val published=before.copy(sourcePageKey=page?.key,sourcePageStartMs=page?.startMs)
            if(!before.playing) {
                mutableState.value=published.copy(buffering=clip!=null && audio.buffering)
                return
            }
            if(page!=null && clip?.pages?.isNotEmpty()==true && clip!!.pages.none { it.key==page.key && it.startMs==page.startMs }) {
                mutableState.value=published.copy(positionMs=window.audioEndMs,buffering=audio.buffering)
                return
            }
            if(page!=null && page.startMs>=window.sourceDurationMs &&
                clip?.pages?.any { it.key==page.key && it.startMs==page.startMs }==true) {
                mutableState.value=published.copy(positionMs=window.audioEndMs,buffering=audio.buffering)
                return
            }
            if(!sourceComplete && before.positionMs>=window.audioEndMs) {
                mutableState.value=published.copy(buffering=!audio.hasSuccessor(page) && (clip==null || audio.ended))
                return
            }
            var position=before.positionMs
            if(clip!=null && window.inAudio(position)) {
                if(!audioRunning) {
                    val target=window.audioPosition(position)
                    if(audio.positionMs!=target)audio.seek(target)
                    audioRunning=true;audio.play()
                }
                if(audio.ended) {
                    if(audio.positionMs+250<window.sourceDurationMs) {
                        fail("انتهى ملف التلاوة قبل توقيت الآيات المحدد. أعد تجهيز صوت القارئ.")
                        return
                    }
                    position=window.audioEndMs
                } else position=window.timelinePosition(audio.positionMs)
                if(position>=window.audioEndMs) {
                    if(audio.hasSuccessor(page)) {
                        mutableState.value=published.copy(positionMs=window.audioEndMs,buffering=false)
                        return
                    }
                    if(!sourceComplete) {
                        // Leave playWhenReady set while the next local page is being prepared.
                        // Media3 can then advance when the page is appended, even if this item has ended.
                        mutableState.value=published.copy(positionMs=window.audioEndMs,buffering=true)
                        return
                    }
                    audioRunning=false;audio.pause()
                    silentAnchorMs=window.audioEndMs;silentAnchorRealtime=elapsedRealtime()
                }
            } else {
                position=(silentAnchorMs+(elapsedRealtime()-silentAnchorRealtime).coerceAtLeast(0)).coerceAtMost(window.durationMs)
                if(clip!=null && before.positionMs<window.leadMs && position>=window.leadMs) {
                    position=window.leadMs
                    if(audio.positionMs!=0L)audio.seek(0)
                    audioRunning=true;audio.play()
                }
            }
            if(!state.value.playing)return
            if(position>=window.durationMs) {
                audioRunning=false;audio.pause()
                mutableState.value=published.copy(positionMs=window.durationMs,playing=false,buffering=false,ended=true)
            } else mutableState.value=published.copy(positionMs=position,buffering=clip!=null && window.inAudio(position) && audio.buffering)
        } finally { updating=false }
    }
}
