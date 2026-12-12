package com.athathin.musicdeck.data

import java.io.File
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.delay
import okhttp3.Request

/**
 * Songs streamed in pieces (HLS, SoundCloud): the pieces listed in the playlist, fetched and joined into one file. The
 * joined file plays like any other (fragmented MP4 for AAC). Same rules as the PC's `Hls`.
 */
object Hls {
    /** The piece addresses in order: the start piece (EXT-X-MAP) first when there is one. Locked (encrypted) songs throw. */
    fun pieces(playlist: String, base: String): List<String> {
        val list = mutableListOf<String>()
        val root = URI(base)
        for (raw in playlist.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-KEY") && !line.contains("METHOD=NONE") -> throw IOException("This song is locked (encrypted pieces).")
                line.startsWith("#EXT-X-MAP") -> Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)?.let { list += root.resolve(it).toString() }
                line.isNotEmpty() && !line.startsWith("#") -> list += root.resolve(line).toString()
            }
        }
        return list
    }

    /** Fetches every piece of [url]'s playlist into [out], one after another; [progress] gets 0–100. */
    suspend fun save(url: String, out: File, progress: (Int) -> Unit) {
        val text = get(url).toString(Charsets.UTF_8)
        if (!text.trimStart().startsWith("#EXTM3U")) throw IOException("SoundCloud didn't send the list of pieces.")
        val pieces = pieces(text, url)
        if (pieces.isEmpty()) throw IOException("SoundCloud's list of pieces was empty.")
        val joined = java.io.ByteArrayOutputStream()
        pieces.forEachIndexed { i, p ->
            joined.write(get(p))
            progress((i + 1) * 100 / pieces.size)
        }
        // one index and the length for the whole song (each piece only knows its own ten seconds)
        out.writeBytes(Fmp4.whole(joined.toByteArray()))
    }

    private suspend fun get(url: String): ByteArray {
        var last: Exception? = null
        repeat(4) { attempt ->
            try {
                val req = Request.Builder().url(url).header("User-Agent", Streaming.USER_AGENT).build()
                Streaming.http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("SoundCloud answered ${r.code}.")
                    return r.body?.bytes() ?: throw IOException("SoundCloud sent nothing.")
                }
            } catch (e: IOException) {
                last = e
                delay(800L * (attempt + 1))
            }
        }
        throw IOException("The download stopped: " + last?.message, last)
    }
}
