package com.athathin.musicdeck.data

import android.content.Context
import android.database.ContentObserver
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * A song: a file (id = its path) or a stream (id "yt:<video id>", played from YouTube without being saved). The same ids
 * and "artist|title" keys as the PC app, so playlists and favorites mean the same songs on both.
 */
@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val track: Int = 0,
    val year: Int = 0,
    val seconds: Double = 0.0,
    val added: Long = 0,
) {
    val isStream get() = Streaming.isStreamId(id)
    /** A YouTube song's video id; the whole id ("sc:…", "bc:…", "sp:…") for the other sources; "" for files. */
    val streamId get() = if (id.startsWith(STREAM)) id.removePrefix(STREAM) else if (isStream) id else ""
    val isYouTube get() = id.startsWith(STREAM)
    /** "YouTube", "SoundCloud", "Bandcamp" or "Spotify" (streams only). */
    val sourceName get() = Streaming.sourceName(id)
    val key get() = if (isStream) id else nameKey
    /** Artist and title, for a stream too: finds your own copy of a YouTube song. */
    val nameKey get() = nameKeyOf(artist, title)
    val artistOrUnknown get() = artist.ifEmpty { "Unknown artist" }
    val albumOrUnknown get() = album.ifEmpty { "Unknown album" }
    val missing get() = !isStream && !File(id).exists()

    companion object {
        const val STREAM = "yt:"

        /** "Artist - Title" → (artist, title); no dash → ("", name). */
        fun split(name: String): Pair<String, String> {
            val dash = name.indexOf(" - ")
            return if (dash > 0) name.substring(0, dash).trim() to name.substring(dash + 3).trim() else "" to name.trim()
        }
    }
}

/** The songs in the music folder, from Android's media library (fast; it already read the tags). */
object Library {
    val EXTENSIONS = setOf("mp3", "flac", "m4a", "aac", "wav", "ogg", "opus", "wma", "mp4", "aiff", "aif", "3gp", "amr", "mka")

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs

    private var byNameOf: List<Song>? = null
    private var byNameMap: Map<String, Song> = emptyMap()

    /** Your songs by artist and title (the first of each), to find a song the PC or a stream names; kept until the list changes. */
    fun byName(): Map<String, Song> = synchronized(this) {
        val list = _songs.value
        if (list !== byNameOf) {
            byNameMap = buildMap { for (s in list) getOrPut(s.nameKey) { s } }
            byNameOf = list
        }
        byNameMap
    }
    private val byPath = HashMap<String, Song>()
    private var observer: ContentObserver? = null

    fun get(path: String): Song? = synchronized(byPath) { byPath[path] }

    fun defaultFolder(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)

    /** Reads the songs under the music folder from the media library. */
    fun load(context: Context, folder: File) {
        val root = folder.absolutePath.trimEnd('/') + "/"
        val found = ArrayList<Song>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.TRACK, MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.DISPLAY_NAME,
        )
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection,
                "${MediaStore.Audio.Media.DATA} LIKE ?", arrayOf("$root%"), null,
            )?.use { c ->
                val iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val iTrack = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val iYear = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val iAdded = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                while (c.moveToNext()) {
                    val path = c.getString(iData) ?: continue
                    if (path.substringAfterLast('.').lowercase() !in EXTENSIONS) continue
                    if (path.split('/').any { it.startsWith(".") }) continue
                    found += fromTags(
                        path = path,
                        title = c.getString(iTitle),
                        artist = c.getString(iArtist),
                        album = c.getString(iAlbum),
                        track = c.getInt(iTrack) % 1000,   // the media library adds the disc number in front (1002 = disc 1, track 2)
                        year = c.getInt(iYear),
                        seconds = c.getLong(iDur) / 1000.0,
                        added = c.getLong(iAdded) * 1000,
                        fileName = c.getString(iName) ?: File(path).name,
                    )
                }
            }
        }
        synchronized(byPath) {
            byPath.clear()
            found.forEach { byPath[it.id] = it }
        }
        _songs.value = found
    }

    /** Cleans what the media library says: no "<unknown>", no web addresses as album, "Artist - Title" file names split. */
    fun fromTags(path: String, title: String?, artist: String?, album: String?, track: Int, year: Int, seconds: Double, added: Long, fileName: String): Song {
        var t = title?.trim().orEmpty()
        var a = artist?.trim().orEmpty().let { if (it == "<unknown>" || it == MediaStore.UNKNOWN_STRING) "" else it }
        var al = album?.trim().orEmpty()
        if (al.contains("://") || al.startsWith("www.", true) || al.contains("youtube.com", true)) al = ""
        // the media library puts the folder's name as album when there's none: that's no album
        if (al == File(path).parentFile?.name) al = ""
        val base = fileName.substringBeforeLast('.')
        if (t.isEmpty() || t == base) {
            val (fa, ft) = Song.split(base)
            if (fa.isNotEmpty() && a.isEmpty()) { a = fa; t = ft } else if (t.isEmpty()) t = base
        }
        return Song(path, t, a, al, track, year, seconds, added)
    }

    /** Reads a song file that isn't in the media library (yet). */
    fun read(path: String): Song {
        val f = File(path)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            fromTags(
                path, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM), 0, 0,
                (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) / 1000.0, f.lastModified(), f.name,
            )
        } catch (e: Exception) {
            fromTags(path, null, null, null, 0, 0, 0.0, f.lastModified(), f.name)
        } finally {
            runCatching { r.release() }
        }
    }

    /** Reads again when the media library changes (new songs scanned, SyncDeck bringing some). */
    fun watch(context: Context, folder: () -> File) {
        if (observer != null) return
        val handler = Handler(Looper.getMainLooper())
        val reload = Runnable { Thread { load(context, folder()) }.start() }
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                handler.removeCallbacks(reload)
                handler.postDelayed(reload, 1500)
            }
        }
        context.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer!!)
    }

    /** Asks the media library to look at files it may have missed (copied in by an app that didn't tell it). */
    fun rescan(context: Context, folder: File) {
        val files = folder.walkTopDown().onEnter { !it.name.startsWith(".") }
            .filter { it.isFile && it.extension.lowercase() in EXTENSIONS }.map { it.absolutePath }.toList()
        if (files.isEmpty()) return
        android.media.MediaScannerConnection.scanFile(context, files.toTypedArray(), null, null)
    }


    /** The cover stored in a song file, or a cover.jpg/folder.jpg next to it. */
    fun cover(song: Song): ByteArray? {
        if (song.isStream) return null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(song.id)
            r.embeddedPicture?.let { return it }
        } catch (_: Exception) {
        } finally {
            runCatching { r.release() }
        }
        val dir = File(song.id).parentFile ?: return null
        for (name in listOf("cover.jpg", "folder.jpg", "cover.png", "front.jpg", "album.jpg")) {
            val f = File(dir, name)
            if (f.exists()) return runCatching { f.readBytes() }.getOrNull()
        }
        return null
    }
}

/** The [Song.nameKey] of a song known by its artist and title (history, skips). */
fun nameKeyOf(artist: String, title: String) = "$artist|$title".lowercase()

/** A folder's files of one kind as of now (newest change, how many, total size): a cache read from them is stale when this differs. */
internal fun folderStamp(dir: java.io.File, ext: String): Triple<Long, Int, Long> {
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(ext) }.orEmpty()
    return Triple(files.maxOfOrNull { it.lastModified() } ?: 0L, files.size, files.sumOf { it.length() })
}
