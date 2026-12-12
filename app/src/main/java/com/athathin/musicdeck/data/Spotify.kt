package com.athathin.musicdeck.data

import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Spotify playlists and albums, played in MusicDeck: the song list comes from Spotify's public player page (no account, up to
 * 100 songs), and each song plays from your own copy, else from its match on YouTube, found when it's first played and
 * remembered. Same as the PC app.
 */
object Spotify {
    private val json = Json { ignoreUnknownKeys = true }
    private val linkRe = Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?(?:embed/)?(playlist|album|track)/([A-Za-z0-9]{22})""", RegexOption.IGNORE_CASE)
    private val nextData = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)

    /** ("playlist" | "album" | "track", id) of a Spotify link, or null. */
    fun parse(link: String): Pair<String, String>? = linkRe.find(link.trim())?.let { it.groupValues[1].lowercase() to it.groupValues[2] }

    /** A playlist, album or track link: its name and songs ("sp:" ids). Blocks. */
    fun open(link: String): Pair<String, List<Song>> {
        var l = link.trim()
        if (l.contains("spotify.link/", true)) {
            // short share links lead to the real one
            l = Streaming.http.newCall(okhttp3.Request.Builder().url(if (l.contains("://")) l else "https://$l").header("User-Agent", Streaming.USER_AGENT).build())
                .execute().use { it.request.url.toString() }
        }
        val (kind, id) = parse(l) ?: throw IllegalArgumentException("That isn't a Spotify playlist, album or song link.")
        val html = Streaming.http.newCall(okhttp3.Request.Builder().url("https://open.spotify.com/embed/$kind/$id").header("User-Agent", Streaming.USER_AGENT).build())
            .execute().use { r -> if (!r.isSuccessful) throw java.io.IOException("Spotify answered ${r.code}."); r.body?.string().orEmpty() }
        return read(html)
    }

    private fun str(o: JsonObject?, name: String) = (o?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Reads the player page's data (tests feed it saved pages). */
    fun read(html: String): Pair<String, List<Song>> {
        val m = nextData.find(html) ?: throw java.io.IOException("Spotify's page has changed: MusicDeck couldn't read it.")
        val root = json.parseToJsonElement(m.groupValues[1]).jsonObject
        val entity = listOf("props", "pageProps", "state", "data", "entity").fold<String, JsonElement?>(root) { e, k -> (e as? JsonObject)?.get(k) } as? JsonObject
            ?: throw java.io.IOException("Spotify's page has changed: MusicDeck couldn't read it.")
        val title = str(entity, "name") ?: str(entity, "title") ?: ""
        val album = if (str(entity, "type") == "album") title else ""
        val list = entity["trackList"] as? JsonArray
        val songs = if (list != null) list.mapNotNull { track(it as? JsonObject, album) }.distinctBy { it.id } else listOfNotNull(track(entity, ""))
        return title to songs
    }

    private fun track(t: JsonObject?, album: String): Song? {
        val uri = str(t, "uri") ?: return null
        if (!uri.startsWith("spotify:track:")) return null
        val artists = (str(t, "subtitle") ?: "").replace('\u00a0', ' ')
        val first = artists.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
        val ms = (t?.get("duration") as? JsonPrimitive)?.doubleOrNull ?: 0.0
        return Song(Streaming.SPOTIFY + uri.removePrefix("spotify:track:"), str(t, "title") ?: str(t, "name") ?: "", first, album, seconds = ms / 1000, added = System.currentTimeMillis())
    }

    // ---------- playing a Spotify song from its match ----------

    private var matches: MutableMap<String, String>? = null
    private var file: File? = null

    /** Where matches are remembered (the app's files folder). */
    fun init(dir: File) { file = File(dir, "spotify-matches.json") }

    /**
     * What plays for a Spotify song: your own copy (same artist and title), else its match on YouTube (found once, then
     * remembered). Blocks.
     */
    fun match(song: Song): Song {
        if (!song.id.startsWith(Streaming.SPOTIFY)) return song
        Library.songs.value.firstOrNull { !it.isStream && it.nameKey == song.nameKey }?.let { return it }
        synchronized(this) { load()[song.id]?.let { stored -> return decode(stored, song) } }
        val found = Streaming.search("${song.artist} - ${bare(song.title)}", "youtube")
        val best = best(song, found) ?: throw java.io.IOException("Couldn't find \"${song.artist} - ${song.title}\" to play.")
        synchronized(this) {
            load()[song.id] = best.id + "\t" + best.seconds
            runCatching { file?.writeText(json.encodeToString(MapSerializer(String.serializer(), String.serializer()), load())) }
        }
        return best
    }

    private fun decode(stored: String, song: Song): Song {
        val parts = stored.split('\t')
        return Song(parts[0], song.title, song.artist, song.album, seconds = parts.getOrNull(1)?.toDoubleOrNull() ?: song.seconds)
    }

    private fun load(): MutableMap<String, String> = matches ?: runCatching {
        json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), file!!.readText()).toMutableMap()
    }.getOrElse { HashMap() }.also { matches = it }

    fun forgetMatch(id: String) = synchronized(this) {
        if (load().remove(id) != null) runCatching { file?.writeText(json.encodeToString(MapSerializer(String.serializer(), String.serializer()), load())) }
    }

    /** The result most like the Spotify song: the same length (give or take), the title in its name, no live/cover/remix unless asked for. */
    fun best(wanted: Song, found: List<Song>): Song? {
        val title = words(bare(wanted.title))
        val want = (wanted.title + " " + wanted.artist).lowercase()
        return found.withIndex().minByOrNull { (i, s) ->
            val name = (s.title + " " + s.artist).lowercase()
            var score = i * 4.0
            score += if (wanted.seconds > 0 && s.seconds > 0) minOf(120.0, kotlin.math.abs(wanted.seconds - s.seconds)) else 20.0
            val have = words(name)
            score += title.count { it !in have } * 25
            for (bad in listOf("live", "cover", "remix", "karaoke", "instrumental", "sped up", "slowed", "nightcore", "8d"))
                if (bad in name && bad !in want) score += 40
            score
        }?.value
    }

    /** "Song (feat. X) - Remastered 2011" → "Song". */
    fun bare(title: String): String {
        var t = Regex("""\s*[(\[](feat\.?|ft\.?|with)\s[^)\]]*[)\]]""", RegexOption.IGNORE_CASE).replace(title, "")
        t = Regex("""\s+-\s+(\d{4}\s+)?(remaster(ed)?|single version|radio edit|mono|stereo)(\s+\d{4})?(\s+version)?\s*$""", RegexOption.IGNORE_CASE).replace(t, "")
        return t.trim().ifEmpty { title }
    }

    private fun words(s: String) = s.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length > 1 }.toSet()
}
