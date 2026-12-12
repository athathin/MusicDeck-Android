package com.athathin.musicdeck.data

import java.io.File
import java.io.RandomAccessFile

/** A song's lyrics: timed lines (LRC "[mm:ss.xx]") scroll along with the song; untimed ones are just shown. */
data class LyricsText(val timed: Boolean, val lines: List<Pair<Long, String>>, val source: String) {
    /** The line being sung at [ms] (timed lyrics), or -1. */
    fun lineAt(ms: Long): Int {
        if (!timed) return -1
        var found = -1
        for (i in lines.indices) if (lines[i].first <= ms) found = i else break
        return found
    }
}

/**
 * Lyrics from a .lrc file next to the song, or stored in its tags (ID3 USLT); with "Look up lyrics online" on, from LRCLIB
 * (lrclib.net, free, no account): only the artist, title and length are sent, and answers are kept (one look-up a song).
 */
object Lyrics {
    /** Where LRCLIB's answers are kept (set at start: the app's files). */
    var cacheDir: File? = null

    /** The music folder (set at start): lyrics written for streamed songs go in <music>/.musicdeck/lyrics, shared with the PC. */
    var musicRoot: (() -> File)? = null

    /** The same name as the PC's for a song: its artist and title, hashed. */
    fun nameHash(song: Song): String =
        java.security.MessageDigest.getInstance("SHA-1").digest("${song.artistOrUnknown.lowercase()}|${song.title.lowercase()}".toByteArray())
            .joinToString("") { "%02X".format(it) }.take(16)

    fun sharedFile(song: Song): File? = musicRoot?.invoke()?.let { File(File(File(it, ".musicdeck"), "lyrics"), nameHash(song) + ".lrc") }

    /** Where lyrics written for this song go: an .lrc next to your own song, else the shared folder. */
    fun saveFile(song: Song): File? = if (song.isStream) sharedFile(song) else File(song.id.substringBeforeLast('.') + ".lrc")

