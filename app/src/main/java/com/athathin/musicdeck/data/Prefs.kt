package com.athathin.musicdeck.data

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** The app's settings (SharedPreferences "musicdeck"); [changed] ticks when one changes. */
class Prefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("musicdeck", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _changed = MutableStateFlow(0L)
    val changed: StateFlow<Long> = _changed
    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        p.edit().apply(block).apply()
        _changed.value = System.nanoTime()
    }

    /** Where the songs are (the phone's Music folder unless changed); playlists live in its "Playlists" folder. */
    var musicFolder: File
        get() = p.getString("folder", null)?.let(::File) ?: Library.defaultFolder()
        set(v) = edit { putString("folder", v.absolutePath) }

    var eqOn: Boolean
        get() = p.getBoolean("eqOn", false)
        set(v) = edit { putBoolean("eqOn", v) }
    var eqPreset: String
        get() = p.getString("eqPreset", "Flat")!!
        set(v) = edit { putString("eqPreset", v) }
    /** dB for the ten bands (31 Hz … 16 kHz), the same as the PC's equalizer. */
    var eq: List<Double>
        get() = p.getString("eq", null)?.split(',')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 10 } ?: List(10) { 0.0 }
        set(v) = edit { putString("eq", v.joinToString(",")) }
    var bassBoost: Int
        get() = p.getInt("bass", 0)
        set(v) = edit { putInt("bass", v) }

    /** Streaming quality on Wi-Fi and on mobile data: "saver", "normal" or "best". */
    var streamWifi: String
        get() = p.getString("streamWifi", "best")!!
        set(v) = edit { putString("streamWifi", v) }
    /** How much of the played streams to keep for quick replays, in MB ("0": none). Takes effect at the next start. */
    var streamCacheMb: String
        get() = p.getString("streamCacheMb", "1024")!!
        set(v) = edit { putString("streamCacheMb", v) }
    var streamMobile: String
        get() = p.getString("streamMobile", "normal")!!
        set(v) = edit { putString("streamMobile", v) }
    /** Where the Stream page searches: "youtube", "soundcloud", "bandcamp" or "all". */
    var searchSource: String
        get() = p.getString("searchSource", "youtube")!!
        set(v) = edit { putString("searchSource", v) }
    /** Downloads: "best" (YouTube's Opus as .opus, about 130 kbps), "normal" (AAC 128 kbps) or "small" (AAC about 50 kbps). */
    var downloadQuality: String
        get() {
            // 0.2.1 made Best the default: a "normal" left from before (the old default) becomes it once
            if (!p.getBoolean("bestQualityOnce", false)) {
                if (p.getString("downloadQuality", "normal") == "normal") edit { putString("downloadQuality", "best") }
                edit { putBoolean("bestQualityOnce", true) }
            }
            return p.getString("downloadQuality", "best")!!
        }
        set(v) = edit { putString("downloadQuality", v) }

    /** Seconds songs fade into each other (0: off). */
    var crossfade: Int
        get() = p.getInt("crossfade", 0)
        set(v) = edit { putInt("crossfade", v) }
    /** Volume levelling: every song about as loud as the others. */
    var level: Boolean
        get() = p.getBoolean("level", true)
        set(v) = edit { putBoolean("level", v) }
    /** When the queue runs out, keep playing songs like the last one. */
    /** Playlists kept on this phone (their streamed songs save themselves): see Keeper. */
    var keptPlaylists: Set<String>
        get() = p.getStringSet("kept", emptySet())!!.toSet()
        set(v) = edit { putStringSet("kept", v.toSet()) }
    /** Kept playlists save on mobile data too (otherwise only on Wi-Fi). */
    var keepOnMobile: Boolean
        get() = p.getBoolean("keepOnMobile", false)
        set(v) = edit { putBoolean("keepOnMobile", v) }

    /** Shuffle favours favourites, holds back songs played lately and spreads artists out (same as the PC). */
    var smartShuffle: Boolean
        get() = p.getBoolean("smartShuffle", true)
        set(v) = edit { putBoolean("smartShuffle", v) }

    var radio: Boolean
        get() = p.getBoolean("radio", true)
        set(v) = edit { putBoolean("radio", v) }
    /** The lyric line being sung shown under the title in the car (Android Auto). */
    var carLyrics: Boolean
        get() = p.getBoolean("carLyrics", true)
        set(v) = edit { putBoolean("carLyrics", v) }
    /** The line being sung in the artist's place on the lock screen. */
    var lockLyrics: Boolean
        get() = p.getBoolean("lockLyrics", true)
        set(v) = edit { putBoolean("lockLyrics", v) }
    /** Songs "Check tags" doesn't ask about again (paths). */
    var tagCheckIgnored: Set<String>
        get() = p.getStringSet("tagCheckIgnored", emptySet())!!.toSet()
        set(v) = edit { putStringSet("tagCheckIgnored", v.toSet()) }

    // ---------- wake up to music (playback/Alarm) ----------
    var alarmOn: Boolean
        get() = p.getBoolean("alarmOn", false)
        set(v) = edit { putBoolean("alarmOn", v) }
    /** Minutes after midnight. */
    var alarmTime: Int
        get() = p.getInt("alarmTime", 7 * 60)
        set(v) = edit { putInt("alarmTime", v) }
    /** Days it rings, Monday = 1 … Sunday = 7 (none: once). */
    var alarmDays: Set<Int>
        get() = p.getStringSet("alarmDays", setOf("1", "2", "3", "4", "5"))!!.mapNotNull { it.toIntOrNull() }.toSet()
        set(v) = edit { putStringSet("alarmDays", v.map { it.toString() }.toSet()) }
    /** The playlist it plays ("": all your songs, shuffled). */
    var alarmList: String
        get() = p.getString("alarmList", "")!!
        set(v) = edit { putString("alarmList", v) }
    /** How long the music takes to get loud, in minutes. */
    var alarmRise: Int
        get() = p.getInt("alarmRise", 3)
        set(v) = edit { putInt("alarmRise", v) }
    /** The phone's media volume it rises to, in % of the most. */
    var alarmVolume: Int
        get() = p.getInt("alarmVolume", 60)
        set(v) = edit { putInt("alarmVolume", v) }

    /** How much later than their stamps a song's timed lyrics light up, in ms (− sooner), by `Lyrics.nameHash`. */
    fun lyricsDelay(key: String): Int = p.getInt("lyricsDelay:$key", 0)
    fun setLyricsDelay(key: String, ms: Int) = edit { if (ms == 0) remove("lyricsDelay:$key") else putInt("lyricsDelay:$key", ms) }
    /** Lyrics from LRCLIB for songs without any. */
    var lyricsOnline: Boolean
        get() = p.getBoolean("lyricsOnline", false)
        set(v) = edit { putBoolean("lyricsOnline", v) }

    /** The paired PC (phone link): its address, name and the token it gave. */
    /** Listening together: the phone plays this much earlier (+) or later (−) than measured, in ms (Bluetooth speakers lag). */
    var togetherNudgeMs: Int
        get() = p.getInt("togetherNudge", 0)
        set(v) = edit { putInt("togetherNudge", v) }

    var pcAddress: String
        get() = p.getString("pcAddress", "")!!
        set(v) = edit { putString("pcAddress", v) }
    var pcName: String
        get() = p.getString("pcName", "")!!
        set(v) = edit { putString("pcName", v) }
    var pcToken: String
        get() = p.getString("pcToken", "")!!
        set(v) = edit { putString("pcToken", v) }

    var sort: String
        get() = p.getString("sort", "artist")!!
        set(v) = edit { putString("sort", v) }

    /** The queue between starts: songs, which one, where in it. */
    var queue: List<Song>
        get() = runCatching { json.decodeFromString(ListSerializer(Song.serializer()), p.getString("queue", "[]")!!) }.getOrDefault(emptyList())
        set(v) { p.edit().putString("queue", json.encodeToString(ListSerializer(Song.serializer()), v)).apply() }
    var queueIndex: Int
        get() = p.getInt("queueIndex", 0)
        set(v) { p.edit().putInt("queueIndex", v).apply() }
    var position: Long
        get() = p.getLong("position", 0)
        set(v) { p.edit().putLong("position", v).apply() }

    var askedFiles: Boolean
        get() = p.getBoolean("askedFiles", false)
        set(v) = edit { putBoolean("askedFiles", v) }
}
