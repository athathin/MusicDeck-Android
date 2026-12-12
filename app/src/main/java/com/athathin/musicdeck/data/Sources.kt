package com.athathin.musicdeck.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.soundcloud.linkHandler.SoundcloudSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * SoundCloud and Bandcamp through NewPipe's extractor (the PC uses yt-dlp and Bandcamp's pages). SoundCloud songs that
 * only play as 30-second previews are left out. SoundCloud sends songs in pieces (HLS: ExoPlayer plays those itself);
 * Bandcamp sends MP3s.
 */
object Sources {
    private val json = Json { ignoreUnknownKeys = true }

    /** A SoundCloud song its owner lets play only as a preview. */
    fun isPreview(s: Song) = s.id.startsWith(Streaming.SOUNDCLOUD) && s.seconds > 0 && s.seconds <= 30.05

    fun search(service: StreamingService, query: String): List<Song> {
        Streaming.start()
        val filters = if (service == ServiceList.SoundCloud) listOf(SoundcloudSearchQueryHandlerFactory.TRACKS) else emptyList()
        val e = service.getSearchExtractor(query, filters, "")
        e.fetchPage()
        val songs = e.initialPage.items.mapNotNull { (it as? StreamInfoItem)?.let(::fromItem) }.toMutableList()
        // SoundCloud gives ten a page: one more page, as many are previews
        if (service == ServiceList.SoundCloud && e.initialPage.hasNextPage())
            runCatching { songs += e.getPage(e.initialPage.nextPage).items.mapNotNull { (it as? StreamInfoItem)?.let(::fromItem) } }
        return songs.filter { !isPreview(it) }.distinctBy { it.id }
    }

    /** YouTube, SoundCloud and Bandcamp at once, mixed: the best of each first. */
    fun all(query: String): List<Song> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val jobs = listOf(
                pool.submit<List<Song>> { Streaming.search(query, "youtube") },
                pool.submit<List<Song>> { search(ServiceList.SoundCloud, query) },
                pool.submit<List<Song>> { search(ServiceList.Bandcamp, query) },
            )
            val lists = jobs.mapNotNull { runCatching { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() }
            if (lists.isEmpty()) jobs[0].get()   // all failed: the first one's error
            val mixed = ArrayList<Song>()
            var i = 0
            while (mixed.size < 30 && lists.any { i < it.size }) {
                for (l in lists) if (i < l.size) mixed += l[i]
                i++
            }
            return mixed
        } finally { pool.shutdownNow() }
    }

    /** A SoundCloud or Bandcamp link: a song, or a set/album (title, songs). */
    fun open(link: String): Pair<String, List<Song>> {
        Streaming.start()
        val service = if (Streaming.linkSource(link) == "bandcamp") ServiceList.Bandcamp else ServiceList.SoundCloud
        val url = link.trim().let { if (it.contains("://")) it else "https://$it" }
        if (Streaming.songIdFromLink(url) != null) {
            val info = StreamInfo.getInfo(service, url)
            val s = fromInfo(info) ?: return info.name to emptyList()
            return info.name to listOf(s).filter { !isPreview(it) }
        }
        val info = PlaylistInfo.getInfo(service, url)
        val songs = Streaming.pagedSongs(service, url, info, ::fromItem)
        val album = if (service == ServiceList.Bandcamp) info.name else ""
        return info.name to songs.filter { !isPreview(it) }.map { if (album.isNotEmpty() && it.album.isEmpty()) it.copy(album = album, artist = it.artist.ifEmpty { info.uploaderName.orEmpty() }) else it }
    }

    private fun fromItem(item: StreamInfoItem): Song? {
        val id = Streaming.songIdFromLink(item.url) ?: return null
        val (artist, title) = Song.split(item.name)
        val (by, album) = uploader(item.uploaderName.orEmpty())
        return Song(id, title, artist.ifEmpty { by }, album, seconds = maxOf(0L, item.duration).toDouble(), added = System.currentTimeMillis())
    }

    /** Bandcamp's search names the uploader "from Album by Artist" (or "by Artist"): (artist, album). */
    internal fun uploader(text: String): Pair<String, String> {
        val by = text.lastIndexOf(" by ")
        return when {
            text.startsWith("from ") && by > 4 -> text.substring(by + 4).trim() to text.substring(5, by).trim()
            text.startsWith("by ") -> text.substring(3).trim() to ""
            else -> text to ""
        }
    }

    private fun fromInfo(info: StreamInfo): Song? {
        val id = Streaming.songIdFromLink(info.url) ?: return null
        val (artist, title) = Song.split(info.name)
        return Song(id, title, artist.ifEmpty { info.uploaderName.orEmpty() }, seconds = maxOf(0L, info.duration).toDouble(), added = System.currentTimeMillis())
    }

    /**
     * A SoundCloud song's list of pieces (HLS, AAC first) or a Bandcamp song's MP3. "saver" takes the smallest. Blocks.
     */
    fun audioUrl(id: String, quality: String): String {
        Streaming.start()
        val service = if (id.startsWith(Streaming.BANDCAMP)) ServiceList.Bandcamp else ServiceList.SoundCloud
        val info = StreamInfo.getInfo(service, Streaming.link(id))
        val streams = info.audioStreams.filter { it.isUrl }
        val best = pick(streams, id.startsWith(Streaming.SOUNDCLOUD), quality)
            ?: throw java.io.IOException(if (service == ServiceList.Bandcamp) "This song can't be streamed on Bandcamp (it's for buyers only)." else "SoundCloud didn't give an address for this song.")
        return best.content
    }

    /** A SoundCloud song's AAC pieces list, for saving it (an MP3-only song isn't saved on the phone). Blocks. */
    fun saveUrl(id: String): String {
        Streaming.start()
        val info = StreamInfo.getInfo(ServiceList.SoundCloud, Streaming.link(id))
        val aac = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.HLS && (it.format?.name?.contains("m4a", ignoreCase = true) == true || it.codec?.contains("mp4a") == true) }
        return aac.maxByOrNull { maxOf(it.averageBitrate, it.bitrate) }?.content
            ?: throw java.io.IOException("This SoundCloud song can be saved on the PC (no AAC version for the phone).")
    }

    /** Whether a SoundCloud song comes in pieces (it plays as HLS); its MP3 when it has one is played as a file. */
    internal fun pick(streams: List<AudioStream>, soundCloud: Boolean, quality: String): AudioStream? {
        fun rate(s: AudioStream) = maxOf(s.averageBitrate, s.bitrate)
        if (!soundCloud) return streams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }.maxByOrNull(::rate) ?: streams.firstOrNull()
        // SoundCloud songs play as HLS (the media item says so before the address is known)
        val hls = streams.filter { it.deliveryMethod == DeliveryMethod.HLS }
        val aac = hls.filter { it.format?.name?.contains("m4a", ignoreCase = true) == true || it.codec?.contains("mp4a") == true }
        val mp3 = hls.filter { it.format?.name?.contains("mp3", ignoreCase = true) == true }
        val pool = aac.ifEmpty { mp3 }.ifEmpty { hls }
        return if (quality == "saver") pool.minByOrNull(::rate) else pool.maxByOrNull(::rate)
    }

    /** The picture address in a public link preview (oEmbed). Blocks. */
    fun oEmbed(url: String): String? = runCatching {
        val body = Streaming.http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", Streaming.USER_AGENT).build()).execute().use { it.body?.string() } ?: return null
        (json.parseToJsonElement(body) as JsonObject)["thumbnail_url"]?.jsonPrimitive?.content
    }.getOrNull()

}
