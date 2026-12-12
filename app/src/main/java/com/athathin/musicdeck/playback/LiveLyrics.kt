package com.athathin.musicdeck.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.athathin.musicdeck.data.Lyrics
import com.athathin.musicdeck.data.LyricsText
import com.athathin.musicdeck.data.Song
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The player the media session sees: the engine's own, except that its subtitle can carry the lyric line being sung (cars
 * show the subtitle under the title) and, on the lock screen, its artist too (the phone shows title and artist).
 */
@OptIn(UnstableApi::class)
class SessionPlayer(player: Player) : ForwardingPlayer(player) {
    private val listeners = CopyOnWriteArraySet<Player.Listener>()
    var line: String? = null
        private set
    private var asArtist = false

    override fun addListener(listener: Player.Listener) { listeners += listener; super.addListener(listener) }
    override fun removeListener(listener: Player.Listener) { listeners -= listener; super.removeListener(listener) }

    override fun getMediaMetadata(): MediaMetadata {
        val m = super.getMediaMetadata()
        // Android uses the subtitle only when a display title is set too (else it shows title and artist)
        val l = line ?: return m
        return m.buildUpon().setDisplayTitle(m.title).setSubtitle(l).apply { if (asArtist) setArtist(l) }.build()
    }

    /** Shows [text] under the title, in the artist's place too when [artist] (null: back to normal). Main thread. */
    fun showLine(text: String?, artist: Boolean = false) {
        if (text == line && artist == asArtist) return
        line = text
        asArtist = artist && text != null
        val m = mediaMetadata
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        for (l in listeners) { l.onMediaMetadataChanged(m); l.onEvents(this, events) }
    }
}

/**
 * The lyric line being sung, shown in the car (while Android Auto is connected and "Lyrics in the car" is on) and on the
 * lock screen (while it's showing and "Lyrics on the lock screen" is on): timed lyrics from the song's .lrc / tags / your
 * own, or LRCLIB when looking up online is on.
 */
object LiveLyrics {
    private val cars = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var songId: String? = null
    private var lyrics: LyricsText? = null
    lateinit var player: SessionPlayer
    var enabled: () -> Boolean = { true }
    var online: () -> Boolean = { false }
    var onLock: () -> Boolean = { true }
    /** The song's lyrics nudge (ms later), as set on the lyrics screen. */
    var delay: (Song) -> Int = { 0 }
    private var songDelay = 0

    /** Android Auto's packages (the car app and its desktop head unit both connect as gearhead). */
    fun isCar(c: MediaSession.ControllerInfo) = c.packageName == "com.google.android.projection.gearhead" || c.packageName.startsWith("com.google.android.apps.automotive")

    fun connected(c: MediaSession.ControllerInfo) = main.post {
        if (!isCar(c)) return@post
        val was = active
        cars += c.packageName + "#" + c.uid
        if (!was) tick()
    }

    fun disconnected(c: MediaSession.ControllerInfo) = main.post {
        cars -= c.packageName + "#" + c.uid
        if (!active) stopShowing()
    }

    /** Android Auto on the phone (projection) or a car running Android: from Android Auto's own provider. */
    @Volatile private var projected = false
    /** The lock screen is showing (the screen is on and the phone locked). */
    @Volatile private var locked = false
    private val inCar get() = projected || cars.isNotEmpty()
    private val active get() = inCar || locked

    private fun stopShowing() { main.removeCallbacks(tick); player.showLine(null); songId = null; lyrics = null }

    /**
     * Watches whether a car is connected the way Google's car library does: Android Auto answers a query on
     * content://androidx.car.app.connection (0 none, 1 a car running Android, 2 the phone projecting) and broadcasts when
     * it changes. (Android Auto shows the playing song without connecting to the app, so connections alone don't tell.)
     */
    fun watch(context: Context) {
        val app = context.applicationContext
        fun check() {
            io.launch {
                val state = withContext(Dispatchers.IO) {
                    runCatching {
                        app.contentResolver.query(Uri.parse("content://androidx.car.app.connection"), arrayOf("CarConnectionState"), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getInt(0) else 0 } ?: 0
                    }.getOrDefault(0)
                }
                val was = active
                projected = state != 0
                if (active && !was) tick() else if (!active && was) stopShowing()
            }
        }
        val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) = check() }
        ContextCompat.registerReceiver(app, receiver, IntentFilter("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"), ContextCompat.RECEIVER_EXPORTED)
        check()
        // the lock screen: shown when the screen comes on locked, gone when it's unlocked or goes off (nothing to update then)
        val keyguard = app.getSystemService(android.app.KeyguardManager::class.java)
        val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                val was = active
                locked = when (i?.action) {
                    Intent.ACTION_SCREEN_ON -> keyguard?.isKeyguardLocked == true
                    else -> false   // off, or unlocked (user present)
                }
                if (active && !was) tick() else if (!active && was) stopShowing() else if (active) tick()
            }
        }
        ContextCompat.registerReceiver(app, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** The line for [song] at [ms]: blank lines (instrumental parts) show nothing. */
    fun lineOf(l: LyricsText?, ms: Long): String? = l?.lineAt(ms)?.takeIf { it >= 0 }?.let { l.lines[it].second.trim() }?.takeIf { it.isNotEmpty() }

    private val tick: Runnable = Runnable {
        if (!active) return@Runnable
        val song: Song? = Engine.currentSong()
        val lock = locked && onLock()
        if (!(inCar && enabled()) && !lock || song == null) { player.showLine(null); songId = null }
        else {
            if (song.id != songId) {
                songId = song.id
                songDelay = delay(song)
                lyrics = null
                player.showLine(null)
                val wanted = song.id
                io.launch {
                    val found = withContext(Dispatchers.IO) { Lyrics.forSong(song) ?: if (online()) Lyrics.online(song) else null }
                    if (songId == wanted) lyrics = found?.takeIf { it.timed }
                }
            }
            player.showLine(lineOf(lyrics, player.currentPosition + 150 - songDelay), artist = lock)
        }
        main.postDelayed(tick, if (player.isPlaying) 250 else 1000)
    }

    private fun tick() { main.removeCallbacks(tick); main.post(tick) }
}
