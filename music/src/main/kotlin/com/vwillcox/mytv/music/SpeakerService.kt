package com.vwillcox.mytv.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import com.vwillcox.mytv.music.data.Now
import com.vwillcox.mytv.music.data.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps this TV a speaker while other apps are in front, and gives the remote's play, pause and skip buttons to the
 * music while it's the thing playing.
 */
class SpeakerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSession
    private lateinit var awake: PowerManager.WakeLock
    private val app get() = application as MusicApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.speaker_channel), NotificationManager.IMPORTANCE_LOW))
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "myTVMusic:speaker").apply { setReferenceCounted(false) }
        session = MediaSession(this, "myTV Music").apply {
            setCallback(object : MediaSession.Callback() {
                private fun own(command: String) = app.music.own.value?.player?.id?.let { app.music.command(it, command) } ?: Unit
                override fun onPlay() = own("play")
                override fun onPause() = own("pause")
                override fun onStop() = own("stop")
                override fun onSkipToNext() = own("next")
                override fun onSkipToPrevious() = own("previous")
            })
        }
        app.server.hold(TAG)
        app.speaker.start()
        scope.launch {
            combine(app.speaker.status, app.music.own) { status, now -> status.state to now }.collect { (state, now) -> show(state, now) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, ID, notification(null), if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        } catch (e: IllegalStateException) {
            // Android restarted it with nothing of the app's in front, which it doesn't allow. Opening the app will.
            Log.w(Server.LOG, "Speaker not started: $e")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun show(state: SpeakerState, now: Now?) {
        val playing = state == SpeakerState.PLAYING
        if (playing) awake.acquire(6 * 60 * 60 * 1000L) else if (awake.isHeld) awake.release()
        session.isActive = playing || now?.player?.state == "paused"
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, ((now?.elapsed() ?: 0.0) * 1000).toLong(), if (playing) 1f else 0f)
                .build(),
        )
        if (now != null) session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, now.album)
                .putString(MediaMetadata.METADATA_KEY_ART_URI, app.art(now, 512))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, (now.duration * 1000).toLong())
                .build(),
        )
        getSystemService(NotificationManager::class.java).notify(ID, notification(now.takeIf { playing }))
    }

    private fun notification(now: Now?): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_note)
        .setContentTitle(now?.title ?: getString(R.string.app_name))
        .setContentText(now?.artist ?: "Ready to play from Music Assistant")
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setOngoing(true)
        .apply { if (now != null) style = Notification.MediaStyle().setMediaSession(session.sessionToken) }
        .build()

    override fun onDestroy() {
        scope.cancel()
        app.speaker.stop()
        app.server.release(TAG)
        if (awake.isHeld) awake.release()
        session.release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "speaker"
        private const val CHANNEL = "speaker"
        private const val ID = 1

        /** Runs it or not, as the settings say. Call with the app in front, when Android lets it start. */
        fun apply(context: Context, on: Boolean) {
            val intent = Intent(context, SpeakerService::class.java)
            if (on) runCatching { context.startForegroundService(intent) }.onFailure { Log.w(Server.LOG, "Speaker: $it") } else context.stopService(intent)
        }
    }
}
