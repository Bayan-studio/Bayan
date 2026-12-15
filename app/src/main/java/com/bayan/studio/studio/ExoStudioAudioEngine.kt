package com.bayan.studio.studio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import android.net.Uri
import com.bayan.studio.data.SourceAudioPage

@OptIn(UnstableApi::class)
internal class ExoStudioAudioEngine(context:Context):StudioAudioEngine {
    private val context=context.applicationContext
    private var player:ExoPlayer?=null
    private var pages:List<SourceAudioPage> = emptyList()
    override val positionMs:Long get()=(sourcePage?.startMs ?: 0L)+(player?.currentPosition ?: 0L)
    override val buffering:Boolean get()=player?.playbackState==Player.STATE_BUFFERING
    override val ended:Boolean get()=player?.playbackState==Player.STATE_ENDED
    override var onChanged:(()->Unit)?=null
    override var onError:((String)->Unit)?=null
    override var onInterrupted:(()->Unit)?=null
    override val sourcePage:SourceAudioPage? get()=pages.getOrNull(player?.currentMediaItemIndex ?: -1)

    /** Index/default screens need no player. First prepare runs on the playback owner's thread. */
    private fun preparedPlayer():ExoPlayer {
        player?.let { return it }
        val created=ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),true)
            setHandleAudioBecomingNoisy(true)
        }
        created.addListener(object:Player.Listener {
            override fun onEvents(player:Player,events:Player.Events) { onChanged?.invoke() }
            override fun onPlayerError(error:PlaybackException) { onError?.invoke("تعذّر تشغيل التلاوة. أعد تجهيز صوت القارئ وتوقيته.") }
            override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int) {
                if(!playWhenReady && (reason==Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                    reason==Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))onInterrupted?.invoke()
            }
        })
        player=created
        return created
    }

    override fun prepare(clip:StudioAudioClip) {
        val player=preparedPlayer()
        pages=clip.pages
        if(pages.isNotEmpty())player.setMediaItems(pages.map(::pageItem))
        else player.setMediaItem(MediaItem.Builder().setUri(clip.uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build()).build())
        player.prepare()
    }
    override fun play() { player?.play() }
    override fun pause() { player?.pause() }
    override fun seek(positionMs:Long) {
        val current=player ?: return
        if(pages.isEmpty())current.seekTo(positionMs) else {
            val index=pages.indexOfLast { positionMs>=it.startMs }.coerceAtLeast(0)
            val page=pages[index]
            current.seekTo(index,(positionMs-page.startMs).coerceIn(0,page.durationMs))
        }
    }
    override fun clear() { pages=emptyList();player?.let { it.stop();it.clearMediaItems() } }
    override fun release() { player?.release();player=null;pages=emptyList() }

    override fun queuePage(page:SourceAudioPage):Boolean {
        val current=player ?: return false
        if(pages.isEmpty())return false
        if(pages.any { samePage(it,page) })return true
        require(page.startMs>=pages.last().startMs+pages.last().durationMs)
        val wasEnded=current.playbackState==Player.STATE_ENDED
        val index=pages.size
        pages=pages+page
        current.addMediaItem(pageItem(page))
        if(wasEnded)current.seekTo(index,0)
        return true
    }
    override fun activateQueuedPage(page:SourceAudioPage):Boolean {
        val current=player ?: return false
        val index=pages.indexOfFirst { samePage(it,page) }
        if(index<0)return false
        if(current.currentMediaItemIndex!=index)current.seekTo(index,0)
        return true
    }
    override fun hasSuccessor(page:SourceAudioPage?):Boolean {
        if(page==null)return false
        val index=pages.indexOfFirst { samePage(it,page) }
        return index>=0 && index<pages.lastIndex
    }
    override fun updatePages(next:List<SourceAudioPage>):Boolean {
        val current=player ?: return false
        if(pages==next)return true
        if(next.isEmpty() || pages.isEmpty())return false
        val remove=pages.indexOfFirst { samePage(it,next.first()) }
        if(remove<0)return false
        val retained=pages.drop(remove)
        if(next.size<retained.size || next.take(retained.size)!=retained)return false
        if(remove>0) { pages=retained;current.removeMediaItems(0,remove) }
        val append=next.drop(pages.size)
        val wasEnded=current.playbackState==Player.STATE_ENDED
        val firstNew=pages.size
        pages=next
        if(append.isNotEmpty())current.addMediaItems(append.map(::pageItem))
        if(wasEnded && append.isNotEmpty())current.seekTo(firstNew,0)
        return true
    }
    private fun samePage(a:SourceAudioPage,b:SourceAudioPage)=a.key==b.key && a.startMs==b.startMs && a.uri==b.uri && a.durationMs==b.durationMs
    private fun pageItem(page:SourceAudioPage):MediaItem {
        require(Uri.parse(page.uri).scheme in setOf("file","content")) { "التشغيل يحتاج صفحة محلية مكتملة؛ البث الشبكي المباشر غير متاح." }
        return MediaItem.Builder().setMediaId("${page.key}@${page.startMs}").setUri(page.uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setEndPositionMs(page.durationMs).build()).build()
    }
}
