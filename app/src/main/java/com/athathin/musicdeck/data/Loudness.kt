package com.athathin.musicdeck.data

import java.io.File
import kotlin.math.pow

/**
 * Songs' loudness as the PC measured it (EBU R128 style), from <music>/.musicdeck/loudness.tsv, which SyncDeck brings over:
 * relative path, size, LUFS, peak. A measured song plays at the right volume from its first second; others (and streams)
 * are levelled as they play. Same target and limits as the PC.
 */
object Loudness {
    const val TARGET_LUFS = -14.0   // Spotify's default ("Normal") level, same as the PC
    private const val MAX_UP_DB = 9.0
    private const val MAX_DOWN_DB = -12.0
    private const val PEAK_ROOM = 0.98

    lateinit var root: () -> File
    private var entries: Map<String, Triple<Long, Double, Double>> = emptyMap()
    private var loadedStamp = -1L
    private var loadedFrom = ""

    fun fileIn(music: File) = File(music, ".musicdeck/loudness.tsv")

    /** Gain to bring a song to the target: never more than +9 / -12 dB, never raising peaks above 0.98. */
    fun gain(lufs: Double, peak: Double): Double {
        if (lufs.isNaN() || lufs.isInfinite()) return 1.0
        val db = (TARGET_LUFS - lufs).coerceIn(MAX_DOWN_DB, MAX_UP_DB)
        var g = 10.0.pow(db / 20)
        if (g > 1 && peak > 0) g = maxOf(1.0, minOf(g, PEAK_ROOM / peak))
        return g
    }

    /** The gain for one of your songs, or null when the PC hasn't measured it (or it has changed since). */
    @Synchronized
    fun gainFor(song: Song): Double? {
        if (song.isStream || !::root.isInitialized) return null
        val music = root()
        load(music)
        val base = music.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val f = File(song.id)
        val rel = runCatching { f.canonicalPath }.getOrNull()?.takeIf { it.startsWith(base) }?.removePrefix(base)?.replace(File.separatorChar, '/') ?: return null
        val e = entries[rel.lowercase()] ?: return null
        return if (f.length() == e.first) gain(e.second, e.third) else null
    }

    private fun load(music: File) {
        val file = fileIn(music)
        val stamp = if (file.exists()) file.lastModified() else 0L
        if (stamp == loadedStamp && loadedFrom == music.path) return
        loadedStamp = stamp
        loadedFrom = music.path
        entries = if (stamp == 0L) emptyMap() else parse(runCatching { file.readText() }.getOrDefault(""))
    }

    fun parse(text: String): Map<String, Triple<Long, Double, Double>> {
        val map = HashMap<String, Triple<Long, Double, Double>>()
        for (line in text.lineSequence()) {
            if (line.startsWith("#")) continue
            val p = line.split('\t')
            if (p.size < 4) continue
            val size = p[1].toLongOrNull() ?: continue
            val lufs = p[2].toDoubleOrNull() ?: continue
            val peak = p[3].toDoubleOrNull() ?: continue
            map[p[0].lowercase()] = Triple(size, lufs, peak)
        }
        return map
    }
}
