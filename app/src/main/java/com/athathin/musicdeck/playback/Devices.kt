package com.athathin.musicdeck.playback

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.Player
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.data.DeviceState
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.LinkCommand
import com.athathin.musicdeck.data.LinkQueue
import com.athathin.musicdeck.data.LinkSong
import com.athathin.musicdeck.data.PcLink
import com.athathin.musicdeck.data.Song
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock

/**
 * Where the music plays: this phone, or MusicDeck on the paired PC. While it plays on the PC the
 * phone's controls ([Controls]) run the PC's player and show its song. The other way round, the phone keeps asking the PC
 * (POST /phone, which waits there) for things to do, so the PC's own devices button can move the music here and control it.
 */
object Devices {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: Context

    private val _onPc = MutableStateFlow(false)
    /** The music plays on the PC: the controls go there. */
    val onPc: StateFlow<Boolean> = _onPc

    private val _pc = MutableStateFlow<DeviceState?>(null)
    /** What the PC plays (while [onPc]). */
    val pc: StateFlow<DeviceState?> = _pc
    private var pcAt = 0L

    private val _reachable = MutableStateFlow(false)
    /** The PC answered lately. */
    val reachable: StateFlow<Boolean> = _reachable

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    /** MusicDeck is on screen: only then is the PC asked every second what it plays. */
    val visible = MutableStateFlow(false)

    private var pollJob: Job? = null
    private var started = false

    val paired get() = MusicApp.prefs.pcToken.isNotEmpty() && MusicApp.prefs.pcAddress.isNotEmpty()
    val pcName get() = MusicApp.prefs.pcName.ifEmpty { "the PC" }
    private val root get() = MusicApp.prefs.musicFolder

    fun start(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        // the phone's state goes to the PC when it changes (a little later, so a burst is one message)
        Engine.onLink = { pushSoon() }
        scope.launch { syncLoop() }
    }

    fun clearProblem() { _problem.value = null }

    // ---------- the phone's side: the PC asks, the phone plays ----------

    private suspend fun syncLoop() {
        var failures = 0
        while (scope.isActive) {
            if (!paired) { _reachable.value = false; delay(5000); continue }
            val prefs = MusicApp.prefs
            try {
                val state = local()
                // a quick hello first (the sheet shows the PC as there at once), then waiting there for things to do
                val commands = withContext(Dispatchers.IO) { PcLink.sync(prefs.pcAddress, prefs.pcToken, state, wait = _reachable.value) }
                sent(state)
                _reachable.value = true
                failures = 0
                commands.forEach { run(it) }
            } catch (e: PcLink.NotPaired) {
                forget()
                _problem.value = e.message ?: "Pair again with the PC"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _reachable.value = false
                failures++
                // the PC's address may have changed (a new address on the hotspot): look for it by name
                if (failures % 3 == 1) rediscover()
                delay(minOf(30_000L, 3_000L * failures))
            }
        }
    }

    private suspend fun rediscover() {
        val name = MusicApp.prefs.pcName.ifEmpty { return }
        val found = withContext(Dispatchers.IO) { runCatching { PcLink.discover() }.getOrDefault(emptyList()) }
        found.firstOrNull { it.name == name }?.let { MusicApp.prefs.pcAddress = it.address }
    }

    private var pushJob: Job? = null
    private var lastSent: DeviceState? = null
    private var lastSentAt = 0L

    /**
     * Tells the PC what the phone plays, a moment after it changed. The player reports small things many times a second
     * (the volume levelling), so only a real change is sent: the song, playing or not, the queue, shuffle, repeat, the
     * volume, or a jump in the song. A send already on its way isn't put off by newer changes (it reads them when it goes).
     */
    private fun pushSoon() {
        if (!paired || pushJob?.isActive == true) return
        if (!changed(local())) return
        var ok = false
        pushJob = scope.launch {
            delay(300)
            val prefs = MusicApp.prefs
            // once more a moment later if it didn't get there (the PC would show the old state until the next long ask)
            for (attempt in 0..1) {
                val state = local()
                val sent = runCatching {
                    val commands = withContext(Dispatchers.IO) { PcLink.sync(prefs.pcAddress, prefs.pcToken, state, wait = false) }
                    sent(state)
                    _reachable.value = true
                    commands.forEach { run(it) }
                }
                if (sent.isSuccess) { ok = true; break }
                delay(2000)
            }
        }
        // something that changed while it was on its way goes in the next one (not while the PC isn't answering:
        // the next long ask brings it then)
        pushJob?.invokeOnCompletion { if (ok) scope.launch { pushSoon() } }
    }

