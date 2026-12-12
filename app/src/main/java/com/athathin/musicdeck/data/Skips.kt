package com.athathin.musicdeck.data

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Songs skipped early: Next pressed before the song counted as played (half of it, or 30 seconds). Each device writes its
 * own `<music>/.musicdeck/skips/<device>.tsv` (time, artist, title, id), the same files as the PC's `Skips.cs`; SyncDeck
 * carries them over. Statistics lists the most skipped; smart shuffle plays them later.
 */
object Skips {
    data class Skip(val at: Long, val key: String, val artist: String, val title: String)

    var root: () -> File = { Playlists.root() }
    fun folder() = File(root(), ".musicdeck/skips")

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneId.of("UTC"))
    private var read: Pair<Triple<Long, Int, Long>, List<Skip>>? = null

    private fun field(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    @Synchronized
    fun add(song: Song, at: Long = System.currentTimeMillis()) {
        runCatching {
            val dir = folder().apply { mkdirs() }
            File(dir, History.device + ".tsv").appendText(listOf(stamp.format(Instant.ofEpochMilli(at)), field(song.artist), field(song.title),
                field(if (song.isStream) song.id else File(song.id).name)).joinToString("\t") + "\n")
            read = null
        }
    }

    /** Every skip from every device (read again when a file changes). */
    @Synchronized
    fun all(): List<Skip> {
        val newest = folderStamp(folder(), ".tsv")
        read?.let { if (it.first == newest) return it.second }
        val files = folder().listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()
        val list = ArrayList<Skip>()
        for (f in files) runCatching {
            f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size >= 3) runCatching { list.add(Skip(Instant.parse(p[0]).toEpochMilli(), nameKeyOf(p[1], p[2]), p[1], p[2])) }
            }
        }
        read = newest to list
        return list
    }

    /** How often each song ([Song.nameKey]) was skipped since then. */
    fun counts(sinceMs: Long): Map<String, Int> = all().filter { it.at >= sinceMs }.groupingBy { it.key }.eachCount()

    /** The most skipped songs since then (or ever: null), most first: artist, title, skips. */
    fun top(sinceMs: Long?, count: Int = 10): List<Triple<String, String, Int>> =
        all().filter { sinceMs == null || it.at >= sinceMs }.groupBy { it.key }
            .map { (_, g) -> Triple(g.last().artist, g.last().title, g.size) }
            .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first }).take(count)
}
