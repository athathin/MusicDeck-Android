package com.athathin.musicdeck.playback

import android.os.SystemClock
import androidx.media3.common.Player
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.LinkSong
import com.athathin.musicdeck.data.PcLink
import com.athathin.musicdeck.data.Prefs
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Listening together: the phone plays what the PC plays, at the same moment, so the two sound as one across rooms. The
 * PC leads (its queue, its buttons, the PC remote); the phone asks twice a second what the PC's speakers are playing and
 * when, works out how the two clocks differ (from the quickest answers, like NTP), and follows: the same song from the
 * same place, the next one ready so the change has no gap, small drifts evened out by playing up to 3% faster or slower
 * (same pitch), big ones by jumping. Pausing the phone itself leaves.
 */
object Together {
    data class Status(val on: Boolean = false, val text: String = "", val driftMs: Int? = null)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** How the PC's clock differs from the phone's, from the [rttMs] a request took (the quickest answers are the truest). */
    internal class Clock {
        private val samples = ArrayDeque<Pair<Double, Double>>()
        fun add(sentMs: Long, gotMs: Long, pcAtMs: Double) {
            samples.addLast((gotMs - sentMs).toDouble() to pcAtMs - (sentMs + gotMs) / 2.0)
            while (samples.size > 10) samples.removeFirst()
        }
        /** PC time minus phone time, in ms. */
        val offset: Double get() = samples.minByOrNull { it.first }?.second ?: 0.0
        val rtt: Double get() = samples.minOfOrNull { it.first } ?: 0.0
    }

    /** Where the PC's speakers are (ms into the song) at phone time [nowMs]. */
    internal fun expectedMs(position: Double, at: Double, playing: Boolean, offset: Double, nowMs: Long, nudgeMs: Int, speed: Double = 1.0): Double =
        position * 1000 + (if (playing) (nowMs + offset - at) * speed else 0.0) + nudgeMs

    /** How fast to play to even out [driftMs] (phone ahead +, behind −) over about four seconds; 1 when close enough. */
    internal fun speedFor(driftMs: Double): Float = if (abs(driftMs) <= 25) 1f else (1 - driftMs / 4000).coerceIn(0.97, 1.03).toFloat()

    /** The PC being followed (address, token), for adding songs to its queue. */
    private var pc: Pair<String, String>? = null
    val pcName get() = if (_status.value.on) Engine.prefs.pcName.ifEmpty { "the PC" } else null

    /** Puts songs into the followed PC's queue (both then play them). Returns a message to show. Blocks. */
    fun share(songs: List<com.athathin.musicdeck.data.Song>, next: Boolean): String {
        val (address, token) = pc ?: return "Not listening together"
        val root = Engine.prefs.musicFolder
        return try {
            val n = PcLink.add(address, token, com.athathin.musicdeck.data.LinkAdd(songs.map { com.athathin.musicdeck.data.LinkSong.of(it, root) }, next))
            val name = Engine.prefs.pcName.ifEmpty { "the PC" }
            when {
                n == songs.size && next -> "Plays next on $name"
                n == songs.size -> "Added to $name's queue"
                else -> "$n of ${songs.size} added: the rest aren't on $name"
            }
        } catch (e: Exception) {
            e.message ?: "The PC didn't answer"
        }
    }

    fun start(prefs: Prefs, address: String, token: String) {
        stop(null)
        pc = address to token
        _status.value = Status(true, "Joining the PC…")
        job = scope.launch { follow(prefs, address, token) }
    }

    fun stop(message: String? = "Not listening together") {
        job?.cancel()
        job = null
        pc = null
        if (Engine.following) {
            Engine.following = false
            runCatching { Engine.followSpeed(1f) }
        }
        _status.value = Status(false, message ?: "")
    }

    private suspend fun follow(prefs: Prefs, address: String, token: String) {
        val clock = Clock()
        var shown: LinkSong? = null
        var settleUntil = 0L
        var wantPlaying = false
        var failingSince = 0L
        Engine.following = true
        while (scope.isActive && job?.isActive == true) {
            val sent = System.currentTimeMillis()
            val s = try {
                withContext(Dispatchers.IO) { PcLink.together(address, token) }.also { failingSince = 0 }
            } catch (e: PcLink.NotPaired) {
                stop("Pair the phone with the PC again (PC remote)."); return
            } catch (e: IOException) {
                if (failingSince == 0L) failingSince = SystemClock.elapsedRealtime()
                if (SystemClock.elapsedRealtime() - failingSince > 15_000) { stop("The PC stopped answering: not listening together any more."); return }
                _status.value = Status(true, "The PC isn't answering…")
                delay(1500); continue
            }
            clock.add(sent, System.currentTimeMillis(), s.at)
            val player = Engine.player
            val playing = s.state == "playing"
            // a song played at its own speed moves on that much faster on the PC too
            fun expected() = expectedMs(s.position, s.at, playing, clock.offset, System.currentTimeMillis(), prefs.togetherNudgeMs, Engine.songSpeed)

            // the phone was paused (by hand, a call, headphones out) while it should play: leave, even right after a jump
            if (wantPlaying && playing && !player.playWhenReady) {
                stop("You paused the phone: not listening together any more."); return
            }
            val pcSong = s.song
            if (pcSong == null || s.state == "stopped") {
                player.playWhenReady = false; wantPlaying = false
                _status.value = Status(true, "Waiting for the PC to play something")
                delay(1000); continue
            }
            val root = prefs.musicFolder
            val byName = Library.byName()
            val song = pcSong.resolve(root, byName)
            if (song == null) {
                if (pcSong != shown) { player.playWhenReady = false; wantPlaying = false; shown = pcSong }
                _status.value = Status(true, "${pcSong.label} isn't on the phone: it joins in with the next song")
                delay(1000); continue
            }
            val next = s.next?.resolve(root, byName)
            if (Engine.currentId() != song.id) {
                // a new song: from where the PC is (streams take a moment to start; the drift check catches up)
                Engine.followLoad(song, next, expected().toLong(), playing)
                wantPlaying = playing
                shown = pcSong
                settleUntil = SystemClock.elapsedRealtime() + 2500
                _status.value = Status(true, "Joining in: ${pcSong.label}")
                delay(500); continue
            }
            Engine.followNext(next)
            // the same song but not loaded (the app was restarted and restored its queue, or a stream failed): load it
            if (player.playbackState == Player.STATE_IDLE) { player.prepare(); settleUntil = SystemClock.elapsedRealtime() + 2500 }
            if (player.playWhenReady != playing) { player.playWhenReady = playing; settleUntil = SystemClock.elapsedRealtime() + 1500 }
            wantPlaying = playing
            if (!playing) {
                if (abs(player.currentPosition - expected()) > 300) player.seekTo(expected().toLong())
                Engine.followSpeed(1f)
                _status.value = Status(true, "The PC is paused")
                delay(700); continue
            }
            if (SystemClock.elapsedRealtime() < settleUntil || player.playbackState != Player.STATE_READY) {
                _status.value = Status(true, "Getting in step…")
                delay(400); continue
            }
            val drift = player.currentPosition - expected()
            if (abs(drift) > 300) {
                Engine.followSpeed(1f)
                player.seekTo(expected().toLong())
                settleUntil = SystemClock.elapsedRealtime() + 2000
            } else Engine.followSpeed(speedFor(drift))
            _status.value = Status(true, if (abs(drift) <= 40) "In step with the PC" else "Getting in step…", drift.toInt())
            delay(500)
        }
    }
}
