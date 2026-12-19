package com.athathin.musicdeck.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request

/**
 * Saving streamed songs into <music folder>/Downloads as "Artist - Title.opus" (Best: YouTube's Opus, repacked by [OggOpus])
 * or ".m4a" (AAC; SoundCloud, and the smaller qualities), both play here and on the PC once SyncDeck brings them there,
 * with title, artist and cover written in. Playlists with the YouTube link get the file instead.
 * One at a time, in the order asked. The same names and folder as the PC app's downloads.
 */
object Downloads {
    const val FOLDER = "Downloads"
    private const val PIECE = 1L shl 20

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val waiting = ArrayDeque<Song>()
    private var running = false

    /** What's happening to each stream id: "queued" or "40%"; gone when done. */
    private val _states = MutableStateFlow<Map<String, String>>(emptyMap())
    val states: StateFlow<Map<String, String>> = _states

    /** Saved and failed downloads, for the screen to tell. */
    private val _news = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val news: SharedFlow<String> = _news

    /** A song that couldn't be saved (its stream id): Keeper doesn't ask for it again while the app runs. */
    var onFailed: (String) -> Unit = {}

    private lateinit var app: Context
    private lateinit var root: () -> File
    private lateinit var quality: () -> String

    fun init(context: Context, musicFolder: () -> File, downloadQuality: () -> String) {
        app = context.applicationContext
        root = musicFolder
        quality = downloadQuality
    }

    fun folder() = File(root(), FOLDER)

    fun fileName(s: Song, extension: String? = null): String {
        var name = if (s.artist.isNotEmpty()) "${s.artist} - ${s.title}" else s.title
        name = name.replace(Regex("""[\\/:*?"<>|\x00-\x1f]"""), "_").trim().trimEnd('.')
        if (name.length > 120) name = name.take(120).trim()
        // Bandcamp's streams are MP3s (saved as they are); everything else is AAC
        return name.ifEmpty { s.streamId.replace(Regex("""[\\/:*?"<>|]"""), "_") } +
            (extension ?: if (s.id.startsWith(Streaming.BANDCAMP)) ".mp3" else ".m4a")
    }

    /** The saved file for a streamed song: the same artist and title in the library, or the file name downloads use. */
    fun fileFor(s: Song): String? =
        Library.songs.value.firstOrNull { !it.isStream && it.nameKey == s.nameKey }?.id
            ?: listOf(null, ".opus").map { File(folder(), fileName(s, it)) }.firstOrNull { it.exists() }?.path

    /** Queues streamed songs (ones saved or waiting already are skipped); returns how many were added. */
    @Synchronized
    fun add(songs: List<Song>): Int {
        var added = 0
        val states = _states.value.toMutableMap()
        for (s in songs) {
            if (!s.isStream || s.streamId in states) continue
            val done = fileFor(s)
            if (done != null) {
                if (SavedLinks.streamFor(done) != s.id) SavedLinks.add(done, s.id)
                scope.launch { runCatching { Playlists.replaceStream(s.streamId, done) } }
                continue
            }
            states[s.streamId] = "queued"
            waiting.addLast(s)
            added++
        }
        _states.value = states
        if (added > 0 && !running) {
            running = true
            scope.launch { work() }
        }
        return added
    }

    @Synchronized private fun next(): Song? = waiting.removeFirstOrNull().also { if (it == null) running = false }

    @Synchronized private fun state(id: String, value: String?) {
        _states.value = _states.value.toMutableMap().apply { if (value == null) remove(id) else put(id, value) }
    }

