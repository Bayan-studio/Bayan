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
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.compose.runtime.snapshotFlow
import com.bayan.studio.BayanApplication
import com.bayan.studio.MainActivity
import com.bayan.studio.R
import com.bayan.studio.data.TelevisionSessionController
import com.bayan.studio.data.TelevisionSessionState
import com.bayan.studio.ui.listening.ReciterPortrait
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the existing local narration queue alive; never creates a second player or network stream.
 * The optional session ends on task removal, explicit stop, range completion or ViewModel release.
 * Android media controls always command the timeline controller, not its decoder directly. */
class TelevisionPlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val portrait by lazy { MediaReciterPortrait(application as BayanApplication, scope) }
    private var observation: Job? = null
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private var observed: Owner? = null
    private var lastNotification: List<Any?>? = null
    private var lastClockUpdate = 0L
    private var wakeLockRenewAt = 0L
    private var shutdownRequested = false

    override fun onCreate() {
        super.onCreate()
        running = this
        createAudioChannel(CHANNEL, "صوت تلفاز القرآن", "التحكم في تلاوة التلفاز عند إطفاء الشاشة أو مغادرة التطبيق")
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "$packageName:television-audio").apply { setReferenceCounted(false) }
        session = MediaSession(this, "BayanTelevision").apply {
            setSessionActivity(openAppIntent())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { owner?.television?.setPlaying(true) }
                override fun onPause() { owner?.television?.setPlaying(false) }
                override fun onStop() { owner?.onStop?.invoke() }
            })
            isActive = true
        }
        // Promote synchronously, including preparation, before accepting background audio focus.
        val current = owner
        startAudioForeground(NOTIFICATION, notification(current, current?.television?.state?.value,
            current?.playback?.state?.value ?: StudioPlaybackState(), null))
        if (current == null) finish() else observe(current)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = owner
        if (current == null) { finish(); return START_NOT_STICKY }
        shutdownRequested = false
        if (observed !== current) observe(current)
        when (intent?.action) {
            PLAY -> current.television.setPlaying(true)
            PAUSE -> current.television.setPlaying(false)
            STOP -> current.onStop()
        }
        return START_NOT_STICKY // Process death must never silently restart an ephemeral TV cycle.
    }

    // Every update uses MediaStyle with this active MediaSession; Android exempts
    // media-session notifications from POST_NOTIFICATIONS (API 33+).
    @SuppressLint("NotificationPermission")
    private fun observe(current: Owner) {
        observation?.cancel()
        observed = current
        lastNotification = null
        observation = scope.launch {
            combine(current.playback.state, current.television.state, snapshotFlow { portrait.bitmap }) { audio, tv, _ ->
                audio to tv
            }.collect { (audio, tv) ->
                if (owner !== current) return@collect
                if (!tv.active || tv.finished) { detach(this@TelevisionPlaybackService, current.playback); return@collect }
                // Wake only for actual playback or bounded current/successor preparation, never while idle.
                val working = audio.playing || tv.preparing || tv.prefetching
                val now = SystemClock.elapsedRealtime()
                if (working && (!wakeLock.isHeld || now >= wakeLockRenewAt)) {
                    wakeLock.acquire(10 * 60 * 1_000L)
                    wakeLockRenewAt = now + 5 * 60 * 1_000L
                }
                if (!working && wakeLock.isHeld) wakeLock.release()
                val description = current.description(tv)
                portrait.select(tv.configuration?.let { queue ->
                    val reader = queue.studioReciter
                    ReciterPortrait(reader?.sourceId ?: "quran.com", reader?.editionId ?: queue.reciterId.toString(), description.second)
                })
                val art = portrait.bitmap
                val stamp = listOf(description, art, audio.playing, audio.buffering, audio.error, tv.preparing, tv.error, audio.durationMs)
                if (stamp != lastNotification || now - lastClockUpdate >= 1_000) {
                    val state = when {
                        tv.error != null || audio.error != null -> PlaybackState.STATE_ERROR
                        tv.preparing || audio.buffering -> PlaybackState.STATE_BUFFERING
                        audio.playing -> PlaybackState.STATE_PLAYING
                        else -> PlaybackState.STATE_PAUSED
                    }
                    session.setPlaybackState(PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_STOP or if (audio.playing || tv.currentProject != null && !tv.preparing)
                            PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE else 0L)
                        .setState(state, audio.positionMs, if (audio.playing && !audio.buffering && !tv.preparing) 1f else 0f, now)
                        .setErrorMessage(tv.error ?: audio.error).build())
                    lastClockUpdate = now
                }
                if (stamp != lastNotification) {
                    session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, description.first)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, description.second)
                        .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, audio.durationMs).build())
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(current, tv, audio, art))
                    lastNotification = stamp
                }
            }
        }
    }

    private fun notification(current: Owner?, tv: TelevisionSessionState?, audio: StudioPlaybackState, art: Bitmap?): Notification {
        val description = if (current != null && tv != null) current.description(tv) else "تلفاز القرآن" to "تجهيز التلاوة…"
        val detail = tv?.error ?: audio.error ?: when {
            tv?.preparing == true -> tv.status ?: "تجهيز التلاوة…"
            audio.buffering -> "انتظار صفحة التلاوة…"
            audio.playing -> description.second.ifBlank { "التلاوة قيد التشغيل" }
            else -> "التلاوة متوقفة مؤقتًا"
        }
        val builder = audioNotification(CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setLargeIcon(art)
            .setContentTitle(description.first).setContentText(detail)
            .setContentIntent(openAppIntent()).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT).setOnlyAlertOnce(true).setShowWhen(false)
            .setOngoing(audio.playing || tv?.preparing == true)
        val canToggle = audio.playing || tv?.currentProject != null && !tv.preparing
        if (canToggle) builder.addAction(Notification.Action.Builder(
                if (audio.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (audio.playing) "إيقاف مؤقت" else "استئناف", command(if (audio.playing) PAUSE else PLAY)).build())
        return builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,
                "إيقاف التلفاز", command(STOP)).build())
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*if (canToggle) intArrayOf(0, 1) else intArrayOf(0)))
            .build()
    }

    private fun command(action: String): PendingIntent = PendingIntent.getService(this, action.hashCode(),
        Intent(this, TelevisionPlaybackService::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun finish() {
        shutdownRequested = true
        observation?.cancel(); observation = null
        if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
        androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) { owner?.onStop?.invoke(); finish() }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        if (running === this) {
            running = null
            // A system shutdown of the service must not leave unprotected background playback.
            // A deliberate old shutdown must not erase a quickly re-enabled session's new owner.
            if (!shutdownRequested && owner === observed) { owner?.playback?.pause(); owner = null }
        }
        scope.cancel()
        if (::wakeLock.isInitialized && wakeLock.isHeld) wakeLock.release()
        if (::session.isInitialized) session.release()
        super.onDestroy()
    }

    private data class Owner(val playback: StudioPlaybackController, val television: TelevisionSessionController,
        val description: (TelevisionSessionState) -> Pair<String, String>, val onStop: () -> Unit)

    companion object {
        private const val CHANNEL = "bayan.television.audio"
        private const val NOTIFICATION = 2101
        private const val PLAY = "com.bayan.studio.television.PLAY"
        private const val PAUSE = "com.bayan.studio.television.PAUSE"
        private const val STOP = "com.bayan.studio.television.STOP"
        private var owner: Owner? = null
        private var running: TelevisionPlaybackService? = null

        fun isAttached(playback: StudioPlaybackController): Boolean = owner?.playback === playback

        fun attach(context: Context, playback: StudioPlaybackController, television: TelevisionSessionController,
            description: (TelevisionSessionState) -> Pair<String, String>, onStop: () -> Unit): Boolean {
            if (owner?.playback === playback && owner?.television === television) return true
            owner = Owner(playback, television, description, onStop)
            return runCatching {
                ContextCompat.startForegroundService(context, Intent(context, TelevisionPlaybackService::class.java))
                true
            }.getOrElse { owner = null; false }
        }

        fun detach(context: Context, playback: StudioPlaybackController) {
            if (owner?.playback !== playback) return
            owner = null
            running?.finish() ?: context.stopService(Intent(context, TelevisionPlaybackService::class.java))
        }
    }
}
