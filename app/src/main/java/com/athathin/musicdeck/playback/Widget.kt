package com.athathin.musicdeck.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.R
import com.athathin.musicdeck.data.Library
import com.google.common.util.concurrent.MoreExecutors

/**
 * The home-screen widget: the song, play/pause, previous and next. Its buttons go through a MediaController to the playback
 * service (so the music keeps its notification and keeps playing with the app closed).
 */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action !in setOf(PLAY, NEXT, PREV)) return
        val pending = goAsync()
        MusicApp.ready(context)
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            try {
                when (action) {
                    PLAY -> if (c != null) {
                        if (c.isPlaying) c.pause()
                        else {
                            if (c.mediaItemCount == 0) Engine.toggle()   // nothing queued: all songs, like the app's play button
                            else { if (c.playbackState == androidx.media3.common.Player.STATE_IDLE || c.playbackState == androidx.media3.common.Player.STATE_ENDED) c.prepare(); c.play() }
                        }
                    }
                    NEXT -> c?.seekToNextMediaItem()
                    PREV -> Engine.previous()
                }
            } finally {
                // let the service take over the playing before letting go
                android.os.Handler(context.mainLooper).postDelayed({ c?.release(); pending.finish() }, 1500)
            }
        }, MoreExecutors.directExecutor())
    }

    companion object {
        private const val PLAY = "com.athathin.musicdeck.widget.PLAY"
        private const val NEXT = "com.athathin.musicdeck.widget.NEXT"
        private const val PREV = "com.athathin.musicdeck.widget.PREV"
        private var shown: String? = null

        private fun button(context: Context, action: String, code: Int) =
            PendingIntent.getBroadcast(context, code, Intent(context, Widget::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** Draws every MusicDeck widget again (only when what it shows changed). */
        fun update(context: Context, force: Boolean = true) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
            if (ids.isEmpty()) return
            val now = runCatching { Engine.now.value }.getOrNull()
            val song = now?.song
            val playing = now?.playing == true
            val key = "${song?.id}|$playing"
            if (!force && key == shown) return
            shown = key
            val v = RemoteViews(context.packageName, R.layout.widget)
            v.setTextViewText(R.id.w_title, song?.title ?: "MusicDeck")
            v.setTextViewText(R.id.w_artist, song?.artistOrUnknown ?: "Nothing playing")
            v.setImageViewResource(R.id.w_play, if (playing) R.drawable.w_pause else R.drawable.w_play)
            val cover = song?.takeIf { !it.isStream }?.let { s -> runCatching { Library.cover(s) }.getOrNull() }
                ?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 4 }) }.getOrNull() }
            if (cover != null) v.setImageViewBitmap(R.id.w_cover, cover) else v.setImageViewResource(R.id.w_cover, R.mipmap.ic_launcher)
            v.setOnClickPendingIntent(R.id.w_play, button(context, PLAY, 1))
            v.setOnClickPendingIntent(R.id.w_next, button(context, NEXT, 2))
            v.setOnClickPendingIntent(R.id.w_prev, button(context, PREV, 3))
            v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(context, 4, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            manager.updateAppWidget(ids, v)
        }
    }
}
