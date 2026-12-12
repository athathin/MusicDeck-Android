package com.athathin.musicdeck.data

import android.os.Build
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** One play: when, which song, how long it is. */
data class Play(val at: Long, val seconds: Double, val artist: String, val title: String, val album: String, val id: String, val device: String = "") {
    val key get() = "${artist.ifEmpty { "Unknown artist" }}|$title".lowercase()
    val onPc get() = device.startsWith("pc-")
}

/**
 * Every play, for the listening roundup: tab-separated lines in <music>/.musicdeck/history/<device>-<yyyy-MM>.tsv, the same
 * files the PC writes. Each device writes only its own; SyncDeck carries them over, so the roundup counts both.
 */
object History {
    lateinit var root: () -> File
    fun folder() = File(root(), ".musicdeck/history")

    var device = "phone-" + (Build.MODEL ?: "phone").filter { it.isLetterOrDigit() }.lowercase().ifEmpty { "phone" }

    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneId.of("UTC"))
    private val month = DateTimeFormatter.ofPattern("yyyy-MM").withZone(ZoneId.of("UTC"))

    private fun field(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    @Synchronized
    fun add(song: Song, at: Long = System.currentTimeMillis()) {
        runCatching {
            val dir = folder().apply { mkdirs() }
            val i = Instant.ofEpochMilli(at)
            val where = if (song.isStream) Streaming.link(song.streamId) else File(song.id).name
            File(dir, "$device-${month.format(i)}.tsv").appendText(
                listOf(stamp.format(i), Math.round(song.seconds).toString(), field(song.artist), field(song.title), field(song.album), field(where)).joinToString("\t") + "\n")
        }
    }

    /** All plays from every device in a year (local time). */
    fun read(year: Int, zone: ZoneId = ZoneId.systemDefault()): List<Play> {
        val files = folder().listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()
        val plays = ArrayList<Play>()
        for (f in files) {
            val y = f.nameWithoutExtension.takeLast(7).take(4).toIntOrNull() ?: continue
            if (y != year && !(y == year + 1 && f.nameWithoutExtension.endsWith("-01")) && !(y == year - 1 && f.nameWithoutExtension.endsWith("-12"))) continue
            runCatching {
                f.forEachLine { line ->
                    val p = line.split('\t')
                    if (p.size < 6) return@forEachLine
                    val at = runCatching { Instant.parse(p[0]).toEpochMilli() }.getOrNull() ?: return@forEachLine
                    if (ZonedDateTime.ofInstant(Instant.ofEpochMilli(at), zone).year != year) return@forEachLine
                    plays += Play(at, p[1].toDoubleOrNull() ?: 0.0, p[2], p[3], p[4], p[5])
                }
            }
        }
        return plays
    }

    /** Every play since [fromMs] (null: all), from every device. */
    fun since(fromMs: Long?): List<Play> {
        val firstMonth = fromMs?.let { month.format(Instant.ofEpochMilli(it - 86_400_000L)) }
        val plays = ArrayList<Play>()
        for (f in folder().listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()) {
            val name = f.nameWithoutExtension
            if (name.length < 9 || (firstMonth != null && name.takeLast(7) < firstMonth)) continue
            val device = name.dropLast(8)
            runCatching {
                f.forEachLine { line ->
                    val p = line.split('	')
                    if (p.size < 6) return@forEachLine
                    val at = runCatching { Instant.parse(p[0]).toEpochMilli() }.getOrNull() ?: return@forEachLine
                    if (fromMs != null && at < fromMs) return@forEachLine
                    plays += Play(at, p[1].toDoubleOrNull() ?: 0.0, p[2], p[3], p[4], p[5], device)
                }
            }
        }
        return plays
    }

    /** The years with plays, newest first. */
    fun years(): List<Int> = folder().listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()
        .mapNotNull { it.nameWithoutExtension.takeLast(7).take(4).toIntOrNull() }.filter { it > 2000 }.distinct().sortedDescending()
}

