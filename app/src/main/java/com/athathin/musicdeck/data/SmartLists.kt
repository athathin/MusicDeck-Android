package com.athathin.musicdeck.data

import java.io.File

/** A smart playlist's rules; null / 0 / "" leaves a rule out. The same rules as the PC's `SmartRules`. */
data class SmartRules(
    val favorites: Boolean = false,
    /** Played in the last N days (on any device). */
    val playedWithinDays: Int? = null,
    /** Not played in the last N days (never played counts). */
    val notPlayedDays: Int? = null,
    val addedWithinDays: Int? = null,
    val minPlays: Int? = null,
    val maxPlays: Int? = null,
    val minSeconds: Int? = null,
    val maxSeconds: Int? = null,
    /** Artists (any of them, comma-separated, part of the name is enough). */
    val artist: String = "",
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    /** random (new each day), most, least, recent (played), added, artist, title. */
    val order: String = "random",
    /** At most this many songs (0: all). */
    val limit: Int = 0,
)

/**
 * Your own smart playlists: rules in `<music>/.musicdeck/smart/<name>.txt` ("key=value" lines), the same files as the PC's
 * `SmartLists.cs` (SyncDeck carries them). They fill themselves from your songs whenever they're shown; plays come from the
 * listening history, so plays on the PC count too.
 */
object SmartLists {
    var root: () -> File = { Playlists.root() }
    fun folder() = File(root(), ".musicdeck/smart")

    val ORDERS = listOf("random" to "Random (new each day)", "most" to "Most played first", "least" to "Least played first", "recent" to "Recently played first",
        "added" to "Recently added first", "artist" to "By artist", "title" to "By title")

