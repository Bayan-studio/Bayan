package com.bayan.studio.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaMetadataRetriever
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bayan.studio.data.StudioProject
import com.bayan.studio.studio.BackgroundGeometry
import com.bayan.studio.studio.SceneRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The same crop and Media3 effects used by the exporter, in physical source coordinates. */
@OptIn(UnstableApi::class)
@Composable
fun BackgroundPreview(project:StudioProject,time:Long,playing:Boolean,modifier:Modifier=Modifier, muteForPausedRecitation: Boolean = false) {
    val context=LocalContext.current
    var error by remember(project.backgroundImageUri,project.backgroundVideoUri){mutableStateOf<String?>(null)}
    Box(modifier.background(Color(project.background.toInt()))) {
        val uri=project.backgroundVideoUri
        if(uri!=null) {
            val b=project.backgroundSettings
            val geometry=b.copy(videoStartMs=0,videoEndMs=null,videoMuted=true,videoVolume=1f,videoLoop=true)
            val player=remember(uri){ExoPlayer.Builder(context).build().apply {
                repeatMode=if(b.videoLoop)Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                volume=if(b.videoMuted || muteForPausedRecitation)0f else b.videoVolume
                setVideoEffects(BackgroundGeometry.videoEffects(project.copy(exportResolution=project.previewResolution)))
            }}
            val lifecycle=LocalLifecycleOwner.current.lifecycle
            val foreground=previewVideoInForeground(player,lifecycle)
            // A new player is not seekable against the previous player's duration.
            var clipDuration by remember(player){mutableLongStateOf(0L)}
            var sourceDuration by remember(uri){mutableLongStateOf(0L)}
            val synchronization=remember(player){PreviewVideoSynchronization()}
            DisposableEffect(player){
                val listener=object:Player.Listener{override fun onPlayerError(e:androidx.media3.common.PlaybackException){error="تعذّر تشغيل فيديو الخلفية. تحقق من الملف والمجال المختار."}}
                player.addListener(listener)
                onDispose{player.removeListener(listener);player.release()}
            }
            LaunchedEffect(player,geometry,project.portrait,project.previewResolution) {
                // Media3 supports changing this pipeline after prepare; it must be initialized first.
                runCatching { player.setVideoEffects(BackgroundGeometry.videoEffects(project.copy(exportResolution=project.previewResolution))) }
                    .onFailure { error="تعذّر تحديث معالجة فيديو الخلفية على هذا الجهاز." }
            }
            LaunchedEffect(player,b.videoStartMs,b.videoEndMs) {
                clipDuration=0;player.pause()
                try {
                    val duration=sourceDuration.takeIf { it>0 } ?: withContext(Dispatchers.IO){val r=MediaMetadataRetriever();try{r.setDataSource(context,uri.toUri());r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?:0L}finally{r.release()}}.also { sourceDuration=it }
                    val end=b.videoEndMs?:duration
                    require(b.videoStartMs in 0 until end && end<=duration){"مجال الفيديو يتجاوز مدة الملف."}
                    player.setMediaItem(MediaItem.Builder().setUri(uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(b.videoStartMs).setEndPositionMs(end).build()).build())
                    player.prepare()
                    // Publish readiness after setMediaItem, which resets the old position.
                    synchronization.lastTimelineMs=null
                    clipDuration=end-b.videoStartMs
                    error=null
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(e:Exception){player.stop();error=e.message?:"تعذّر فتح فيديو الخلفية."}
            }
            LaunchedEffect(player,time,playing,clipDuration,b.videoLoop,b.videoMuted,b.videoVolume,foreground,muteForPausedRecitation) {
                // Consult the native state too: a previously queued effect cannot restart a stopped view.
                if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { player.pause(); return@LaunchedEffect }
                if(clipDuration>0) {
                    val hold=!b.videoLoop&&time>=clipDuration
                    val target=if(b.videoLoop)time%clipDuration else time.coerceAtMost(clipDuration-1)
                    val changedTime=synchronization.lastTimelineMs!=time
                    val changedTransport=synchronization.lastPlaying!=playing
                    val needsSeek=if(!playing) (changedTime || changedTransport) && player.currentPosition!=target
                        else player.playbackState==Player.STATE_READY && kotlin.math.abs(player.currentPosition-target)>250
                    if(needsSeek)player.seekTo(target)
                    val repeating=if(b.videoLoop)Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                    if(player.repeatMode!=repeating)player.repeatMode=repeating
                    val shouldPlay=playing&&!hold
                    if(player.playWhenReady!=shouldPlay)player.playWhenReady=shouldPlay
                    val volume=if(b.videoMuted||hold||muteForPausedRecitation)0f else b.videoVolume
                    if(player.volume!=volume)player.volume=volume
                    synchronization.lastTimelineMs=time;synchronization.lastPlaying=playing
                }
            }
            AndroidView(factory={PlayerView(it).apply{useController=false;resizeMode=AspectRatioFrameLayout.RESIZE_MODE_FIT;this.player=player}},update={it.player=player},modifier=Modifier.fillMaxSize())
        } else {
            var bitmap by remember(project.backgroundImageUri){mutableStateOf<Bitmap?>(null)}
            LaunchedEffect(project.backgroundImageUri) {
                val decoded=withContext(Dispatchers.IO){runCatching{SceneRenderer.loadBackground(context,project)}}
                decoded.onSuccess { bitmap=it }.onFailure{error=it.message}
            }
            DisposableEffect(bitmap){val owned=bitmap;onDispose{owned?.recycle()}}
            AndroidView(factory={BackgroundImageView(it)},update={it.bitmap=bitmap;it.settings=project.backgroundSettings;it.invalidate()},modifier=Modifier.fillMaxSize())
        }
        error?.let { Text(it,Modifier.align(Alignment.BottomCenter).background(Color(0xE64A2626)).padding(8.dp),color=Color.White,style=MaterialTheme.typography.labelSmall) }
    }
}

/** UI decoders stop immediately, independently of the optional foreground narration service. */
@Composable
internal fun previewVideoInForeground(player:Player,lifecycle:Lifecycle):Boolean {
    val state by lifecycle.currentStateAsState()
    DisposableEffect(player,lifecycle) {
        val observer=LifecycleEventObserver { _, _ ->
            if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))player.pause()
        }
        lifecycle.addObserver(observer)
        if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))player.pause()
        onDispose { lifecycle.removeObserver(observer) }
    }
    return state.isAtLeast(Lifecycle.State.STARTED)
}

private class PreviewVideoSynchronization {
    var lastTimelineMs:Long?=null
    var lastPlaying=false
}

private class BackgroundImageView(context:android.content.Context):View(context) {
    var bitmap:Bitmap?=null
    var settings=com.bayan.studio.data.BackgroundSettings()
    override fun onDraw(canvas:Canvas){bitmap?.takeUnless{it.isRecycled}?.let{BackgroundGeometry.drawImage(canvas,it,settings,width,height)}}
}
