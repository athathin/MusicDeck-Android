package com.athathin.musicdeck.data

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A playlist: an .m3u8 file in the music folder's Playlists folder (the PC app reads and writes the same files). */
data class Playlist(
    val name: String,
    val songs: List<Song>,
    val file: File? = null,
    val smart: Boolean = false,
    val note: String = "",
    /** The YouTube playlist this one follows (imported), or null. */
    val source: String? = null,
    /** The songs the followed playlist had at the last update (so removed ones aren't added again). */
    val seen: Set<String> = emptySet(),
    /** The folder it's grouped under ("" for none): a `#MUSICDECK-FOLDER:` line, the same as the PC writes. */
    val folder: String = "",
    /** One of your own smart playlists ([SmartLists]): its rules; null for the others. */
    val rules: SmartRules? = null,
)

object Playlists {
    const val FAVORITES = "Favorites"

    /** Bumped whenever a playlist file changes (the lists read again). */
    private val _changed = MutableStateFlow(0L)
    val changed: StateFlow<Long> = _changed

    lateinit var root: () -> File
    fun folder() = File(root(), "Playlists")
    private fun fileOf(name: String) = File(folder(), "$name.m3u8")

    fun touch() { _changed.value = System.nanoTime() }

    fun all(): List<Playlist> {
        val files = folder().listFiles { f -> f.isFile && f.extension.lowercase() in setOf("m3u8", "m3u") }.orEmpty()
        return files.mapNotNull { runCatching { read(it) }.getOrNull() }
            .sortedWith(compareBy<Playlist> { if (it.name == FAVORITES) 0 else 1 }.thenBy { it.name.lowercase() })
    }

    fun get(name: String): Playlist? = fileOf(name).takeIf { it.exists() }?.let { read(it) }

