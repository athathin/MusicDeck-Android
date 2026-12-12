package com.athathin.musicdeck.playback

import android.content.Intent
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.athathin.musicdeck.MusicApp

/**
 * Keeps the music going when the app is closed: Android shows the player's notification (with the cover, play/pause, next,
 * previous) and it's on the lock screen and answers headphone buttons. Android Auto browses and plays through it too. The player itself is the app's one [Engine].
 */
class PlaybackService : MediaLibraryService() {
    override fun onCreate() {
        super.onCreate()
        MusicApp.ready(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = Engine.session

    /** Woken by the alarm (playback/Alarm): the session shows its notification as the music starts. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Alarm.ACTION) {
            addSession(Engine.session)
            Alarm.ring(this)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** Swiped away from recent apps while nothing plays: stop; while playing, keep playing. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = Engine.player
        if (!p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            Engine.save()
            stopSelf()
        }
    }

    override fun onDestroy() {
        Engine.save()
        super.onDestroy()
    }
}