    private fun sent(state: DeviceState) { lastSent = state; lastSentAt = System.currentTimeMillis() }

    private fun changed(now: DeviceState): Boolean {
        val was = lastSent ?: return true
        if (now.copy(position = 0.0, duration = 0.0, queue = emptyList()) != was.copy(position = 0.0, duration = 0.0, queue = emptyList())) return true
        if (now.queue.size != was.queue.size || now.queue.firstOrNull() != was.queue.firstOrNull()) return true
        val expected = was.position + if (was.state == "playing") (System.currentTimeMillis() - lastSentAt) / 1000.0 else 0.0
        return kotlin.math.abs(now.position - expected) > 1.5
    }

    /** What the phone plays, for the PC. Main thread. */
    private fun local(): DeviceState {
        val p = Engine.player
        val now = Engine.now.value
        val queue = now.queue
        val window = DeviceState.window(now.index, queue.size)
        return DeviceState(
            name = android.os.Build.MODEL ?: "Phone",
            song = now.song?.let { LinkSong.of(it, root) },
            state = when { now.loading -> "loading"; now.playing -> "playing"; now.song != null -> "paused"; else -> "stopped" },
            position = p.currentPosition / 1000.0,
            duration = (p.duration.takeIf { it > 0 } ?: ((now.song?.seconds ?: 0.0) * 1000).toLong()) / 1000.0,
            volume = volume(),
            shuffle = now.shuffle,
            repeat = when (now.repeat) { Player.REPEAT_MODE_ALL -> "all"; Player.REPEAT_MODE_ONE -> "one"; else -> "off" },
            queue = window.map { LinkSong.of(queue[it], root) },
            queueStart = window.first.coerceAtLeast(0),
            index = now.index,
            count = queue.size,
        )
    }

    private fun audio() = app.getSystemService(AudioManager::class.java)

    private fun volume(): Double = runCatching {
        val a = audio()
        a.getStreamVolume(AudioManager.STREAM_MUSIC).toDouble() / a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    }.getOrDefault(1.0)

    /** Something the PC asked for. Main thread. */
    private suspend fun run(c: LinkCommand) {
        when (c.`do`) {
            // the PC moved the music here
            "take" -> {
                stopPolling()
                val q = c.queue ?: return
                if (q.items.isNotEmpty() && Engine.load(q, root, play = q.playing) == 0) _problem.value = "None of the PC's songs are on the phone"
            }
            // the PC wants the music back
            "give" -> sendToPc()
            else -> runHere(c)
        }
        pushSoon()
    }