/** Listening over a stretch of time (the statistics page): totals, top songs and artists, each week, phone and PC. */
data class Listening(
    val plays: Int, val minutes: Double, val songs: Int, val artists: Int,
    val topSongs: List<Triple<String, String, Int>>, val topArtists: List<Triple<String, Int, Double>>,
    /** The last 12 weeks (Monday first), oldest first: the week's Monday and its minutes. */
    val weeks: List<Pair<java.time.LocalDate, Double>>,
    val phoneMinutes: Double, val pcMinutes: Double,
    /** Days in a row with music, up to today (or yesterday, if nothing yet today). */
    val streak: Int,
) {
    companion object {
        const val WEEKS = 12

        /** Where the last [WEEKS] weeks start (a Monday, local time). */
        fun weeksFrom(today: java.time.LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
            today.with(java.time.DayOfWeek.MONDAY).minusWeeks((WEEKS - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()

        /** [all] holds every play since min([fromMs], [weeksFrom]); the totals count those since [fromMs] (null: all). */
        fun of(all: List<Play>, fromMs: Long?, today: java.time.LocalDate, zone: ZoneId = ZoneId.systemDefault()): Listening {
            val plays = if (fromMs == null) all else all.filter { it.at >= fromMs }
            val songs = plays.groupBy { it.key }.map { (_, g) -> Triple(g.last().title, g.last().artist.ifEmpty { "Unknown artist" }, g.size) }
                .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first.lowercase() })
            val artists = plays.groupBy { it.artist.ifEmpty { "Unknown artist" }.lowercase() }
                .map { (_, g) -> Triple(g.first().artist.ifEmpty { "Unknown artist" }, g.size, g.sumOf { it.seconds } / 60) }
                .sortedWith(compareByDescending<Triple<String, Int, Double>> { it.second }.thenBy { it.first.lowercase() })
            val firstMonday = today.with(java.time.DayOfWeek.MONDAY).minusWeeks((WEEKS - 1).toLong())
            val weeks = DoubleArray(WEEKS)
            val days = HashSet<java.time.LocalDate>()
            for (p in all) {
                val d = Instant.ofEpochMilli(p.at).atZone(zone).toLocalDate()
                days += d
                val w = java.time.temporal.ChronoUnit.WEEKS.between(firstMonday, d.with(java.time.DayOfWeek.MONDAY)).toInt()
                if (w in 0 until WEEKS) weeks[w] += p.seconds / 60
            }
            var streak = 0
            var day = if (today in days) today else today.minusDays(1)
            while (day in days) { streak++; day = day.minusDays(1) }
            return Listening(plays.size, plays.sumOf { it.seconds } / 60, songs.size, artists.count { it.first != "Unknown artist" },
                songs.take(10), artists.take(10), (0 until WEEKS).map { firstMonday.plusWeeks(it.toLong()) to weeks[it] },
                plays.filter { !it.onPc }.sumOf { it.seconds } / 60, plays.filter { it.onPc }.sumOf { it.seconds } / 60, streak)
        }
    }
}

/** A year in numbers. */
data class Roundup(
    val year: Int, val plays: Int, val minutes: Double, val songs: Int, val artists: Int,
    val topSongs: List<Triple<String, String, Int>>, val topArtists: List<Triple<String, Int, Double>>,
    val minutesByMonth: DoubleArray, val busiestHour: Int, val busiestDay: Pair<java.time.LocalDate, Int>?,
) {
    companion object {
        fun of(year: Int, plays: List<Play>, zone: ZoneId = ZoneId.systemDefault()): Roundup {
            val songs = plays.groupBy { it.key }.map { (_, g) -> Triple(g.last().title, g.last().artist.ifEmpty { "Unknown artist" }, g.size) }
                .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first })
            val artists = plays.groupBy { it.artist.ifEmpty { "Unknown artist" }.lowercase() }
                .map { (_, g) -> Triple(g.first().artist.ifEmpty { "Unknown artist" }, g.size, g.sumOf { it.seconds } / 60) }
                .sortedByDescending { it.second }
            val months = DoubleArray(12)
            val hours = IntArray(24)
            for (p in plays) {
                val t = ZonedDateTime.ofInstant(Instant.ofEpochMilli(p.at), zone)
                months[t.monthValue - 1] += p.seconds / 60
                hours[t.hour]++
            }
            val day = plays.groupBy { ZonedDateTime.ofInstant(Instant.ofEpochMilli(it.at), zone).toLocalDate() }
                .map { it.key to it.value.size }.maxByOrNull { it.second }
            return Roundup(year, plays.size, plays.sumOf { it.seconds } / 60, songs.size, artists.count { it.first != "Unknown artist" },
                songs.take(10), artists.take(5), months, if (plays.isEmpty()) -1 else hours.indices.maxBy { hours[it] }, day)
        }
    }
}
