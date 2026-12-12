package com.athathin.musicdeck.data

import kotlin.math.max
import kotlin.math.pow
import kotlin.random.Random

/**
 * Shuffling, the same as the PC's `Shuffler`. Plain: every order equally likely. Smarter (the default): favourites tend
 * to come earlier, songs played in the last few days tend to come later, and the same artist isn't played twice in a row
 * when there's another choice.
 */
object Shuffle {
    /** How much a song should be favoured: more for favourites, less when it was played recently. */
    /** Skips this many days back make a song come later. */
    const val SKIP_DAYS = 90

    fun weight(favorite: Boolean, lastPlayedMs: Long, nowMs: Long, skips: Int = 0): Double {
        var w = if (favorite) 1.6 else 1.0
        if (skips > 0) w *= max(0.3, 1 / (1 + 0.4 * skips))
        if (lastPlayedMs > 0) {
            val ago = nowMs - lastPlayedMs
            if (ago < 24 * 3600_000L) w *= 0.25 else if (ago < 3 * 24 * 3600_000L) w *= 0.6
        }
        return w
    }

    /** A weighted random order (Efraimidis–Spirakis keys), then artists spread out. */
    fun <T> smart(items: List<T>, weight: (T) -> Double, artist: (T) -> String, rng: Random = Random.Default): List<T> {
        if (items.size < 2) return items
        val list = items.map { it to (1 - rng.nextDouble()).pow(1 / max(0.01, weight(it))) }
            .sortedByDescending { it.second }.map { it.first }.toMutableList()
        spreadArtists(list, artist)
        return list
    }

    /**
     * Wherever a song follows one by the same (known) artist, the nearest later song by someone else moves up. When only
     * that artist is left, the song moves back instead, into the first gap between two songs by others.
     */
    fun <T> spreadArtists(list: MutableList<T>, artist: (T) -> String, keepFirst: Boolean = false) {
        fun norm(a: String) = a.trim().lowercase()
        var guard = list.size * 4
        var i = 1
        while (i < list.size && guard-- > 0) {
            val a = norm(artist(list[i]))
            if (a.isEmpty() || norm(artist(list[i - 1])) != a) { i++; continue }
            val j = (i + 1 until list.size).firstOrNull { norm(artist(list[it])) != a }
            if (j != null) {
                list.add(i, list.removeAt(j))
                i++
                continue
            }
            val p = ((if (keepFirst) 1 else 0) until i - 1).firstOrNull { k -> (k == 0 || norm(artist(list[k - 1])) != a) && norm(artist(list[k])) != a } ?: break
            list.add(p, list.removeAt(i))
            i = max(1, p)
        }
    }

    /** The songs after [first] (the one playing) shuffled, without [first]'s artist straight after it when smart. */
    fun after(first: Song?, rest: List<Song>, smart: Boolean): List<Song> {
        val shuffled = songs(rest, smart)
        if (first == null || !smart) return shuffled
        val all = (listOf(first) + shuffled).toMutableList()
        spreadArtists(all, { it.artist }, keepFirst = true)
        return all.drop(1)
    }

    /** Your songs shuffled the way Settings says: smarter (favourites, recent plays, artists) or plain. */
    fun songs(songs: List<Song>, smart: Boolean): List<Song> {
        if (!smart) return songs.shuffled()
        val now = System.currentTimeMillis()
        val favorites = Playlists.favoriteKeys()
        val skips = runCatching { Skips.counts(now - SKIP_DAYS * 86_400_000L) }.getOrDefault(emptyMap())
        return smart(songs, { weight(it.key in favorites, Stats.of(it).last, now, skips[it.nameKey] ?: 0) }, { it.artist })
    }
}
