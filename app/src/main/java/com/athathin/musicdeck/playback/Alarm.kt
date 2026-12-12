package com.athathin.musicdeck.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Prefs
import java.time.ZonedDateTime

/**
 * Wake up to music: at the set time (on the set days) a playlist, or all your songs shuffled, starts from silence and
 * rises to the set volume over a few minutes. Android's alarm clock alarm: it rings in Doze and shows in the status bar;
 * set again after a restart. Pausing stops it.
 */
object Alarm {
    const val ACTION = "com.athathin.musicdeck.WAKE_UP"

    /** When it next rings after [now] at [minutes] past midnight on [days] (Monday = 1; none: the next time that comes). */
    fun nextAt(minutes: Int, days: Set<Int>, now: ZonedDateTime): ZonedDateTime {
        var at = now.withHour(minutes / 60).withMinute(minutes % 60).withSecond(0).withNano(0)
        if (!at.isAfter(now)) at = at.plusDays(1)
        if (days.isEmpty()) return at
        repeat(7) {
            if (at.dayOfWeek.value in days) return at
            at = at.plusDays(1)
        }
        return at
    }

    /** Can it ring at the exact minute? (Android may ask for "Alarms & reminders".) */
    fun allowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun ringIntent(context: Context) = PendingIntent.getBroadcast(context, 1,
        Intent(context, AlarmReceiver::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Sets (or clears) Android's alarm from the settings. Returns when it rings next, or null. */
    fun schedule(context: Context, prefs: Prefs): ZonedDateTime? {
        val am = context.getSystemService(AlarmManager::class.java)
        val ring = ringIntent(context)
        if (!prefs.alarmOn || !allowed(context)) { am.cancel(ring); return null }
        val at = nextAt(prefs.alarmTime, prefs.alarmDays, ZonedDateTime.now())
        val show = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(at.toInstant().toEpochMilli(), show), ring)
        return at
    }

    /** It's time (the playback service started for it): the music starts quietly and rises. */
    fun ring(context: Context) {
        val prefs = MusicApp.prefs
        if (prefs.alarmDays.isEmpty()) prefs.alarmOn = false
        schedule(context, prefs)
        start(context, prefs.alarmRise * 60)
    }

    /** The alarm's music, rising over [riseSeconds] ("Try it" uses a short rise). False when there's nothing to play. */
    fun start(context: Context, riseSeconds: Int): Boolean {
        val prefs = MusicApp.prefs
        if (Library.songs.value.isEmpty()) runCatching { Library.load(context, prefs.musicFolder) }
        val list = prefs.alarmList.takeIf { it.isNotEmpty() }?.let { runCatching { Playlists.get(it) }.getOrNull() }?.songs?.filter { !it.missing }
        val songs = list?.takeIf { it.isNotEmpty() } ?: Library.songs.value
        if (songs.isEmpty()) return false
        // the phone's media volume up to the set level (never down: it may be set louder)
        runCatching {
            val audio = context.getSystemService(AudioManager::class.java)
            val target = Math.round(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) * prefs.alarmVolume / 100f)
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < target) audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
        val all = list.isNullOrEmpty()
        Engine.wakeUp(songs, if (all) songs.indices.random() else 0, if (all) true else null, riseSeconds)
        return true
    }
}

/** Android's alarm went off (start the music through the playback service), or the phone restarted (set it again). */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Alarm.ACTION) {
            ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java).setAction(Alarm.ACTION))
        } else {
            MusicApp.ready(context)
            Alarm.schedule(context, MusicApp.prefs)
        }
    }
}