    /** Reads an .m3u8: "#EXTINF:seconds,Artist - Title" names the next entry; entries are paths (relative, either slash) or YouTube links. */
    fun read(file: File): Playlist {
        val dir = file.parentFile!!
        val songs = ArrayList<Song>()
        var extTitle: String? = null
        var extSeconds = 0.0
        var source: String? = null
        var folder = ""
        val seen = HashSet<String>()
        val charset = if (file.extension.equals("m3u", true)) Charsets.ISO_8859_1 else Charsets.UTF_8
        for (raw in file.readLines(charset)) {
            val line = raw.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:", true)) {
                val comma = line.indexOf(',')
                if (comma > 0) {
                    extSeconds = line.substring(8, comma).trim().toDoubleOrNull() ?: 0.0
                    extTitle = line.substring(comma + 1).trim()
                }
                continue
            }
            if (line.startsWith(SOURCE_TAG)) { source = line.removePrefix(SOURCE_TAG).trim().ifEmpty { null }; continue }
            if (line.startsWith(FOLDER_TAG)) { folder = line.removePrefix(FOLDER_TAG).trim(); continue }
            if (line.startsWith(SEEN_TAG)) { line.removePrefix(SEEN_TAG).split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach(seen::add); continue }
            if (line.startsWith("#")) continue
            val id = Streaming.songIdFromLink(line)
            if (id != null) {
                val (artist, title) = Song.split(extTitle ?: id)
                songs += Song(id, title, artist, seconds = maxOf(0.0, extSeconds))
            } else {
                val path = runCatching { File(dir, line.replace('\\', '/')).canonicalPath }.getOrNull()
                if (path != null) {
                    val known = Library.get(path)
                    songs += known ?: run {
                        val (artist, title) = Song.split(extTitle ?: File(path).nameWithoutExtension)
                        // not here (not synced yet, or a PC-only file): kept, shown as missing until it is; a saved copy
                        // that's gone plays its stream again
                        if (File(path).exists()) Library.read(path)
                        else SavedLinks.streamFor(path)?.let { Song(it, title, artist, seconds = maxOf(0.0, extSeconds)) }
                            ?: Song(path, title, artist, seconds = maxOf(0.0, extSeconds))
                    }
                }
            }
            extTitle = null
            extSeconds = 0.0
        }
        return Playlist(file.nameWithoutExtension, songs, file, source = source, seen = seen, folder = folder)
    }

    /** An imported playlist's YouTube link and the songs it had: lines players skip, the same as the PC writes. */
    const val SOURCE_TAG = "#MUSICDECK-SOURCE:"
    const val SEEN_TAG = "#MUSICDECK-SEEN:"
    /** The folder a playlist is grouped under (a line players skip). */
    const val FOLDER_TAG = "#MUSICDECK-FOLDER:"

    // (every change below reads and writes in one go, under the same lock: a download finishing while you edit puts its file into
    // the playlists on its own thread, and one of the two changes would be lost)

    /** Writes a playlist: paths relative to the Playlists folder with forward slashes, the same file the PC writes. */
    @Synchronized
    fun write(name: String, songs: List<Song>, follow: Pair<String, Collection<String>>? = null, folder: String? = null) {
        folder().mkdirs()
        val base = folder().canonicalFile
        val sb = StringBuilder("#EXTM3U\n")
        // an imported playlist keeps its link unless [follow] gives a new one ("" stops following), and its folder unless
        // [folder] gives one ("" takes it out)
        val before = if (follow == null || folder == null) fileOf(name).takeIf { it.exists() }?.let { runCatching { read(it) }.getOrNull() } else null
        val (source, seen) = follow ?: before?.let { (it.source ?: "") to it.seen } ?: ("" to emptySet())
        val inFolder = (folder ?: before?.folder ?: "").replace('\n', ' ').trim()
        if (inFolder.isNotEmpty()) sb.append(FOLDER_TAG).append(inFolder).append('\n')
        if (source.isNotEmpty()) {
            sb.append(SOURCE_TAG).append(source).append('\n')
            sb.append(SEEN_TAG).append(seen.joinToString(",")).append('\n')
        }
        for (s in songs) {
            val label = if (s.artist.isNotEmpty()) "${s.artist} - ${s.title}" else s.title
            sb.append("#EXTINF:").append(Math.round(s.seconds)).append(',').append(label.replace('\n', ' ')).append('\n')
            sb.append(if (s.isStream) Streaming.link(s.streamId) else relative(base, File(s.id))).append('\n')
        }
        val f = fileOf(name)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(sb.toString())
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        favorites = null
        touch()
    }

    /** The folders playlists are grouped under, by name. */
    fun folders(lists: List<Playlist> = all()): List<String> =
        lists.map { it.folder }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }

    /** Puts a playlist in a folder ("" takes it out). */
    @Synchronized
    fun setFolder(name: String, folder: String) { get(name)?.let { write(name, it.songs, folder = folder.trim()) } }

    /** Renames a folder ("" ungroups its playlists). */
    @Synchronized
    fun renameFolder(folder: String, newName: String) {
        for (p in all().filter { it.folder.equals(folder, true) }) write(p.name, p.songs, folder = newName.trim())
    }

    fun relative(base: File, target: File): String {
        val sep = File.separatorChar
        val from = base.canonicalPath.trimEnd(sep).split(sep)
        val to = runCatching { target.canonicalPath }.getOrElse { target.absoluteFile.normalize().path }.split(sep)
        var common = 0
        while (common < from.size && common < to.size && from[common] == to[common]) common++
        return (List(from.size - common) { ".." } + to.drop(common)).joinToString("/")
    }

    /** A streamed song was saved: every playlist with its YouTube link gets the file instead. */
    fun replaceStream(streamId: String, path: String) {
        val file by lazy { Library.get(path) ?: Library.read(path) }
        replace({ it.isStream && it.streamId == streamId }) { file }
    }

    /** Every playlist naming a song that [match] picks names [with] instead. */
    @Synchronized
    fun replace(match: (Song) -> Boolean, with: () -> Song) {
        for (list in all()) if (list.songs.any(match)) write(list.name, list.songs.map { if (match(it)) with() else it })
    }

    /** A free playlist name: [name], or with " 2", " 3"... after it. */
    fun freeName(name: String): String {
        var base = name.filter { it !in "\\/:*?\"<>|" }.trim().trimEnd('.').ifEmpty { "Playlist" }
        if (base.length > 70) base = base.take(70).trim()
        var free = base
        var n = 2
        while (exists(free)) free = "$base ${n++}"
        return free
    }

    /** Makes a playlist that follows a YouTube playlist; returns its name. Blocks. */
    fun import(link: String): String {
        val (title, songs) = Streaming.list(link)
        val name = freeName(title)
        write(name, songs, Streaming.listUrl(link)!! to songs.map { it.streamId })
        return name
    }

    /**
     * Brings an imported playlist up to date: songs new on YouTube are added at the end; songs taken off YouTube's list stay,
     * and songs you removed aren't added again. Returns how many were added. Blocks.
     */
    fun update(name: String): Int {
        val list = get(name) ?: return 0
        val source = list.source ?: return 0
        val songs = Streaming.list(source).second
        if (songs.isEmpty()) return 0
        val have = list.songs.filter { it.isStream }.map { it.streamId }.toSet()
        val names = list.songs.map { it.nameKey }.toSet()
        val added = songs.filter { it.streamId !in list.seen && it.streamId !in have && it.nameKey !in names }
        synchronized(this) {
            val current = get(name) ?: return 0
            write(name, current.songs + added, source to (current.seen + songs.map { it.streamId }))
        }
        return added.size
    }

    /** Updates every imported playlist (errors are skipped). Blocks. */
    fun updateAll(): Int = all().filter { it.source != null }.sumOf { runCatching { update(it.name) }.getOrDefault(0) }

    fun validName(name: String) = name.trim().let { it.isNotEmpty() && it.length <= 80 && it.none { c -> c in "\\/:*?\"<>|" } && !it.endsWith(".") }
    fun exists(name: String) = fileOf(name.trim()).exists()
    fun create(name: String, songs: List<Song> = emptyList()) = write(name.trim(), songs)
    @Synchronized
    fun add(name: String, songs: List<Song>) = write(name, (get(name)?.songs ?: emptyList()) + songs)

    @Synchronized
    fun removeAt(name: String, indexes: Collection<Int>) {
        val list = get(name)?.songs?.toMutableList() ?: return
        indexes.sortedDescending().forEach { if (it in list.indices) list.removeAt(it) }
        write(name, list)
    }

    @Synchronized
    fun move(name: String, from: Int, to: Int) {
        val list = get(name)?.songs?.toMutableList() ?: return
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from))
        write(name, list)
    }

    fun rename(name: String, newName: String) {
        fileOf(name).renameTo(fileOf(newName.trim()))
        favorites = null
        touch()
    }

    fun delete(name: String) {
        fileOf(name).delete()
        favorites = null
        touch()
    }

    // ---------- favorites: a playlist like the others, so the PC shares it ----------

    @Volatile private var favorites: Set<String>? = null

    fun favoriteKeys(): Set<String> = favorites ?: (runCatching { get(FAVORITES)?.songs?.map { it.key }?.toSet() }.getOrNull() ?: emptySet()).also { favorites = it }
    fun isFavorite(song: Song) = song.key in favoriteKeys()

    @Synchronized
    fun setFavorite(song: Song, on: Boolean) {
        val list = (get(FAVORITES)?.songs ?: emptyList()).filter { it.key != song.key }.toMutableList()
        if (on) list += song
        write(FAVORITES, list)
    }

    // ---------- smart lists ----------

    fun smart(songs: List<Song>): List<Playlist> {
        val now = System.currentTimeMillis()
        val monthAgo = now - 30L * 24 * 3600 * 1000
        val withStats = songs.map { it to Stats.of(it) }
        return listOf(
            Playlist("Most played", withStats.filter { it.second.plays > 0 }.sortedWith(compareByDescending<Pair<Song, Stats.Entry>> { it.second.plays }.thenByDescending { it.second.last }).take(50).map { it.first }, smart = true, note = "Your 50 most played songs"),
            Playlist("Recently added", songs.filter { it.added >= monthAgo }.sortedByDescending { it.added }, smart = true, note = "Added in the last 30 days"),
            Playlist("Recently played", recentlyPlayed(songs, withStats, now), smart = true, note = "The last 50 songs you played or streamed, here or on the PC"),
            Playlist("Not played in a while", withStats.filter { it.second.last < monthAgo }.sortedWith(compareBy<Pair<Song, Stats.Entry>> { it.second.last }.thenBy { it.first.artist }).map { it.first }, smart = true, note = "Never played, or not in 30 days"),
        ) + own(songs, now)
    }

    /**
     * The last [count] different songs played, newest first: own songs and streams alike, on this phone or the PC (the play
     * history both write). Own songs played before the history existed come from the play counts. Same as the PC's.
     */
    fun recentlyPlayed(songs: List<Song>, withStats: List<Pair<Song, Stats.Entry>>, now: Long, count: Int = 50): List<Song> {
        val byFile = HashMap<String, Song>()
        val byName = HashMap<String, Song>()
        for (song in songs) {
            byFile.putIfAbsent(File(song.id).name.lowercase(), song)
            byName.putIfAbsent(song.nameKey, song)
        }
        val picked = ArrayList<Pair<Song, Long>>()
        val seen = HashSet<String>()
        for (play in runCatching { History.since(now - 120L * 24 * 3600 * 1000) }.getOrDefault(emptyList()).sortedByDescending { it.at }) {
            val id = Streaming.songIdFromLink(play.id)
            val song = if (id != null) Song(id = id, title = play.title, artist = play.artist, album = play.album, seconds = play.seconds)
                else byFile[play.id.lowercase()] ?: byName[nameKeyOf(play.artist, play.title)]
            if (song == null || !seen.add(song.key)) continue
            picked += song to play.at
            if (picked.size >= count) break
        }
        if (picked.size < count)
            for ((song, stat) in withStats.filter { it.second.plays > 0 }.sortedByDescending { it.second.last }) {
                if (picked.size >= count) break
                if (seen.add(song.key)) picked += song to stat.last
            }
        return picked.sortedByDescending { it.second }.map { it.first }
    }

    /** Your own smart playlists, filled from your songs by their rules. */
    private fun own(songs: List<Song>, now: Long): List<Playlist> {
        val own = SmartLists.all()
        if (own.isEmpty()) return emptyList()
        val plays = SmartLists.playCounts()
        val favorites = favoriteKeys()
        return own.map { (name, rules) ->
            Playlist(name, SmartLists.apply(name, rules, songs, plays, { it.key in favorites }, now), smart = true, note = SmartLists.describe(rules), rules = rules)
        }
    }

    /** Watches the Playlists folder: the PC's changes arrive through SyncDeck. */
    private var watcher: android.os.FileObserver? = null

    fun watch() {
        watcher?.stopWatching()
        folder().mkdirs()
        @Suppress("DEPRECATION")
        watcher = object : android.os.FileObserver(folder().path, CLOSE_WRITE or MOVED_TO or MOVED_FROM or DELETE or CREATE) {
            override fun onEvent(event: Int, path: String?) {
                if (path != null && !path.endsWith(".tmp")) { favorites = null; touch() }
            }
        }.also { it.startWatching() }
    }
}

/** How often and when each song was played on this phone, under the song's key. */
object Stats {
    @Serializable
    data class Entry(val plays: Int = 0, val last: Long = 0)

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var file: File
    private var all: MutableMap<String, Entry> = HashMap()

    private val _changed = MutableStateFlow(0L)
    val changed: StateFlow<Long> = _changed

    fun init(context: Context) {
        file = File(context.filesDir, "stats.json")
        all = runCatching { json.decodeFromString<Map<String, Entry>>(file.readText()).toMutableMap() }.getOrElse { HashMap() }
    }

    @Synchronized
    fun of(song: Song): Entry = all[song.key] ?: Entry()

    @Synchronized
    fun played(song: Song) {
        val e = all[song.key] ?: Entry()
        all[song.key] = Entry(e.plays + 1, System.currentTimeMillis())
        runCatching {
            // whole or not at all: the app can be stopped at any moment
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString<Map<String, Entry>>(all.toMap()))
            tmp.renameTo(file)
        }
        _changed.value = System.nanoTime()
    }
}
