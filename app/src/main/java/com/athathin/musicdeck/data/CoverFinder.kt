package com.athathin.musicdeck.data

import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request

/** One album a cover search found: its name, artist, year, a small picture to show and the big one to save. */
data class CoverCandidate(val album: String, val artist: String, val year: Int, val thumb: String, val image: String, val source: String)

/**
 * Finds album covers (and the album a song is on) in two public catalogues that need no account or key: iTunes and
 * Deezer. Only the artist and album, or artist and title, are sent. Same as the PC's `CoverFinder`.
 */
object CoverFinder {
    private val json = Json { ignoreUnknownKeys = true }

    /** Albums matching the song: by album when it has one, otherwise by its title. Both catalogues, mixed, no repeats. Blocks. */
    fun find(artist: String, album: String, title: String): List<CoverCandidate> {
        val a = artist.trim(); val al = album.trim(); val t = title.trim()
        if (a.isEmpty() && al.isEmpty() && t.isEmpty()) return emptyList()
        val itunes = runCatching { iTunes(a, al, t) }.getOrDefault(emptyList())
        val deezer = runCatching { deezer(a, al, t) }.getOrDefault(emptyList())
        return merge(itunes, deezer)
    }

    /** Takes turns between the two lists, dropping an album already found (same name and artist). */
    internal fun merge(a: List<CoverCandidate>, b: List<CoverCandidate>): List<CoverCandidate> {
        val all = ArrayList<CoverCandidate>()
        val seen = HashSet<String>()
        for (i in 0 until maxOf(a.size, b.size)) for (list in listOf(a, b))
            if (i < list.size && seen.add(simple(list[i].album) + "|" + simple(list[i].artist))) all += list[i]
        return all.take(12)
    }

    private fun simple(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun get(url: String): JsonElement {
        val req = Request.Builder().url(url).header("User-Agent", "MusicDeck/Android").build()
        val body = Streaming.http.newCall(req).execute().use { it.body?.string() } ?: return JsonObject(emptyMap())
        return json.parseToJsonElement(body)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun iTunes(artist: String, album: String, title: String): List<CoverCandidate> {
        val byAlbum = album.isNotEmpty()
        val term = enc("$artist ${if (byAlbum) album else title}".trim())
        return readITunes(get("https://itunes.apple.com/search?term=$term&media=music&entity=${if (byAlbum) "album" else "song"}&limit=10"))
    }

    internal fun readITunes(root: JsonElement): List<CoverCandidate> =
        (root as? JsonObject)?.get("results")?.jsonArray.orEmpty().mapNotNull { r ->
            val o = r.jsonObject
            val art = o.str("artworkUrl100")
            val name = o.str("collectionName")
            if (art.isEmpty() || name.isEmpty()) return@mapNotNull null
            val year = o.str("releaseDate").take(4).toIntOrNull() ?: 0
            CoverCandidate(name, o.str("artistName"), year, art, art.replace("100x100bb", "1000x1000bb"), "iTunes")
        }

    private fun deezer(artist: String, album: String, title: String): List<CoverCandidate> {
        val byAlbum = album.isNotEmpty()
        val q = (if (artist.isNotEmpty()) "artist:\"$artist\" " else "") + if (byAlbum) "album:\"$album\"" else "track:\"$title\""
        return readDeezer(get("https://api.deezer.com/search${if (byAlbum) "/album" else ""}?limit=10&q=" + enc(q.trim())), byAlbum)
    }

    internal fun readDeezer(root: JsonElement, albums: Boolean): List<CoverCandidate> =
        (root as? JsonObject)?.get("data")?.jsonArray.orEmpty().mapNotNull { r ->
            val o = r.jsonObject
            // an album search gives albums; a song search gives songs, each with its album
            val a = if (albums) o else o["album"] as? JsonObject ?: return@mapNotNull null
            val big = a.str("cover_xl")
            val name = a.str("title")
            if (big.isEmpty() || name.isEmpty()) return@mapNotNull null
            val artistName = (o["artist"] as? JsonObject)?.str("name").orEmpty()
            CoverCandidate(name, artistName, 0, a.str("cover_medium").ifEmpty { big }, big, "Deezer")
        }

    private fun JsonObject.str(name: String) = runCatching { this[name]?.jsonPrimitive?.content }.getOrNull().orEmpty()

    /** Downloads a found cover (JPEG or PNG bytes). Blocks. */
    fun download(c: CoverCandidate): ByteArray? = runCatching {
        Streaming.http.newCall(Request.Builder().url(c.image).header("User-Agent", "MusicDeck/Android").build()).execute().use { it.body?.bytes() }
    }.getOrNull()
}
