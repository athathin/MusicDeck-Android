package com.athathin.musicdeck.data

import java.io.File

/**
 * Songs whose tags disagree with their file's name ("Artist - Title.mp3"): the name names another version (remix, live…)
 * or another artist. Wrong tags give wrong lyrics. The same check as the PC's `TagCheck.cs`.
 */
object TagCheck {
    data class Issue(val song: Song, val nameArtist: String, val nameTitle: String, val otherVersion: Boolean, val otherArtist: Boolean)

    fun find(songs: List<Song>, ignored: Set<String> = emptySet()): List<Issue> = songs.mapNotNull { song ->
        if (song.isStream || song.id in ignored) return@mapNotNull null
        val (artist, title) = Song.split(File(song.id).nameWithoutExtension)
        if (title.isEmpty()) return@mapNotNull null
        val nameVersion = Lyrics.versionOf(title)
        val otherVersion = nameVersion.isNotEmpty() && nameVersion != Lyrics.versionOf(song.title)
        val otherArtist = artist.isNotEmpty() && song.artist.isNotEmpty() && !related(artist, song.artist)
        if (otherVersion || otherArtist) Issue(song, artist, title, otherVersion, otherArtist) else null
    }.sortedWith(compareBy<Issue, String>(String.CASE_INSENSITIVE_ORDER) { it.song.artistOrUnknown }.thenBy { it.song.title })

    /** Two artist names for the same act: one holds the other, or they share a word (letters and digits only). */
    fun related(a: String, b: String): Boolean {
        fun clean(s: String) = s.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
        val x = clean(a)
        val y = clean(b)
        val xs = x.replace(" ", "")
        val ys = y.replace(" ", "")
        if (xs.isEmpty() || ys.isEmpty() || xs.contains(ys) || ys.contains(xs)) return true
        val words = x.split(' ').filter { it.length >= 3 }.toSet()
        return y.split(' ').any { it.length >= 3 && it in words }
    }

    /** The tags as the file's name says: its title, and its artist when that differs. */
    fun fixFor(issue: Issue) = TagEdit(
        title = if (issue.otherVersion) issue.nameTitle else null,
        artist = if (issue.otherArtist) issue.nameArtist else null,
    )
}
