package com.athathin.musicdeck.data

import java.io.File

/**
 * The same song saved more than once: own files with the same artist and title and about the same length (the PC's
 * `Duplicates.cs` finds the same groups). Keeping one deletes the others and points playlists at it.
 */
object Duplicates {
    /** How far apart in length two copies of one song may be (a different length is another version). */
    const val SAME_LENGTH_SECONDS = 10.0

    fun find(songs: List<Song>, size: (Song) -> Long = { File(it.id).length() }): List<List<Song>> {
        val groups = ArrayList<List<Song>>()
        for ((_, byName) in songs.filter { !it.isStream && it.title.isNotEmpty() }.groupBy { clean(it.artist) + "|" + clean(it.title) }) {
            // copies of about the same length belong together; a live or extended version of the same name doesn't
            val left = byName.sortedBy { it.seconds }.toMutableList()
            while (left.size > 1) {
                val first = left[0]
                val same = left.filter { first.seconds <= 0 || it.seconds <= 0 || kotlin.math.abs(it.seconds - first.seconds) <= SAME_LENGTH_SECONDS }
                if (same.size > 1) groups += same.sortedByDescending { quality(it, size(it)) }
                left.removeAll(same.toSet())
            }
        }
        return groups.sortedWith(compareBy({ it[0].artistOrUnknown.lowercase() }, { it[0].title.lowercase() }))
    }

    /** Artist or title without case, spaces or punctuation, so "Red Lips" and "red lips." match. */
    private fun clean(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Better copies first: a lossless file, then the higher bit rate. */
    fun quality(s: Song, size: Long): Double =
        (if (File(s.id).extension.lowercase() in setOf("flac", "wav", "aiff", "aif")) 1e6 else 0.0) + kbps(s, size)

    fun kbps(s: Song, size: Long): Int = if (s.seconds > 0 && size > 0) Math.round(size * 8 / s.seconds / 1000).toInt() else 0

    /**
     * Keeps [keep]: playlists naming the others name it instead, a lyrics file next to another copy comes along when it
     * has none, and the others are deleted. Returns the deleted paths (for the media scanner).
     */
    fun keep(keep: Song, others: List<Song>): List<String> {
        val drop = others.filter { it.id != keep.id && !it.isStream }
        val ids = drop.map { it.id }.toSet()
        for (list in Playlists.all().filter { p -> p.songs.any { it.id in ids } })
            Playlists.write(list.name, list.songs.map { if (it.id in ids) keep else it })
        val keptLrc = File(File(keep.id).parentFile, File(keep.id).nameWithoutExtension + ".lrc")
        val gone = ArrayList<String>()
        for (s in drop) {
            val f = File(s.id)
            val lrc = File(f.parentFile, f.nameWithoutExtension + ".lrc")
            runCatching { if (lrc.exists() && !keptLrc.exists()) lrc.copyTo(keptLrc) }
            if (lrc.exists()) lrc.delete()
            if (f.delete()) gone += f.path
        }
        return gone
    }
}