    /** Saves lyrics written (and maybe timed) in MusicDeck; false when it couldn't. */
    fun save(song: Song, lrc: String): Boolean = try {
        val f = saveFile(song) ?: throw java.io.IOException("no music folder")
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".pending-" + f.name)
        tmp.writeText(lrc)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        LyricsIndex.forget()
        f.exists()
    } catch (e: Exception) { false }

    /** LRC text: "[mm:ss.xx]line" for timed lines (time null: none). */
    fun toLrc(song: Song, lines: List<Pair<Long?, String>>): String = buildString {
        if (song.artist.isNotEmpty()) append("[ar:").append(song.artist).append("]\n")
        append("[ti:").append(song.title).append("]\n[re:MusicDeck]\n")
        for ((at, text) in lines) {
            if (at != null) append("[%02d:%02d.%02d]".format(at / 60000, (at / 1000) % 60, (at % 1000) / 10))
            append(text).append('\n')
        }
    }

    /**
     * Lyrics from LRCLIB (null: none there, or no internet). The closest length wins (another length is another version:
     * timings would be off); timed beats untimed. A song with none is asked again after a week. Blocks.
     */
    fun online(song: Song): LyricsText? {
        if (song.title.isEmpty() || song.artist.isEmpty()) return null
        val dir = cacheDir ?: return null
        val hash = nameHash(song)
        // "lyrics3": answers kept before versions were told apart are asked again
        for (old in listOf("lyrics", "lyrics2")) File(dir, old).takeIf { it.isDirectory }?.deleteRecursively()
        val cache = File(File(dir, "lyrics3"), "$hash.lrc")
        return try {
            if (cache.exists()) {
                val kept = cache.readText()
                if (kept.isNotEmpty()) return parse(kept, "LRCLIB")
                if (System.currentTimeMillis() - cache.lastModified() < 7 * 86_400_000L) return null
            }
            // a downloaded file's name can name another version than its tags (the tags were guessed): it's asked first
            val titles = titlesFor(song)
            val found = titles.flatMap { search(song.artist, it) }
            val best = choose(found, song.seconds, isSpeedVariant(song.title), versionOf(titles.first()))
            cache.parentFile?.mkdirs()
            cache.writeText(best ?: "")
            if (best != null) LyricsIndex.forget()
            best?.let { parse(it, "LRCLIB") }
        } catch (e: Exception) {
            null
        }
    }

    private fun search(artist: String, title: String): List<Found> {
        val url = okhttp3.HttpUrl.Builder().scheme("https").host("lrclib.net").addPathSegments("api/search")
            .addQueryParameter("artist_name", artist).addQueryParameter("track_name", title).build()
        val body = Streaming.http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", "MusicDeck/1.0 (offline music player)").build())
            .execute().use { r -> if (!r.isSuccessful) throw java.io.IOException("LRCLIB said ${r.code}"); r.body?.string() ?: "[]" }
        val arr = kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
            Found(str("trackName") ?: "", str("syncedLyrics"), str("plainLyrics"), (o["duration"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0)
        }
    }

    /** One LRCLIB answer: its song name, timed and plain lyrics, length in seconds. */
    internal data class Found(val name: String, val synced: String?, val plain: String?, val duration: Double)

    private val noisePart = Regex("""\s*[(\[][^)\]]*\b(official|lyrics?|video|audio|visuali[sz]er|hd|4k|hq|feat\.?|ft\.|featuring)(?![\p{L}])[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val featTail = Regex("""\s+(feat\.?|ft\.|featuring)\s+[^(\[]*?(?=\s+-\s+|\s*[(\[]|$)""", RegexOption.IGNORE_CASE)
    private val versionWords = Regex("""\b(remix|mix|edit|version|live|acoustic|remaster(ed)?|instrumental|cover|vip|bootleg|flip|rework|demo|unplugged|extended)\b""", RegexOption.IGNORE_CASE)
    private val bracketed = Regex("""[(\[]([^)\]]*)[)\]]""")

    /** The titles to look a song up by: its own file's name first when that names it differently, then its tag title. Same as the PC. */
    fun titlesFor(song: Song): List<String> {
        val fromTag = searchTitle(song.title)
        if (song.isStream) return listOf(fromTag)
        // "Artist - Title.mp3" → the title part
        val fromName = searchTitle(Song.split(File(song.id).nameWithoutExtension).second)
        return if (fromName.length > 1 && !fromName.equals(fromTag, ignoreCase = true)) listOf(fromName, fromTag) else listOf(fromTag)
    }

    /** A title's version ("aero chord remix", "live", "" for the original): the bracketed or dashed parts naming one. */
    fun versionOf(title: String): String {
        val parts = bracketed.findAll(title).map { it.groupValues[1] }.toMutableList()
        val noBrackets = bracketed.replace(title, " ")
        noBrackets.split(" - ").drop(1).forEach(parts::add)
        return parts.filter { versionWords.containsMatchIn(it) }
            .flatMap { p -> p.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() } }
            .sorted().joinToString(" ")
    }

    private val variantWords = Regex("""slowed|sped\s*up|speed\s*up|nightcore|daycore""", RegexOption.IGNORE_CASE)
    private val variantPart = Regex("""\s*[(\[][^)\]]*(slowed|sped|speed|nightcore|daycore|reverb|\d+\s*hz|bass\s*boost)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)

    /** A slowed or sped-up version ("(slowed + reverb)", "nightcore"): the original's lyrics fit once stretched to its length. */
    fun isSpeedVariant(title: String) = variantWords.containsMatchIn(title)

    /** The title to look up: without "(slowed + reverb)", "(feat. …)", "(Lyric Video, Official)", "[HD]" and the like. Same as the PC. */
    fun searchTitle(title: String): String {
        val t = featTail.replace(noisePart.replace(variantPart.replace(title, ""), ""), "")
        return t.replace(Regex("""\s{2,}"""), " ").trim().trimEnd('-').trim().ifEmpty { title.trim() }
    }

    /**
     * LRCLIB's answers (synced, plain, length) → the lyrics for a song of [seconds]: the closest length wins (another
     * length is another version: timings would be off), timed beats untimed. For a slowed / sped-up version the timed
     * lyrics closest in speed win, stretched to its length. Same as the PC's `Lyrics.Choose`.
     */
    internal fun choose(results: List<Found>, seconds: Double, variant: Boolean, version: String = ""): String? {
        var best: String? = null
        var bestScore = Double.MAX_VALUE
        var bestScale = 1.0
        for ((name, synced, plain, duration) in results) {
            val text = synced ?: plain ?: continue
            val known = seconds > 0 && duration > 0
            var scale = 1.0
            val score: Double = if (synced != null && variant && known && seconds / duration in 0.6..1.6) {
                scale = seconds / duration
                kotlin.math.abs(kotlin.math.ln(scale)) * 10
            } else {
                val diff = if (known) kotlin.math.abs(duration - seconds) else 0.0
                diff + (if (synced != null) 0.0 else 30.0) + (if (synced != null && known && diff > 20) 100.0 else 0.0)
            }
            // another remix / live / acoustic version: its words come at other times, even at the same length
            val total = score + if (versionOf(name) != version) 50.0 else 0.0
            if (total < bestScore) { bestScore = total; best = text; bestScale = scale }
        }
        return best?.let { if (kotlin.math.abs(bestScale - 1) > 0.005) stretch(it, bestScale) else it }
    }

    /** LRC with every line time multiplied by [scale]. */
    internal fun stretch(lrc: String, scale: Double): String = stamp.replace(lrc) { m ->
        val (mm, ss, frac) = m.destructured
        val ms = (mm.toLong() * 60_000 + ss.toLong() * 1000 + (frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0)) * scale
        val t = Math.round(ms)
        "[%02d:%02d.%02d]".format(t / 60_000, t / 1000 % 60, t % 1000 / 10)
    }

    private val stamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val header = Regex("""^\[(ar|ti|al|by|offset|length|re|ve|au|#):[^\]]*]$""", RegexOption.IGNORE_CASE)
    /** The online lyrics kept for a song, if it was looked up before (no asking). */
    fun cached(song: Song): LyricsText? {
        val f = File(File(cacheDir ?: return null, "lyrics3"), nameHash(song) + ".lrc")
        return if (f.exists()) f.readText().takeIf { it.isNotEmpty() }?.let { parse(it, "LRCLIB") } else null
    }

    private val wordStamp = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    fun forSong(song: Song): LyricsText? {
        if (!song.isStream) {
            val lrc = File(song.id.substringBeforeLast('.') + ".lrc")
            if (lrc.exists()) return runCatching { parse(lrc.readText(), "the .lrc file next to the song") }.getOrNull()
        }
        // written in MusicDeck for a streamed song (here or on the PC: the folder is synced)
        sharedFile(song)?.takeIf { it.exists() }?.let { f -> runCatching { parse(f.readText(), "your own lyrics") }.getOrNull()?.let { return it } }
        if (song.isStream) return null
        if (song.id.endsWith(".mp3", true)) return runCatching { id3Lyrics(File(song.id))?.let { parse(it, "the song's tags") } }.getOrNull()
        return null
    }

    fun parse(text: String, source: String): LyricsText? {
        val timed = ArrayList<Pair<Long, String>>()
        val plain = ArrayList<Pair<Long, String>>()
        var offset = 0L
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val line = raw.trim()
            if (line.startsWith("[offset:", true)) {
                line.substring(8, line.length - 1).trim().toLongOrNull()?.let { offset = it }
                continue
            }
            if (header.matches(line)) continue
            val stamps = stamp.findAll(line).toList()
            if (stamps.isNotEmpty() && stamps[0].range.first == 0) {
                val words = wordStamp.replace(stamp.replace(line, ""), "").trim()
                for (m in stamps) {
                    val frac = m.groupValues[3].ifEmpty { "0" }
                    val fracMs = when (frac.length) { 1 -> frac.toInt() * 100; 2 -> frac.toInt() * 10; else -> frac.substring(0, 3).toInt() }
                    val at = m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + fracMs
                    timed += maxOf(0L, at - offset) to words
                }
            } else plain += 0L to line
        }
        if (timed.isNotEmpty()) return LyricsText(true, timed.sortedBy { it.first }, source)
        while (plain.isNotEmpty() && plain.last().second.isEmpty()) plain.removeAt(plain.size - 1)
        while (plain.isNotEmpty() && plain.first().second.isEmpty()) plain.removeAt(0)
        return if (plain.isNotEmpty()) LyricsText(false, plain, source) else null
    }

    /** The unsynchronised lyrics frame (USLT) of an MP3's ID3v2 tag. */
    fun id3Lyrics(file: File): String? = RandomAccessFile(file, "r").use { f ->
        val head = ByteArray(10)
        if (f.read(head) != 10 || head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) return null
        val version = head[3].toInt()
        if (version !in 3..4) return null
        val size = synchsafe(head, 6)
        if (size <= 0 || size > 64 * 1024 * 1024) return null
        val tag = ByteArray(size)
        f.readFully(tag)
        var p = 0
        if (head[5].toInt() and 0x40 != 0) p += if (version == 4) synchsafe(tag, 0) else (be(tag, 0) + 4)   // extended header
        while (p + 10 <= tag.size) {
            val id = String(tag, p, 4, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val len = if (version == 4) synchsafe(tag, p + 4) else be(tag, p + 4)
            if (len <= 0 || p + 10 + len > tag.size) break
            if (id == "USLT" && len > 4) {
                val body = tag.copyOfRange(p + 10, p + 10 + len)
                val enc = body[0].toInt()
                var i = 4   // encoding + three-letter language
                // skip the content descriptor (ends with one or two zero bytes)
                val wide = enc == 1 || enc == 2
                if (wide) { while (i + 1 < body.size && !(body[i] == 0.toByte() && body[i + 1] == 0.toByte())) i += 2; i += 2 }
                else { while (i < body.size && body[i] != 0.toByte()) i++; i++ }
                if (i >= body.size) return null
                val charset = when (enc) { 0 -> Charsets.ISO_8859_1; 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
                return String(body, i, body.size - i, charset).trimEnd('\u0000')
            }
            p += 10 + len
        }
        null
    }

    private fun synchsafe(b: ByteArray, o: Int) = ((b[o].toInt() and 0x7f) shl 21) or ((b[o + 1].toInt() and 0x7f) shl 14) or ((b[o + 2].toInt() and 0x7f) shl 7) or (b[o + 3].toInt() and 0x7f)
    private fun be(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)
}