    /** One of the controls on the phone's own player. */
    private fun runHere(c: LinkCommand) {
        val byName by lazy { Library.byName() }
        fun songs(items: List<LinkSong>?) = items.orEmpty().mapNotNull { it.resolve(root, byName) }
        when (c.`do`) {
            "toggle" -> Engine.toggle()
            "play" -> if (!Engine.player.isPlaying) Engine.toggle()
            "pause" -> Engine.player.pause()
            "next" -> Engine.next()
            "previous" -> Engine.previous()
            "seek" -> Engine.seekTo(((c.value ?: 0.0) * 1000).toLong())
            "volume" -> runCatching {
                val a = audio()
                a.setStreamVolume(AudioManager.STREAM_MUSIC, ((c.value ?: 1.0) * a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).toInt(), 0)
            }
            "shuffle" -> Engine.toggleShuffle()
            "repeat" -> Engine.cycleRepeat()
            "playAt" -> c.to?.let { Engine.playAt(it) }
            "remove" -> c.to?.let { Engine.removeFromQueue(it) }
            "move" -> if (c.value != null && c.to != null) Engine.moveInQueue(c.value.toInt(), c.to)
            "clear" -> Engine.clearQueue()
            "radio" -> songs(c.items).firstOrNull()?.let { Engine.startRadio(it) }
            "add" -> songs(c.items).let { if (c.value == 1.0) Engine.playNext(it) else Engine.addToQueue(it) }
            "load" -> c.queue?.let { q ->
                // the list as songs here, from the same song (or the nearest one before it that's here)
                val list = ArrayList<Song>()
                var start = 0
                q.items.forEachIndexed { i, ls -> ls.resolve(root, byName)?.let { if (i <= q.index) start = list.size; list += it } }
                if (list.isEmpty()) _problem.value = "None of those songs are on the phone" else Engine.playList(list, start, c.shuffle)
            }
            "sleep" -> when (val m = c.value ?: 0.0) {
                -1.0 -> Engine.sleepAtEndOfSong()
                0.0 -> Engine.cancelSleep()
                else -> Engine.sleepIn(m.toInt(), c.to ?: 10)
            }
        }
    }

    // ---------- switching ----------

    /** Plays the music on the PC from here: the same queue, song and second; the phone goes quiet. */
    fun playOnPc() {
        if (_onPc.value || !paired) return
        scope.launch { sendToPc() }
    }

    private suspend fun sendToPc() {
        val prefs = MusicApp.prefs
        val q = Engine.toLink(root)
        try {
            withContext(Dispatchers.IO) { PcLink.control(prefs.pcAddress, prefs.pcToken, LinkCommand("take", queue = q.takeIf { it.items.isNotEmpty() })) }
            // shown at once as the PC's (its own answer follows within a second)
            _pc.value = local().copy(state = if (q.playing) "loading" else "paused")
            pcAt = System.currentTimeMillis()
            Engine.player.pause()
            _onPc.value = true
            startPolling()
        } catch (e: PcLink.NotPaired) {
            forget(); _problem.value = e.message
        } catch (e: Exception) {
            _problem.value = "Couldn't play it on $pcName: ${e.message ?: "it didn't answer"}"
        }
    }

    /** The music back on this phone: the PC sends its queue and stops. */
    fun playHere() {
        if (!_onPc.value) return
        val prefs = MusicApp.prefs
        scope.launch {
            try {
                val q = withContext(Dispatchers.IO) { PcLink.give(prefs.pcAddress, prefs.pcToken) }
                stopPolling()
                if (q.items.isNotEmpty() && Engine.load(q, root, play = q.playing) == 0) _problem.value = "None of the PC's songs are on the phone"
                pushSoon()
            } catch (e: Exception) {
                // the PC is gone: the phone's own player it is
                stopPolling()
                _problem.value = "$pcName didn't answer: the controls are this phone's again"
            }
        }
    }

    /** The phone's own player started (the notification, the car, a widget): the controls are the phone's again. */
    fun playingHere() {
        if (!_onPc.value) return
        stopPolling()
        send(LinkCommand("pause"), quiet = true)
    }

    fun forget() {
        stopPolling()
        MusicApp.prefs.pcToken = ""
        MusicApp.prefs.pcAddress = ""
        _reachable.value = false
    }

