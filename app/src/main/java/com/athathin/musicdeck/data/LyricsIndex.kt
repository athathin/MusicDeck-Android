package com.athathin.musicdeck.data

import java.text.Normalizer

/**
 * Finds songs by a line of their lyrics: the .lrc files, lyrics in tags, your own written lyrics and the ones looked up
 * online before (nothing is asked online). Read once, again after songs or lyrics change. The same matching as the PC's.
 */
object LyricsIndex {
    /** A song, its lyric lines, and the same lines made [plain]. */
    private var entries: List<Triple<Song, List<String>, List<String>>>? = null
    private var builtFor: List<Song>? = null
    @Volatile private var version = 0
    private var builtVersion = -1

    fun forget() { version++ }

    private val marks = Regex("\\p{Mn}+")

    /** Lower case, accents and punctuation gone, single spaces: "Το Μέγεθος!" → "το μεγεθος". */
    fun plain(s: String): String {
        val sb = StringBuilder(s.length)
        var space = true
        for (c in marks.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")) {
            if (c.isLetterOrDigit()) { sb.append(c.lowercaseChar()); space = false }
            else if (!space) { sb.append(' '); space = true }
        }
        return sb.toString().trimEnd()
    }

    /** Songs with a line holding the words (at least 4 letters), and that line. Blocks the first time: call it off the main thread. */
    @Synchronized
    fun search(query: String, songs: List<Song>, max: Int = 50): List<Pair<Song, String>> {
        val q = plain(query)
        if (q.length < 4) return emptyList()
        if (entries == null || builtFor !== songs || builtVersion != version) {
            val v = version
            entries = songs.mapNotNull { song ->
                val text = runCatching { Lyrics.forSong(song) ?: Lyrics.cached(song) }.getOrNull() ?: return@mapNotNull null
                val lines = text.lines.map { it.second }.filter { it.isNotBlank() }
                if (lines.isEmpty()) null else Triple(song, lines, lines.map(::plain))
            }
            builtFor = songs
            builtVersion = v
        }
        return match(entries!!, q, max)
    }

    internal fun match(entries: List<Triple<Song, List<String>, List<String>>>, q: String, max: Int): List<Pair<Song, String>> {
        val found = ArrayList<Pair<Song, String>>()
        for ((song, lines, plain) in entries) {
            var hit = plain.indexOfFirst { it.contains(q) }
            // or across two lines: only words with a space between can be
            if (hit < 0 && ' ' in q) for (i in 0 until plain.size - 1) if ("${plain[i]} ${plain[i + 1]}".contains(q)) { hit = i; break }
            if (hit < 0) continue
            found.add(song to lines[hit])
            if (found.size >= max) break
        }
        return found
    }
}
