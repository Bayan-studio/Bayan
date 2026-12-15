package com.bayan.studio.studio

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import com.bayan.studio.BayanApplication
import com.bayan.studio.MainActivity
import com.bayan.studio.R
import com.bayan.studio.ui.listening.ListeningPhase
import com.bayan.studio.ui.listening.ListeningPlayback
import com.bayan.studio.ui.listening.ayahLabel
import com.bayan.studio.ui.listening.surahTitle
import com.bayan.studio.ui.listening.reciterPortrait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Publishes the same queue and controls that the activity uses on Android's media surfaces. */
internal class ListeningPlaybackService : Service() {
    private val model get() = (application as BayanApplication).listening
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val portrait by lazy { MediaReciterPortrait(application as BayanApplication, scope) }
    private lateinit var session: MediaSession
    private lateinit var preparationLock: PowerManager.WakeLock
    private lateinit var openPlayer: PendingIntent
    private var pausedTimeout: Job? = null
    private var closing = false
    private var published: ListeningPlayback? = null
    private var publishedArt: Bitmap? = null
    private var clockPublishedAt = 0L

    override fun onCreate() {
        super.onCreate()
        createAudioChannel(CHANNEL, "مشغّل التلاوات")
        preparationLock = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "$packageName:listening-preparation",
        ).apply { setReferenceCounted(false) }
        openPlayer = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).setAction(OPEN_PLAYER)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PENDING_FLAGS)
        session = MediaSession(this, "BayanListening").apply {
            setSessionActivity(openPlayer)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = model.resumePlayback()
                override fun onPause() = model.pausePlayback()
                override fun onStop() = model.stopPlayback()
                override fun onSkipToPrevious() = model.previous()
                override fun onSkipToNext() = model.next()
                override fun onSeekTo(pos: Long) = model.seek(pos)
                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action == STOP) model.stopPlayback()
                }
            })
        }
        promote()
        scope.launch {
            snapshotFlow { Triple(model.playback, portrait.bitmap, model.usesMediaService) }.collect { (state, _, enabled) ->
                if (!enabled || state.track == null || state.phase == ListeningPhase.ENDED || state.phase == ListeningPhase.ERROR) {
                    finish()
                } else if (!closing) {
                    portrait.select(state.track.reciterPortrait())
                    publish(state, portrait.bitmap)
                    val preparing = state.phase == ListeningPhase.LOADING && state.willPlay
                    if (preparing && !preparationLock.isHeld) preparationLock.acquire(45_000L)
                    if (!preparing && preparationLock.isHeld) preparationLock.release()
                    updatePauseTimeout(state.showsPause || state.willPlay)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (closing && model.playback.track != null && model.playback.willPlay) promote()
        when (intent?.action) {
            PLAY -> model.resumePlayback()
            PAUSE -> model.pausePlayback()
            PREVIOUS -> model.previous()
            NEXT -> model.next()
            STOP -> model.stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun promote() {
        closing = false
        startingOrRunning = true
        published = null
        portrait.select(model.playback.track?.reciterPortrait())
        session.isActive = true
        startAudioForeground(NOTIFICATION_ID, notification(model.playback, portrait.bitmap))
    }

    private fun updatePauseTimeout(playing: Boolean) {
        if (playing) {
            pausedTimeout?.cancel()
            pausedTimeout = null
        } else if (pausedTimeout == null) {
            pausedTimeout = scope.launch {
                delay(5 * 60 * 1_000L)
                finish()
            }
        }
    }

    // Notifications attached to an active media session are exempt from the Android 13 permission.
    @SuppressLint("NotificationPermission")
    private fun publish(state: ListeningPlayback, art: Bitmap?) {
        val track = state.track ?: return
        val last = published
        val changed = state.copy(positionMs = 0) != last?.copy(positionMs = 0) || art !== publishedArt
        val now = SystemClock.elapsedRealtime()
        if (!changed && state.phase == ListeningPhase.PLAYING && now - clockPublishedAt < 1_000) return
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (state.hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (state.hasPrevious || state.canSeek) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.canSeek) actions = actions or PlaybackState.ACTION_SEEK_TO

        val platformState = when (state.phase) {
            ListeningPhase.LOADING -> if (state.willPlay) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PAUSED
            ListeningPhase.PLAYING -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        if (last?.track != track || last?.durationMs != state.durationMs || last?.canSeek != state.canSeek || art !== publishedArt) {
            session.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.surahTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, track.surahTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, listOfNotNull(track.ayahLabel, track.readerName).joinToString(" · "))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.readerName)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track.sourceName)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (state.canSeek) state.durationMs else -1)
                .build())
        }
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(platformState, if (state.canSeek) state.positionMs else PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (state.phase == ListeningPhase.PLAYING) 1f else 0f, now)
            .addCustomAction(STOP, "إيقاف التلاوة", android.R.drawable.ic_menu_close_clear_cancel)
            .build())
        if (changed) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state, art))
        clockPublishedAt = now
        published = state
        publishedArt = art
    }

    private fun notification(state: ListeningPlayback, art: Bitmap?): Notification {
        val track = state.track
        val builder = audioNotification(CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setLargeIcon(art)
            .setContentTitle(track?.surahTitle ?: "مشغّل التلاوات")
            .setContentText(if (state.phase == ListeningPhase.LOADING) "تجهيز التلاوة…"
                else listOfNotNull(track?.ayahLabel, track?.readerName).joinToString(" · "))
            .setContentIntent(openPlayer)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(state.showsPause)
        val controls = buildList {
            if (state.hasPrevious || state.canSeek) add(control(PREVIOUS, android.R.drawable.ic_media_previous, "التلاوة السابقة"))
            add(if (state.showsPause) control(PAUSE, android.R.drawable.ic_media_pause, "إيقاف مؤقت")
                else control(PLAY, android.R.drawable.ic_media_play, "متابعة التلاوة"))
            if (state.hasNext) add(control(NEXT, android.R.drawable.ic_media_next, "التلاوة التالية"))
        }
        controls.forEach(builder::addAction)
        return builder.addAction(control(STOP, android.R.drawable.ic_menu_close_clear_cancel, "إيقاف التلاوة"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(*controls.indices.toList().toIntArray()))
            .build()
    }

    private fun control(action: String, icon: Int, label: String): Notification.Action =
        Notification.Action.Builder(icon, label, PendingIntent.getService(this, action.hashCode(),
            Intent(this, ListeningPlaybackService::class.java).setAction(action), PENDING_FLAGS)).build()

    private fun finish() {
        if (closing) return
        closing = true
        startingOrRunning = false
        pausedTimeout?.cancel()
        pausedTimeout = null
        if (preparationLock.isHeld) preparationLock.release()
        session.isActive = false
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        model.taskRemoved()
        finish()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (!closing) {
            startingOrRunning = false
            model.pausePlayback()
        }
        scope.cancel()
        if (preparationLock.isHeld) preparationLock.release()
        session.release()
        super.onDestroy()
    }

    companion object {
        const val OPEN_PLAYER = "com.bayan.studio.listening.OPEN"
        private const val CHANNEL = "bayan.listening.audio"
        private const val NOTIFICATION_ID = 2102
        private const val PENDING_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        private const val PLAY = "com.bayan.studio.listening.PLAY"
        private const val PAUSE = "com.bayan.studio.listening.PAUSE"
        private const val PREVIOUS = "com.bayan.studio.listening.PREVIOUS"
        private const val NEXT = "com.bayan.studio.listening.NEXT"
        private const val STOP = "com.bayan.studio.listening.STOP"
        private var startingOrRunning = false

        fun start(context: Context): Boolean {
            if (startingOrRunning) return true
            return runCatching {
                ContextCompat.startForegroundService(context, Intent(context, ListeningPlaybackService::class.java))
                startingOrRunning = true
            }.isSuccess
        }
    }
}