    // ---------- the PC's side: the phone's controls ----------

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var failures = 0
            while (isActive && _onPc.value) {
                // off screen nothing shows the PC's song: wait until MusicDeck is opened again
                if (!visible.value) { visible.first { it }; failures = 0 }
                val prefs = MusicApp.prefs
                try {
                    val s = withContext(Dispatchers.IO) { PcLink.state(prefs.pcAddress, prefs.pcToken) }
                    keepAsked(s)?.let { _pc.value = it; pcAt = System.currentTimeMillis() }
                    failures = 0
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (++failures >= 6) {
                        _onPc.value = false
                        _problem.value = "Lost $pcName: the controls are this phone's again"
                        break
                    }
                }
                delay(1000)
            }
        }
    }

    private fun stopPolling() {
        _onPc.value = false
        pollJob?.cancel()
        pollJob = null
        _pc.value = null
    }

    /** One of the controls, on the PC (shown at once; the PC's own answer follows within a second). */
    fun send(c: LinkCommand, quiet: Boolean = false) {
        val s = _pc.value
        if (s != null && !quiet) {
            val now = pcPosition() / 1000.0
            _pc.value = when (c.`do`) {
                "pause" -> s.copy(state = "paused", position = now).also { expect("paused", null) }
                "play" -> s.copy(state = "playing", position = now).also { expect("playing", null) }
                "seek" -> s.copy(position = c.value ?: 0.0).also { expect(expectState, c.value ?: 0.0) }
                "shuffle" -> s.copy(shuffle = !s.shuffle)
                "repeat" -> s.copy(repeat = when (s.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" })
                else -> s
            }
            pcAt = System.currentTimeMillis()
        }
        val prefs = MusicApp.prefs
        scope.launch {
            // one at a time, in order (a quick pause then play mustn't arrive the other way round)
            sending.withLock {
                runCatching { withContext(Dispatchers.IO) { PcLink.control(prefs.pcAddress, prefs.pcToken, c) } }
                    .onFailure { if (!quiet) _problem.value = "$pcName didn't answer" }
            }
        }
    }

    private val sending = kotlinx.coroutines.sync.Mutex()

    // what the controls here just asked the PC for: an answer that doesn't show it yet was on its way before it got there
    private var expectState: String? = null
    private var expectPosition: Double? = null
    private var expectUntil = 0L

    private fun expect(state: String?, position: Double?) {
        expectState = state
        expectPosition = position
        expectUntil = System.currentTimeMillis() + 4000
    }

    /** The PC's answer, or null while it doesn't show yet what was just asked for (up to 4 s). */
    private fun keepAsked(s: DeviceState): DeviceState? {
        if (expectState == null && expectPosition == null) return s
        if (System.currentTimeMillis() > expectUntil) { expect(null, null); return s }
        val stateOk = expectState.let { it == null || (if (it == "playing") s.state == "playing" || s.state == "loading" else s.state == it) }
        val positionOk = expectPosition == null || kotlin.math.abs(s.position * 1000 - pcPosition()) < 2500
        if (stateOk && positionOk) { expect(null, null); return s }
        return null
    }

    /** Where the PC is in its song (ms), counted on from its last answer while it plays. */
    fun pcPosition(): Long {
        val s = _pc.value ?: return 0
        val ms = s.position * 1000 + if (s.state == "playing") (System.currentTimeMillis() - pcAt) else 0
        return ms.toLong().coerceIn(0, if (s.duration > 0) (s.duration * 1000).toLong() else Long.MAX_VALUE)
    }

    // ---------- the PC's songs as songs here ----------

    private var shownKey: String? = null
    private var shownSong: Song? = null
    private var shownQueueOf: List<LinkSong>? = null
    private var shownQueue: List<Song> = emptyList()

    private fun here(ls: LinkSong, byName: Map<String, Song>): Song = ls.resolve(root, byName)
        ?: Song(ls.path?.let { File(root, it).path } ?: "pc:${ls.artist}|${ls.title}", ls.title, ls.artist, ls.album, seconds = ls.seconds)

    /** What the screens show about the PC's playing. */
    @Synchronized
    internal fun pcNow(s: DeviceState, problem: String?): Now {
        val byName by lazy { Library.byName() }
        val key = s.song?.let { it.path ?: it.yt ?: it.stream ?: "${it.artist}|${it.title}" }
        if (key != shownKey) { shownKey = key; shownSong = s.song?.let { here(it, byName) } }
        if (s.queue != shownQueueOf) { shownQueueOf = s.queue; shownQueue = s.queue.map { here(it, byName) } }
        return Now(
            song = shownSong,
            playing = s.state == "playing" || s.state == "loading",
            loading = s.state == "loading",
            queue = shownQueue,
            index = if (s.index < 0) -1 else s.index - s.queueStart,
            shuffle = s.shuffle,
            repeat = when (s.repeat) { "all" -> Player.REPEAT_MODE_ALL; "one" -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF },
            problem = problem,
        )
    }
}

/**
 * The controls the screens use: the phone's own player, or the PC's while the music plays there ([Devices.onPc]).
 * The notification, the car and the widgets always run the phone's own player.
 */
@OptIn(FlowPreview::class)
object Controls {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** What the screens show: the phone's playing, or the PC's. */
    val now: StateFlow<Now> = combine(Engine.now, Devices.onPc, Devices.pc, Devices.problem) { here, onPc, pc, problem ->
        if (onPc) Devices.pcNow(pc ?: DeviceState(), problem ?: here.problem) else if (problem != null) here.copy(problem = problem) else here
    }.stateIn(scope, SharingStarted.Eagerly, Now())

    private val onPc get() = Devices.onPc.value
    private fun send(what: String, value: Double? = null, to: Int? = null, queue: LinkQueue? = null, items: List<LinkSong>? = null, shuffle: Boolean? = null) =
        Devices.send(LinkCommand(what, value, to, queue, items, shuffle))
    private fun link(songs: List<Song>) = songs.map { LinkSong.of(it, MusicApp.prefs.musicFolder) }
    private val start get() = Devices.pc.value?.queueStart ?: 0

    fun clearProblem() { Engine.clearProblem(); Devices.clearProblem() }

    fun position(): Long = if (onPc) Devices.pcPosition() else Engine.player.currentPosition
    fun duration(): Long =
        if (onPc) ((Devices.pc.value?.duration ?: 0.0) * 1000).toLong()
        else Engine.player.duration.takeIf { it > 0 } ?: ((Engine.now.value.song?.seconds ?: 0.0) * 1000).toLong()

    fun seekTo(ms: Long) = if (onPc) send("seek", ms / 1000.0) else Engine.seekTo(ms)
    fun toggle() = if (onPc) send(if (now.value.playing) "pause" else "play") else Engine.toggle()
    fun next() = if (onPc) send("next") else Engine.next()
    fun previous() = if (onPc) send("previous") else Engine.previous()
    fun toggleShuffle() = if (onPc) send("shuffle") else Engine.toggleShuffle()
    fun cycleRepeat() = if (onPc) send("repeat") else Engine.cycleRepeat()
    fun playList(songs: List<Song>, start: Int = 0, shuffle: Boolean? = null) {
        if (songs.isEmpty()) return
        if (onPc) send("load", queue = LinkQueue(link(songs), start.coerceIn(songs.indices), 0.0, true), shuffle = shuffle) else Engine.playList(songs, start, shuffle)
    }
    fun playNext(songs: List<Song>) = if (onPc) send("add", 1.0, items = link(songs)) else Engine.playNext(songs)
    fun addToQueue(songs: List<Song>) = if (onPc) send("add", 0.0, items = link(songs)) else Engine.addToQueue(songs)
    fun startRadio(seed: Song) = if (onPc) send("radio", items = link(listOf(seed))) else Engine.startRadio(seed)
    fun playAt(i: Int) = if (onPc) send("playAt", to = start + i) else Engine.playAt(i)
    fun removeFromQueue(i: Int) = if (onPc) send("remove", to = start + i) else Engine.removeFromQueue(i)
    fun moveInQueue(from: Int, to: Int) = if (onPc) send("move", (start + from).toDouble(), start + to) else Engine.moveInQueue(from, to)
    fun clearQueue() = if (onPc) send("clear") else Engine.clearQueue()
    fun sleepIn(minutes: Int, fadeSeconds: Int = 10) = if (onPc) send("sleep", minutes.toDouble(), fadeSeconds) else Engine.sleepIn(minutes, fadeSeconds)
    fun sleepAtEndOfSong() = if (onPc) send("sleep", -1.0) else Engine.sleepAtEndOfSong()
    fun cancelSleep() = if (onPc) send("sleep", 0.0) else Engine.cancelSleep()
}