    fun all(): List<Pair<String, SmartRules>> = runCatching {
        folder().listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().map { it.nameWithoutExtension to parse(it.readText()) }
    }.getOrDefault(emptyList()).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.first })

    /** Saves a list's rules (under a new name: the old file goes). */
    fun save(name: String, rules: SmartRules, oldName: String? = null) {
        val dir = folder().apply { mkdirs() }
        val f = File(dir, "$name.txt")
        val tmp = File(dir, "$name.txt.tmp")
        tmp.writeText(format(rules))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        if (oldName != null && oldName != name) delete(oldName)
    }

    fun delete(name: String) { File(folder(), "$name.txt").delete() }

    fun format(r: SmartRules): String {
        val lines = ArrayList<String>()
        fun add(key: String, v: Int?) { if (v != null) lines.add("$key=$v") }
        if (r.favorites) lines.add("favorites=1")
        add("playedWithinDays", r.playedWithinDays)
        add("notPlayedDays", r.notPlayedDays)
        add("addedWithinDays", r.addedWithinDays)
        add("minPlays", r.minPlays)
        add("maxPlays", r.maxPlays)
        add("minSeconds", r.minSeconds)
        add("maxSeconds", r.maxSeconds)
        if (r.artist.isNotBlank()) lines.add("artist=" + r.artist.trim().replace('\n', ' '))
        add("yearFrom", r.yearFrom)
        add("yearTo", r.yearTo)
        lines.add("order=" + r.order)
        if (r.limit > 0) lines.add("limit=${r.limit}")
        return lines.joinToString("\n") + "\n"
    }

    fun parse(text: String): SmartRules {
        val map = HashMap<String, String>()
        for (line in text.split('\n')) {
            val eq = line.indexOf('=')
            if (eq > 0) map[line.substring(0, eq).trim().lowercase()] = line.substring(eq + 1).trim()
        }
        fun int(key: String) = map[key.lowercase()]?.toIntOrNull()?.takeIf { it >= 0 }
        val order = map["order"] ?: "random"
        return SmartRules(
            favorites = map["favorites"] == "1",
            playedWithinDays = int("playedWithinDays"), notPlayedDays = int("notPlayedDays"), addedWithinDays = int("addedWithinDays"),
            minPlays = int("minPlays"), maxPlays = int("maxPlays"), minSeconds = int("minSeconds"), maxSeconds = int("maxSeconds"),
            artist = map["artist"] ?: "", yearFrom = int("yearFrom"), yearTo = int("yearTo"),
            order = if (ORDERS.any { it.first == order }) order else "random", limit = int("limit") ?: 0,
        )
    }

    private fun time(s: Int) = "%d:%02d".format(s / 60, s % 60)
    private fun days(d: Int) = when {
        d == 1 -> "day"
        d % 365 == 0 -> if (d == 365) "year" else "${d / 365} years"
        d % 7 == 0 && d < 70 -> if (d == 7) "week" else "${d / 7} weeks"
        else -> "$d days"
    }

    /** "Favourites · not played in 30 days · 50 songs at most" (shown under the list's name), the same words as the PC. */
    fun describe(r: SmartRules): String {
        val parts = ArrayList<String>()
        if (r.favorites) parts.add("favourites")
        if (r.artist.isNotBlank()) parts.add("by " + r.artist.trim())
        r.playedWithinDays?.let { parts.add("played in the last ${days(it)}") }
        r.notPlayedDays?.let { parts.add("not played in ${days(it)}") }
        r.addedWithinDays?.let { parts.add("added in the last ${days(it)}") }
        when {
            r.minPlays != null && r.maxPlays != null -> parts.add("${r.minPlays}–${r.maxPlays} plays")
            r.minPlays != null -> parts.add("${r.minPlays}+ plays")
            r.maxPlays != null -> parts.add(if (r.maxPlays == 0) "never played" else "at most ${r.maxPlays} plays")
        }
        r.minSeconds?.let { parts.add("over " + time(it)) }
        r.maxSeconds?.let { parts.add("under " + time(it)) }
        when {
            r.yearFrom != null && r.yearTo != null -> parts.add(if (r.yearFrom == r.yearTo) "from ${r.yearFrom}" else "${r.yearFrom}–${r.yearTo}")
            r.yearFrom != null -> parts.add("from ${r.yearFrom} on")
            r.yearTo != null -> parts.add("up to ${r.yearTo}")
        }
        if (r.limit > 0) parts.add("${r.limit} songs at most")
        if (parts.isEmpty()) parts.add("all your songs")
        return parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
    }

    data class Count(val plays: Int, val last: Long)

    /** Plays of each song ([Song.nameKey]) on every device, and when it was last played. */
    fun playCounts(plays: List<Play>): Map<String, Count> {
        val map = HashMap<String, Count>()
        for (p in plays) {
            val key = nameKeyOf(p.artist, p.title)
            val old = map[key]
            map[key] = Count((old?.plays ?: 0) + 1, maxOf(old?.last ?: 0L, p.at))
        }
        return map
    }

    private var plays: Pair<Triple<Long, Int, Long>, Map<String, Count>>? = null

    /** Every device's plays, read again only when a history file changes (the Playlists page asks often). */
    @Synchronized
    fun playCounts(): Map<String, Count> {
        val stamp = folderStamp(History.folder(), ".tsv")
        plays?.let { if (it.first == stamp) return it.second }
        return playCounts(runCatching { History.since(null) }.getOrDefault(emptyList())).also { plays = stamp to it }
    }

    /** The songs a list's rules pick, in its order. [Song.added] is in ms. */
    fun apply(name: String, r: SmartRules, songs: List<Song>, plays: Map<String, Count>, favorite: (Song) -> Boolean, nowMs: Long): List<Song> {
        val day = 86_400_000L
        val artists = r.artist.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        fun of(s: Song) = plays[s.nameKey] ?: Count(0, 0)
        val picked = songs.filter { s ->
            val p = of(s)
            when {
                r.favorites && !favorite(s) -> false
                artists.isNotEmpty() && artists.none { s.artist.contains(it, ignoreCase = true) } -> false
                r.playedWithinDays != null && (p.plays == 0 || p.last < nowMs - r.playedWithinDays * day) -> false
                r.notPlayedDays != null && p.plays > 0 && p.last >= nowMs - r.notPlayedDays * day -> false
                r.addedWithinDays != null && s.added < nowMs - r.addedWithinDays * day -> false
                r.minPlays != null && p.plays < r.minPlays -> false
                r.maxPlays != null && p.plays > r.maxPlays -> false
                r.minSeconds != null && s.seconds < r.minSeconds -> false
                r.maxSeconds != null && (s.seconds <= 0 || s.seconds > r.maxSeconds) -> false
                r.yearFrom != null && (s.year == 0 || s.year < r.yearFrom) -> false
                r.yearTo != null && (s.year == 0 || s.year > r.yearTo) -> false
                else -> true
            }
        }
        val ordered = when (r.order) {
            "most" -> picked.sortedWith(compareByDescending<Song> { of(it).plays }.thenByDescending { of(it).last })
            "least" -> picked.sortedWith(compareBy<Song> { of(it).plays }.thenBy { of(it).last })
            "recent" -> picked.sortedByDescending { of(it).last }
            "added" -> picked.sortedByDescending { it.added }
            "artist" -> picked.sortedWith(compareBy<Song, String>(String.CASE_INSENSITIVE_ORDER) { it.artistOrUnknown }.thenBy { it.album }.thenBy { it.track }.thenBy { it.title })
            "title" -> picked.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            else -> daily(picked, name, nowMs)
        }
        return if (r.limit > 0) ordered.take(r.limit) else ordered
    }

    /** A random order that stays the same all day (the list doesn't change each time it's shown). */
    private fun daily(songs: List<Song>, name: String, nowMs: Long): List<Song> {
        var seed = java.time.Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
        for (c in name) seed = seed * 31 + c.code
        return songs.sortedBy { it.id }.shuffled(kotlin.random.Random(seed))
    }
}
