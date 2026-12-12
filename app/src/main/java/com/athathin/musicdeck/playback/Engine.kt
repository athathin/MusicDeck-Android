package com.athathin.musicdeck.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.data.Downloads
import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.LinkQueue
import com.athathin.musicdeck.data.LinkSong
import com.athathin.musicdeck.data.Prefs
import com.athathin.musicdeck.data.Shuffle
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Stats
import com.athathin.musicdeck.data.Streaming
import com.athathin.musicdeck.data.Spotify
import java.io.File
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the screens show about playing. */
data class Now(
    val song: Song? = null,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val queue: List<Song> = emptyList(),
    val index: Int = -1,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val sleepAt: Long? = null,
    val sleepAfterSong: Boolean = false,
    val problem: String? = null,
)

/**
 * The player (ExoPlayer: gapless between songs, streams opened through their address when they start), its media session
 * (notification, lock screen, headphone buttons), the equalizer, the sleep timer, play counts and the saved queue. One for the
 * app; lives on the main thread.
 */
@OptIn(UnstableApi::class)
object Engine {
    const val EQ_MAX_DB = 12.0
    val BANDS = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

    /** The same presets as the PC app. */
    val PRESETS = linkedMapOf(
        "Flat" to listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        "Bass boost" to listOf(6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
        "Bass reducer" to listOf(-6, -5, -4, -2, 0, 0, 0, 0, 0, 0),
        "Treble boost" to listOf(0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
        "Vocal" to listOf(-2, -2, -1, 1, 3, 4, 3, 1, 0, -1),
        "Rock" to listOf(4, 3, 2, 0, -1, -1, 1, 2, 3, 4),
        "Pop" to listOf(-1, 1, 3, 4, 3, 0, -1, -1, 1, 1),
        "Electronic" to listOf(5, 4, 1, 0, -2, 1, 0, 1, 4, 5),
        "Hip-hop" to listOf(5, 4, 1, 2, -1, -1, 1, -1, 2, 3),
        "Jazz" to listOf(3, 2, 1, 2, -1, -1, 0, 1, 2, 3),
        "Classical" to listOf(4, 3, 2, 1, -1, -1, 0, 2, 3, 4),
        "Acoustic" to listOf(4, 4, 3, 1, 2, 2, 3, 3, 2, 1),
        "Phone speaker" to listOf(-4, -2, 0, 2, 3, 3, 3, 2, 1, 0),
        "Headphones" to listOf(3, 2, 0, -1, -1, 0, 1, 2, 3, 3),
        "Late night (quiet)" to listOf(-3, -2, 0, 1, 2, 2, 1, 0, -2, -3),
    ).mapValues { e -> e.value.map { it.toDouble() } }

    lateinit var player: ExoPlayer
        private set
    lateinit var session: androidx.media3.session.MediaLibraryService.MediaLibrarySession
        private set
    lateinit var prefs: Prefs
        private set
    private var started = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _now = MutableStateFlow(Now())
    val now: StateFlow<Now> = _now

    /** Songs in the queue by id (streams aren't in the library). */
    private val known = HashMap<String, Song>()
    private var unshuffled: List<Song>? = null
    private var counted = false
    private var retried: String? = null
    private var sleepJob: Job? = null
    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    val leveler = Leveler()
    private var sleepFactor = 1f
    private var fadeFactor = 1f
    private var autoTransition = false
    private var radioBusy = false
    private var radioSeed: String? = null
    /** Something changed that a home-screen widget shows. */
    var onChange: (() -> Unit)? = null

    fun init(context: Context, prefs: Prefs) {
        if (started) return
        started = true
        this.prefs = prefs
        val app = context.applicationContext

        // "ytstream://<id>": a streamed song's address is asked for when it starts (they expire after a few hours)
        val http = OkHttpDataSource.Factory(Streaming.http).setUserAgent(Streaming.USER_AGENT)
        val upstream = DefaultDataSource.Factory(app, http)
        val resolving = ResolvingDataSource.Factory(upstream) { spec ->
            when (spec.uri.scheme) {
                "ytstream" -> Streaming.audioUrl(spec.uri.host ?: "", streamQuality(app)).let { url -> StreamCache.checkFormat(spec.uri, url); spec.withUri(Uri.parse(url)) }
                // "mdstream://s?id=<song id>": SoundCloud, Bandcamp, or a Spotify song played from its match
                "mdstream" -> {
                    val id = spec.uri.getQueryParameter("id") ?: ""
                    val song = known[id] ?: Song(id, id)
                    val source = if (id.startsWith(Streaming.SPOTIFY)) Spotify.match(song) else song
                    if (!source.isStream) spec.withUri(Uri.fromFile(File(source.id)))
                    else Downloads.fileFor(source)?.takeIf { File(it).exists() }?.let { spec.withUri(Uri.fromFile(File(it))) }
                        ?: Streaming.audioUrl(source.streamId, streamQuality(app)).let { url -> if (StreamCache.wants(spec.uri)) StreamCache.checkFormat(spec.uri, url); spec.withUri(Uri.parse(url)) }
                }
                else -> spec
            }
        }
        // played streams kept for quick replays (see StreamCache)
        StreamCache.quality = { streamQuality(app) }
        runCatching { StreamCache.start(app, prefs.streamCacheMb.toIntOrNull() ?: 1024) }
        // the leveler sits in the sound path, before the equalizer (Android's, on the session)
        val renderers = object : DefaultRenderersFactory(app) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(leveler)).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build()
        }
        leveler.on = prefs.level
        player = ExoPlayer.Builder(app, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(StreamCache.factory(resolving)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)   // headphones out: pause
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        sessionId = Util.generateAudioSessionIdV21(app)
        player.audioSessionId = sessionId
        applyEqualizer()

        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        // a library session: the notification and lock screen as before, and Android Auto can browse the songs (CarLibrary)
        // the session sees the player through SessionPlayer, which can put the lyric line under the title in the car
        LiveLyrics.player = SessionPlayer(player)
        LiveLyrics.enabled = { prefs.carLyrics }
        LiveLyrics.online = { prefs.lyricsOnline }
        LiveLyrics.onLock = { prefs.lockLyrics }
        LiveLyrics.delay = { s -> prefs.lyricsDelay(com.athathin.musicdeck.data.Lyrics.nameHash(s)) }
        LiveLyrics.watch(app)
        session = androidx.media3.session.MediaLibraryService.MediaLibrarySession.Builder(app, LiveLyrics.player, CarLibrary).setSessionActivity(open).build()

        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (p.isPlaying) heard = true
                publish()
                onChange?.invoke()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Next before the song counted as played: a skip (Statistics, smart shuffle)
                val before = playingSong
                val i = player.currentMediaItemIndex
                val forward = i == playingIndex + 1 || (i == 0 && playingIndex == player.mediaItemCount - 1 && playingIndex > 0)
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && before != null && heard && !counted && !quietSkip && !following && forward)
                    runCatching { com.athathin.musicdeck.data.Skips.add(before) }
                quietSkip = false
                playingSong = current()
                playingIndex = i
                heard = player.isPlaying
                counted = false
                retried = null
                leveler.newSong(current()?.let { com.athathin.musicdeck.data.Loudness.gainFor(it) })
                autoTransition = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                if (!autoTransition) { fadeFactor = 1f; applyVolume() }
                trimChanged()
                save()
                extendRadio()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // "at the end of this song": the player paused itself there
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) cancelSleep()
                if (!playWhenReady) { save(); stopRising() }
            }

            override fun onPlayerError(error: PlaybackException) {
                val song = current()
                // a stream's address may have expired: ask for a new one, once
                if (song != null && song.isStream && retried != song.id) {
                    retried = song.id
                    Streaming.forget(song.streamId)
                    if (song.id.startsWith(Streaming.SPOTIFY)) Spotify.forgetMatch(song.id)
                    val at = player.currentPosition
                    player.prepare()
                    player.seekTo(player.currentMediaItemIndex, at)
                    player.play()
                    return
                }
                val why = when {
                    song == null -> error.message
                    !song.isStream && !File(song.id).exists() -> "the file isn't on this phone (not synced yet?)"
                    song.isStream -> "${song.sourceName} didn't play it (${error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})"
                    else -> "this phone can't play it"
                }
                _now.value = _now.value.copy(problem = "Couldn't play ${song?.title ?: "the song"}: $why.")
                // on to the next one
                if (player.hasNextMediaItem()) {
                    quietSkip = true
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }
        })

        restore()
        scope.launch {
            var ticks = 0
            while (isActive) {
                // fades need a fine step; paused, nothing here changes
                delay(if (player.isPlaying) 100 else 500)
                trimEnd()
                fade()
                if (++ticks % 10 != 0) continue
                countPlay()
                if (ticks % 150 == 0 && player.isPlaying) save()
            }
        }
        scope.launch {
            // settings: levelling on or off
            prefs.changed.collect { leveler.on = prefs.level; if (prefs.crossfade == 0 && fadeFactor != 1f) { fadeFactor = 1f; applyVolume() } }
        }
    }

    // ---------- trims (a song starts and stops where it was trimmed, like on the PC) ----------

    private var trim: com.athathin.musicdeck.data.Trim? = null
    private var playingSong: Song? = null
    private var playingIndex = -1
    /** The song played at all (one restored after a restart and skipped before it played isn't a skip). */
    private var heard = false
    /** The next seek to the next song isn't the listener's skip (a trim's end, a song that failed). */
    private var quietSkip = false

    /** How a song plays: its own speed (its trim line) times [factor] (listening together evens out drift with it). */
    private fun params(t: com.athathin.musicdeck.data.Trim?, factor: Float = 1f): PlaybackParameters {
        val speed = (t?.speed ?: 1.0).toFloat()
        return PlaybackParameters(speed * factor, if (t == null || t.keepPitch) 1f else speed)
    }

    /** The playing song's own speed (1: as it is). */
    val songSpeed: Double get() = trim?.speed ?: 1.0

    /** Listening together: the song's speed times [factor]. */
    fun followSpeed(factor: Float) { player.playbackParameters = params(trim, factor) }

    /** The speed window's slider: the playing song plays like this until it's saved or put back ([trimChanged]). */
    fun previewSpeed(speed: Double, keepPitch: Boolean) {
        player.playbackParameters = params(com.athathin.musicdeck.data.Trim(0, null, speed, keepPitch))
    }

    /** The playing song's trim, read again (it started, or its trim was changed): skips to its start if it's before it. */
    fun trimChanged() {
        trim = current()?.let { runCatching { com.athathin.musicdeck.data.Trims.forSong(it) }.getOrNull() }
        player.playbackParameters = params(trim)
        val start = trim?.startMs ?: 0
        // following the PC: it plays the trims, the phone keeps to its place
        if (start > 0 && !following && player.currentPosition < start - 500) player.seekTo(start)
    }

    /** Past a trimmed song's end: on to the next one (or stop at the start of it, at the end of the queue). */
    private fun trimEnd() {
        val end = trim?.endMs ?: return
        if (following || !player.isPlaying || player.currentPosition < end) return
        when {
            player.repeatMode == Player.REPEAT_MODE_ONE -> player.seekTo(trim?.startMs ?: 0)
            player.hasNextMediaItem() -> { quietSkip = true; player.seekToNextMediaItem() }
            player.repeatMode == Player.REPEAT_MODE_ALL -> player.seekTo(0, 0)
            else -> { player.pause(); player.seekTo(trim?.startMs ?: 0) }
        }
    }

    // ---------- fading between songs ----------

    private fun applyVolume() { player.volume = minOf(sleepFactor, fadeFactor, riseFactor) }

    // ---------- waking up (playback/Alarm): the music starts quiet and rises ----------

    private var riseFactor = 1f
    private var riseJob: Job? = null

    /** Plays [songs] from silence up to full volume over [seconds]. */
    fun wakeUp(songs: List<Song>, start: Int, shuffle: Boolean?, seconds: Int) {
        riseJob?.cancel()
        riseJob = null
        riseFactor = 0f
        applyVolume()
        playList(songs, start, shuffle)
        riseJob = scope.launch {
            val steps = maxOf(1, seconds * 4)
            for (i in 1..steps) {
                delay(250)
                // a quiet start that rises faster near the end, like ears hear it
                val f = i / steps.toFloat()
                riseFactor = f * f
                applyVolume()
            }
            riseFactor = 1f
            applyVolume()
        }
    }

    /** Pressed pause or picked something else while it rises: full volume from then on. */
    private fun stopRising() {
        if (riseJob == null) return
        riseJob?.cancel()
        riseJob = null
        riseFactor = 1f
        applyVolume()
    }

    /** The next song follows the current one on its album (a live album or a DJ mix isn't faded). */
    private fun sameAlbumInOrder(a: Song?, b: Song?) =
        a != null && b != null && a.album.isNotEmpty() && a.album == b.album && a.artistOrUnknown == b.artistOrUnknown && b.track == a.track + 1

    /**
     * "Crossfade" on the phone: the end of a song fades out and the next one fades in (ExoPlayer plays one song at a time,
     * so they don't overlap the way they do on the PC).
     */
    private fun fade() {
        val cf = prefs.crossfade * 1000L
        if (cf <= 0 || !player.isPlaying) return
        val dur = trim?.endMs?.takeIf { player.duration <= 0 || it < player.duration } ?: player.duration
        val pos = player.currentPosition
        val i = player.currentMediaItemIndex
        val next = if (player.hasNextMediaItem()) player.getMediaItemAt(player.nextMediaItemIndex).mediaId.let(::songOf) else null
        var f = 1f
        if (dur > cf * 3 && next != null && !sameAlbumInOrder(current(), next)) {
            val left = dur - pos
            if (left < cf) f = (left.toFloat() / cf).coerceIn(0f, 1f)
        }
        val prev = if (i > 0) songOf(player.getMediaItemAt(i - 1).mediaId) else null
        if (autoTransition && pos < cf / 2 && !sameAlbumInOrder(prev, current())) f = minOf(f, (pos.toFloat() / (cf / 2)).coerceIn(0.05f, 1f))
        if (f != fadeFactor) { fadeFactor = f; applyVolume() }
    }

    // ---------- radio ----------

    /**
     * The last song in the queue is playing and radio is on: songs like it are added (once per song). With the internet,
     * YouTube's mix for it (your own copies play when you have them); otherwise your songs by the same artist, then any.
     */
    fun extendRadio(force: Boolean = false) {
        if ((!prefs.radio && !force) || following || player.repeatMode != Player.REPEAT_MODE_OFF || radioBusy) return
        val seed = current() ?: return
        if (player.currentMediaItemIndex < player.mediaItemCount - 1 || radioSeed == seed.id) return
        radioSeed = seed.id
        radioBusy = true
        val skip = queueSongs().takeLast(200).map { it.nameKey }.toHashSet()
        scope.launch {
            val more = kotlinx.coroutines.withContext(Dispatchers.IO) { similar(seed, skip) }
            radioBusy = false
            if (more.isEmpty() || current()?.id != seed.id) return@launch
            player.addMediaItems(more.map(::item))
            unshuffled = unshuffled?.plus(more)
            if (player.playbackState == Player.STATE_ENDED) { player.seekToNextMediaItem(); player.prepare(); player.play() }
            save()
        }
    }

    private fun similar(seed: Song, skip: HashSet<String>): List<Song> {
        skip += seed.nameKey
        val found = ArrayList<Song>()
        runCatching {
            // YouTube's mix: for a YouTube song itself, otherwise for the same song found on YouTube
            val id = if (seed.isYouTube) seed.streamId else Streaming.search("${seed.artistOrUnknown} ${seed.title}", "youtube").firstOrNull()?.streamId
            if (id != null) {
                val mine = Library.byName()
                for (s in Streaming.mix(id)) {
                    if (!skip.add(s.nameKey)) continue
                    found += mine[s.nameKey] ?: s
                    if (found.size >= 25) break
                }
            }
        }
        if (found.isNotEmpty()) return found
        val all = Library.songs.value.filter { it.nameKey !in skip }
        val pool = all.filter { seed.artist.isNotEmpty() && it.artistOrUnknown == seed.artistOrUnknown }.shuffled().take(8) + all.shuffled()
        for (s in pool) {
            if (!skip.add(s.nameKey)) continue
            found += s
            if (found.size >= 25) break
        }
        return found
    }

    /** A queue of this song and songs like it. */
    fun startRadio(seed: Song) {
        unshuffled = null
        radioSeed = null
        player.setMediaItems(listOf(item(seed)), 0, 0)
        player.prepare()
        player.play()
        clearProblem()
        extendRadio(force = true)
        save()
    }

    // ---------- the phone link ----------

    fun toLink(root: File): LinkQueue = LinkQueue(
        items = queueSongs().map { LinkSong.of(it, root) },
        index = player.currentMediaItemIndex.coerceAtLeast(0),
        position = player.currentPosition / 1000.0,
        playing = player.isPlaying,
    )

    // ---------- listening together (see Together) ----------

    /** The PC decides what plays: no radio. */
    @Volatile var following = false

    /** Plays [song] from [startMs] with [next] after it (so the change to it has no gap). Main thread. */
    fun followLoad(song: Song, next: Song?, startMs: Long, play: Boolean) {
        unshuffled = null
        radioSeed = null
        player.setMediaItems(listOfNotNull(song, next).map(::item), 0, startMs.coerceAtLeast(0))
        player.playbackParameters = params(runCatching { com.athathin.musicdeck.data.Trims.forSong(song) }.getOrNull())
        player.prepare()
        player.playWhenReady = play
        clearProblem()
    }

    /** Makes [next] the song after the one playing (or nothing after it). Main thread. */
    fun followNext(next: Song?) {
        val i = player.currentMediaItemIndex
        if (i < 0) return
        val after = if (i + 1 < player.mediaItemCount) player.getMediaItemAt(i + 1).mediaId else null
        if (after == next?.id && player.mediaItemCount == i + (if (next == null) 1 else 2)) return
        if (i + 1 < player.mediaItemCount) player.removeMediaItems(i + 1, player.mediaItemCount)
        if (i > 0) player.removeMediaItems(0, i)
        if (next != null) player.addMediaItem(item(next))
    }

    fun currentId(): String? = current()?.id

    /** A queue from the PC: songs found here play from where the PC was. Returns how many were found. */
    fun load(q: LinkQueue, root: File, play: Boolean): Int {
        val byName = Library.byName()
        val songs = ArrayList<Song>()
        var index = 0
        q.items.forEachIndexed { i, ls ->
            val s = ls.resolve(root, byName) ?: return@forEachIndexed
            if (i <= q.index) index = songs.size
            songs += s
        }
        if (songs.isEmpty()) return 0
        val same = q.items.getOrNull(q.index)?.resolve(root, byName)?.id == songs[index].id
        unshuffled = null
        radioSeed = null
        player.setMediaItems(songs.map(::item), index, if (same) (q.position * 1000).toLong() else 0L)
        player.prepare()
        if (play) player.play()
        clearProblem()
        save()
        return songs.size
    }

    /** The streaming quality for the network in use (mobile data counts as metered). */
    fun streamQuality(context: Context): String {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        return if (cm?.isActiveNetworkMetered != false) prefs.streamMobile else prefs.streamWifi
    }

    fun clearProblem() { _now.value = _now.value.copy(problem = null) }

    private fun current(): Song? = player.currentMediaItem?.mediaId?.let { songOf(it) }
    fun currentSong(): Song? = current()

    private fun songOf(id: String): Song? = known[id] ?: Library.get(id)

    private fun queueSongs(): List<Song> = (0 until player.mediaItemCount).mapNotNull { songOf(player.getMediaItemAt(it).mediaId) }

    private fun publish() {
        _now.value = _now.value.copy(
            song = current(),
            playing = player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING),
            loading = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING,
            queue = queueSongs(),
            index = player.currentMediaItemIndex,
            shuffle = unshuffled != null,
            repeat = player.repeatMode,
        )
    }

    private fun item(s: Song): MediaItem {
        known[s.id] = s
        val meta = MediaMetadata.Builder()
            .setTitle(s.title)
            .setArtist(s.artistOrUnknown)
            .setAlbumTitle(s.album.ifEmpty { null })
            .setIsPlayable(true)
            .setIsBrowsable(false)
        // streams: the cover through CoverProvider (cars can't open web addresses); own files: ExoPlayer reads the file's picture
        if (s.isStream) meta.setArtworkUri(CoverProvider.uri(s.id))
        // a streamed song that's been downloaded plays from the file (no internet needed)
        val saved = if (s.isStream) Downloads.fileFor(s)?.takeIf { File(it).exists() } else null
        val builder = MediaItem.Builder()
            .setMediaId(s.id)
            .setUri(when {
                saved != null -> Uri.fromFile(File(saved))
                s.isYouTube -> Uri.parse("ytstream://${s.streamId}")
                s.isStream -> Uri.parse("mdstream://s").buildUpon().appendQueryParameter("id", s.id).build()
                else -> Uri.fromFile(File(s.id))
            })
            .setMediaMetadata(meta.build())
        // SoundCloud songs come in pieces (HLS): the player is told before the address is known
        if (saved == null && s.id.startsWith(Streaming.SOUNDCLOUD)) builder.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        return builder.build()
    }

    // ---------- the queue ----------

    /** Plays a list from one of its songs (the list becomes the queue; shuffled when shuffle is on or asked for). */
    fun playList(songs: List<Song>, start: Int = 0, shuffle: Boolean? = null) {
        if (songs.isEmpty()) return
        val (items, index) = queueFor(songs, start, shuffle)
        player.setMediaItems(items, index, 0)
        player.prepare()
        player.play()
        clearProblem()
        save()
    }

    /** The player's items for a list played from [start] (shuffled when shuffle is on or asked for), and where to start. */
    fun queueFor(songs: List<Song>, start: Int, shuffle: Boolean? = null): Pair<List<MediaItem>, Int> {
        val shuffled = shuffle ?: (unshuffled != null)
        var list = songs
        var index = start.coerceIn(songs.indices)
        unshuffled = null
        if (shuffled) {
            unshuffled = songs
            val first = songs[index]
            list = listOf(first) + Shuffle.after(first, songs.filterIndexed { i, _ -> i != index }, prefs.smartShuffle)
            index = 0
        }
        return list.map(::item) to index
    }

    fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (player.mediaItemCount == 0) return playList(songs)
        player.addMediaItems(player.currentMediaItemIndex + 1, songs.map(::item))
        unshuffled = unshuffled?.plus(songs)
        save()
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (player.mediaItemCount == 0) return playList(songs)
        player.addMediaItems(songs.map(::item))
        unshuffled = unshuffled?.plus(songs)
        save()
    }

    fun removeFromQueue(i: Int) {
        if (i !in 0 until player.mediaItemCount) return
        val id = player.getMediaItemAt(i).mediaId
        unshuffled = unshuffled?.filter { it.id != id }
        player.removeMediaItem(i)
        save()
    }

    fun moveInQueue(from: Int, to: Int) {
        if (from !in 0 until player.mediaItemCount || to !in 0 until player.mediaItemCount) return
        player.moveMediaItem(from, to)
        save()
    }

    fun clearQueue() {
        val i = player.currentMediaItemIndex
        if (i < 0) return
        if (i + 1 < player.mediaItemCount) player.removeMediaItems(i + 1, player.mediaItemCount)
        if (i > 0) player.removeMediaItems(0, i)
        unshuffled = null
        save()
    }

    fun playAt(i: Int) {
        if (i !in 0 until player.mediaItemCount) return
        player.seekTo(i, 0)
        player.prepare()
        player.play()
    }

    /** Shuffle reorders the songs after the one playing (and puts them back when turned off). */
    fun toggleShuffle() {
        val i = player.currentMediaItemIndex
        val count = player.mediaItemCount
        if (unshuffled == null) {
            unshuffled = queueSongs()
            if (count > 1 && i >= 0) {
                val rest = Shuffle.after(current(), queueSongs().filterIndexed { k, _ -> k != i }, prefs.smartShuffle)
                if (i + 1 < count) player.removeMediaItems(i + 1, count)
                if (i > 0) player.removeMediaItems(0, i)
                player.addMediaItems(rest.map(::item))
            }
        } else {
            val original = unshuffled!!
            unshuffled = null
            val cur = current()
            val at = original.indexOfFirst { it.id == cur?.id }
            if (cur != null && at >= 0 && i >= 0) {
                if (i + 1 < count) player.removeMediaItems(i + 1, count)
                if (i > 0) player.removeMediaItems(0, i)
                player.addMediaItems(0, original.take(at).map(::item))
                player.addMediaItems(original.drop(at + 1).map(::item))
            }
        }
        publish()
        save()
    }

    fun cycleRepeat() {
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun toggle() {
        if (player.isPlaying) player.pause()
        else {
            if (player.mediaItemCount == 0) {
                val all = Library.songs.value.sortedWith(compareBy({ it.artistOrUnknown.lowercase() }, { it.album }, { it.track }))
                if (all.isNotEmpty()) playList(all)
                return
            }
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0, 0)
                player.prepare()
            }
            player.play()
        }
    }

    /** Back to the start of the song; within its first 3 seconds, the one before. */
    fun previous() {
        if (player.currentPosition > 3000 || !player.hasPreviousMediaItem()) player.seekTo(0) else player.seekToPreviousMediaItem()
    }

    fun next() {
        if (player.hasNextMediaItem()) player.seekToNextMediaItem()
    }

    // ---------- sleep timer ----------

    /** Stops the music in [minutes]; the last [fadeSeconds] fade out (gently: the volume falls faster at first, like hearing does). */
    fun sleepIn(minutes: Int, fadeSeconds: Int = 10) {
        cancelSleep()
        val fadeMs = fadeSeconds * 1000L
        val at = System.currentTimeMillis() + minutes * 60_000L
        _now.value = _now.value.copy(sleepAt = at, sleepAfterSong = false)
        sleepJob = scope.launch {
            while (isActive) {
                val left = at - System.currentTimeMillis()
                if (left <= 0) break
                // the last seconds fade out
                val f = if (left < fadeMs) left.toFloat() / fadeMs else 1f
                sleepFactor = if (fadeMs > 10_000) f * f else f
                applyVolume()
                delay(if (left < fadeMs + 1000) 200 else 1000)
            }
            player.pause()
            sleepFactor = 1f
            applyVolume()
            _now.value = _now.value.copy(sleepAt = null)
        }
    }

    fun sleepAtEndOfSong() {
        cancelSleep()
        player.pauseAtEndOfMediaItems = true
        _now.value = _now.value.copy(sleepAt = null, sleepAfterSong = true)
    }

    fun cancelSleep() {
        sleepJob?.cancel()
        sleepJob = null
        sleepFactor = 1f
        applyVolume()
        player.pauseAtEndOfMediaItems = false
        _now.value = _now.value.copy(sleepAt = null, sleepAfterSong = false)
    }

    // ---------- the equalizer ----------

    /** The phone's own equalizer has fewer bands (usually five): each gets the PC's ten-band curve at its frequency. */
    fun applyEqualizer() {
        runCatching {
            if (equalizer == null) equalizer = Equalizer(0, sessionId)
            val eq = equalizer!!
            eq.enabled = prefs.eqOn
            if (prefs.eqOn) {
                val gains = prefs.eq
                val range = eq.bandLevelRange
                // boosts would clip loud songs: everything comes down by part of the biggest boost
                val pre = maxOf(0.0, gains.maxOrNull() ?: 0.0) * 0.5
                for (b in 0 until eq.numberOfBands) {
                    val hz = eq.getCenterFreq(b.toShort()) / 1000.0
                    val db = curveAt(gains, hz) - pre
                    eq.setBandLevel(b.toShort(), (db * 100).roundToInt().coerceIn(range[0].toInt(), range[1].toInt()).toShort())
                }
            }
        }
        runCatching {
            if (bass == null) bass = BassBoost(0, sessionId)
            bass!!.enabled = prefs.eqOn && prefs.bassBoost > 0
            if (bass!!.strengthSupported) bass!!.setStrength(prefs.bassBoost.coerceIn(0, 1000).toShort())
        }
    }

    /** The ten-band curve's value at [hz] (straight lines between bands on a log scale). */
    fun curveAt(gains: List<Double>, hz: Double): Double {
        if (hz <= BANDS.first()) return gains.first()
        if (hz >= BANDS.last()) return gains.last()
        val i = BANDS.indexOfLast { it <= hz }
        val t = (log10(hz) - log10(BANDS[i])) / (log10(BANDS[i + 1]) - log10(BANDS[i]))
        return gains[i] + (gains[i + 1] - gains[i]) * t
    }

    // ---------- plays and the saved queue ----------

    /** A song counts as played after half of it, or 30 seconds (once per play). */
    private fun countPlay() {
        if (counted || !player.isPlaying) return
        val song = current() ?: return
        val dur = player.duration.takeIf { it > 0 } ?: (song.seconds * 1000).toLong()
        val need = if (dur > 0) minOf(30_000L, dur / 2) else 30_000L
        if (player.currentPosition >= need) {
            counted = true
            Stats.played(song)
            History.add(song)
        }
    }

    fun save() {
        if (!started) return
        prefs.queue = queueSongs()
        prefs.queueIndex = player.currentMediaItemIndex
        prefs.position = player.currentPosition
    }

    private fun restore() {
        val queue = prefs.queue
        if (queue.isEmpty()) return
        // a song that's gone since is left out (the index moves with it)
        val keep = queue.filter { it.isStream || File(it.id).exists() }
        val index = (prefs.queueIndex - queue.take(prefs.queueIndex.coerceAtLeast(0)).count { !it.isStream && !File(it.id).exists() }).coerceIn(0, maxOf(0, keep.size - 1))
        if (keep.isEmpty()) return
        // not prepared: a streamed song would go to YouTube before anyone presses play
        player.setMediaItems(keep.map(::item), index, prefs.position)
        publish()
    }
}
