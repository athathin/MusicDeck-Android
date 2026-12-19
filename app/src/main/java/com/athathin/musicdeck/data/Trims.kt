package com.athathin.musicdeck.data

import java.io.File

/**
 * Where a song starts and stops playing (skips a long intro or outro), in ms ([endMs] null = its end), and how fast it plays:
 * [keepPitch] keeps its pitch, else the pitch goes with the speed (a slowed or sped-up version).
 */
data class Trim(val startMs: Long, val endMs: Long?, val speed: Double = 1.0, val keepPitch: Boolean = true) {
    val trimmed get() = startMs > 0 || endMs != null
    val sped get() = kotlin.math.abs(speed - 1) > 0.001
}

/**
 * Song trims in `<music>/.musicdeck/trims.tsv` (key, start ms, end ms or 0, then for another speed: the speed and 1 = pitch
 * kept / 0 = pitch with the speed), the same file as the PC's `Trims.cs`: a stream
 * by its id, a file by its path in the music folder. A saved copy without a trim of its own uses its stream's.
 */
object Trims {
    var root: () -> File = { Playlists.root() }
    private var map: Map<String, Trim> = emptyMap()
    private var readFrom: String? = null
    private var readStamp = 0L

    fun file(music: File = root()) = File(music, ".musicdeck/trims.tsv")

    fun keyOf(song: Song, music: File = root()): String? = if (song.isStream) song.id else SavedLinks.relative(music, song.id)

    @Synchronized
    fun forSong(song: Song, music: File = root()): Trim? {
        val m = load(music)
        keyOf(song, music)?.let { k -> m[k]?.let { return it } }
        return if (song.isStream) null else SavedLinks.streamFor(song.id, music)?.let { m[it] }
    }

    /** Keeps a trim (start 0 and no end removes it); the song's speed stays. */
    fun set(song: Song, startMs: Long, endMs: Long?, music: File = root()) =
        change(song, music) { it.copy(startMs = maxOf(0, startMs), endMs = endMs) }

    /** Plays the song at [speed] (1: as it is); its trim stays. */
    fun setSpeed(song: Song, speed: Double, keepPitch: Boolean, music: File = root()) =
        change(song, music) { it.copy(speed = Math.round(speed.coerceIn(0.5, 2.0) * 100) / 100.0, keepPitch = keepPitch) }

    @Synchronized
    private fun change(song: Song, music: File, how: (Trim) -> Trim) {
        val key = keyOf(song, music) ?: return
        val m = HashMap(load(music))
        val t = how(m[key] ?: forSong(song, music) ?: Trim(0, null))
        if (!t.trimmed && !t.sped) m.remove(key) else m[key] = t
        val f = file(music)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(m.entries.joinToString("") { (k, t) -> line(k, t) })
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        readFrom = null
    }

    private fun line(key: String, t: Trim): String {
        val speed = if (t.sped) "\t" + java.math.BigDecimal.valueOf(t.speed).stripTrailingZeros().toPlainString() + "\t" + (if (t.keepPitch) "1" else "0") else ""
        return "$key\t${t.startMs}\t${t.endMs ?: 0}$speed\n"
    }

    private fun load(music: File): Map<String, Trim> {
        val f = file(music)
        // the time and the size: two writes in the same clock tick still differ in size
        val stamp = if (f.exists()) f.lastModified() * 31 + f.length() else 0L
        if (readFrom == music.path && stamp == readStamp) return map
        val m = HashMap<String, Trim>()
        runCatching {
            if (f.exists()) for (line in f.readLines()) {
                val p = line.split('\t')
                if (p.size < 3 || p[0].isEmpty()) continue
                val start = p[1].toLongOrNull() ?: continue
                val end = p[2].toLongOrNull() ?: 0
                val speed = p.getOrNull(3)?.toDoubleOrNull()?.takeIf { it in 0.5..2.0 } ?: 1.0
                m[p[0]] = Trim(maxOf(0, start), end.takeIf { it > start }, speed, p.getOrNull(4) != "0")
            }
        }
        readFrom = music.path; readStamp = stamp; map = m
        return m
    }

    /** "1:05", "65", "1:05.5" → ms; "" → null; -1 when it can't be read. Same as the PC's trim window. */
    fun parse(text: String): Long? {
        val t = text.trim()
        if (t.isEmpty()) return null
        var seconds = 0.0
        for (p in t.split(':')) {
            val v = p.trim().toDoubleOrNull() ?: return -1
            if (v < 0) return -1
            seconds = seconds * 60 + v
        }
        return Math.round(seconds * 1000)
    }

    /** ms → "1:05" or "1:05.5". */
    fun show(ms: Long?): String {
        if (ms == null) return ""
        val tenths = Math.round(ms / 100.0)
        val s = tenths / 10
        val text = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        return if (tenths % 10 != 0L) "$text.${tenths % 10}" else text
    }
}