    private suspend fun work() {
        var saved = 0
        while (true) {
            val song = next() ?: break
            try {
                val path = save(song)
                state(song.streamId, null)
                SavedLinks.add(path, song.id)
                runCatching { Playlists.replaceStream(song.streamId, path) }
                saved++
                if (_states.value.isEmpty()) {
                    _news.tryEmit(if (saved == 1) "Saved ${song.title} to Music/Downloads" else "Saved $saved songs to Music/Downloads")
                    saved = 0
                }
            } catch (e: Exception) {
                state(song.streamId, null)
                onFailed(song.streamId)
                _news.tryEmit("Couldn't download ${song.title}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun save(song: Song): String {
        val dir = folder().apply { mkdirs() }
        val file = File(dir, fileName(song))
        // ".pending-": SyncDeck leaves files named so alone (a half-downloaded song isn't sent to the PC)
        val part = File(dir, ".pending-" + file.name)
        // a Spotify song: its match is what's saved (named and tagged like the Spotify song)
        val source = Spotify.match(song)
        if (!source.isStream) return source.id
        val soundCloud = source.id.startsWith(Streaming.SOUNDCLOUD)
        val best = source.isYouTube && quality() == "best"
        val url = when {
            soundCloud -> Sources.saveUrl(source.id)
            best -> Streaming.audioUrl(source.streamId, "best")
            else -> Streaming.audioUrl(source.streamId, if (quality() == "small") "dl-small" else "dl-normal")
        }
        val tags = { TagEdit(title = song.title, artist = song.artist, comment = Streaming.link(song.streamId), cover = cover(song) ?: cover(source)) }
        val opus = File(dir, fileName(song, ".opus"))
        val opusPart = File(dir, ".pending-" + opus.name)
        try {
            // SoundCloud comes in pieces (HLS): joined into one file
            if (soundCloud) Hls.save(url, part) { pct -> state(song.streamId, "$pct%") } else fetchAll(url, part, song.streamId)
            if (best && part.inputStream().use { OggOpus.isWebm(ByteArray(4).also { b -> it.read(b) }) }) {
                // Opus in a .webm: repacked as .opus, tagged as it's written
                try {
                    opusPart.writeBytes(OggOpus.fromWebm(part.readBytes(), tags()))
                    part.delete()
                    if (opus.exists()) opus.delete()
                    if (!opusPart.renameTo(opus)) throw IOException("Couldn't name the file.")
                    MediaScannerConnection.scanFile(app, arrayOf(opus.path), null, null)
                    return opus.path
                } catch (e: OggOpus.NotOpus) {
                    // a .webm this can't repack: the AAC one instead
                    opusPart.delete()
                    fetchAll(Streaming.audioUrl(source.streamId, "dl-normal"), part, song.streamId)
                }
            }
            // title, artist, the link and the cover: M4A (YouTube, SoundCloud) and MP3 (Bandcamp) alike
            runCatching { Tags.write(part, tags()) }
            if (file.exists()) file.delete()
            if (!part.renameTo(file)) throw IOException("Couldn't name the file.")
        } catch (e: Exception) {
            part.delete()
            opusPart.delete()
            Streaming.forget(source.streamId)
            throw e
        }
        // into Android's music library (the songs list picks it up from there)
        MediaScannerConnection.scanFile(app, arrayOf(file.path), null, null)
        return file.path
    }

    /** Downloads [url] into [file] a piece at a time, telling the song's progress. */
    private suspend fun fetchAll(url: String, file: File, id: String) {
        val length = length(url)
        file.outputStream().buffered(1 shl 16).use { out ->
            var done = 0L
            var last = -1
            while (done < length) {
                val data = fetch(url, done, minOf(done + PIECE, length) - 1)
                out.write(data)
                done += data.size
                val pct = (done * 100 / length).toInt()
                if (pct != last) { last = pct; state(id, "$pct%") }
            }
        }
    }

    private fun length(url: String): Long {
        val req = Request.Builder().url(url).header("Range", "bytes=0-0").header("User-Agent", Streaming.USER_AGENT).build()
        Streaming.http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("YouTube answered ${r.code}.")
            val range = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
            return range ?: r.body?.contentLength()?.takeIf { it > 0 } ?: throw IOException("YouTube didn't say how long the song is.")
        }
    }

    private suspend fun fetch(url: String, start: Long, end: Long): ByteArray {
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                val req = Request.Builder().url(url).header("Range", "bytes=$start-$end").header("User-Agent", Streaming.USER_AGENT).build()
                Streaming.http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("YouTube answered ${r.code}.")
                    val data = r.body?.bytes() ?: ByteArray(0)
                    if (data.isEmpty()) throw IOException("YouTube sent nothing.")
                    return data
                }
            } catch (e: IOException) {
                last = e
                delay(1000L * (attempt + 1))
            }
        }
        throw IOException("The download stopped: " + last?.message, last)
    }

    /** The song's picture as JPEG; a video's cropped to its middle square. */
    private fun cover(s: Song): ByteArray? = runCatching {
        val url = Streaming.coverUrl(s) ?: return null
        val bytes = Streaming.http.newCall(Request.Builder().url(url).build()).execute().use { it.body?.bytes() } ?: return null
        if (!s.isYouTube) return bytes
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val side = minOf(bmp.width, (bmp.height * 0.75).toInt())
        val square = Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
        ByteArrayOutputStream().also { square.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }.getOrNull()
}
