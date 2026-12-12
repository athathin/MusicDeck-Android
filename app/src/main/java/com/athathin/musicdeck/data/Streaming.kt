package com.athathin.musicdeck.data

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * Streaming the way Discord music bots do it: search YouTube (or paste a link) and play the audio straight from there, without
 * saving it. NewPipe's open-source extractor finds the songs and the audio's address (the PC app uses yt-dlp for the same).
 */
object Streaming {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val resolved = HashMap<String, Pair<String, Long>>()
    @Volatile private var started = false

    private val videoLink = Regex("""^(?:https?://)?(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?(?:.*&)?v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})""")
    private val listLink = Regex("""[?&]list=([A-Za-z0-9_-]+)""")

    /** Song id prefixes besides YouTube's "yt:": SoundCloud ("sc:" + user/track), Bandcamp ("bc:" + host/track/slug), Spotify ("sp:" + track id, played from a match). */
    const val SOUNDCLOUD = "sc:"
    const val BANDCAMP = "bc:"
    const val SPOTIFY = "sp:"

    fun isStreamId(id: String) = id.length > 3 && id[2] == ':' && (id.startsWith(Song.STREAM) || id.startsWith(SOUNDCLOUD) || id.startsWith(BANDCAMP) || id.startsWith(SPOTIFY))
    fun sourceName(id: String) = when {
        id.startsWith(SOUNDCLOUD) -> "SoundCloud"
        id.startsWith(BANDCAMP) -> "Bandcamp"
        id.startsWith(SPOTIFY) -> "Spotify"
        else -> "YouTube"
    }

    fun idFromLink(text: String): String? = videoLink.find(text.trim())?.groupValues?.get(1)

    /** The web page of a stream id (a bare YouTube id, or the whole id for the other sources). */
    fun link(id: String) = when {
        id.startsWith(SOUNDCLOUD) -> "https://soundcloud.com/" + id.substring(3)
        id.startsWith(BANDCAMP) -> "https://" + id.substring(3)
        id.startsWith(SPOTIFY) -> "https://open.spotify.com/track/" + id.substring(3)
        else -> "https://www.youtube.com/watch?v=" + id.removePrefix(Song.STREAM)
    }

    private val notTracks = setOf("sets", "likes", "tracks", "albums", "reposts", "followers", "following", "popular-tracks", "comments", "spotlight")
    private val notUsers = setOf("discover", "search", "stream", "you", "charts", "upload", "settings", "pages", "tags")

    private fun uri(text: String): java.net.URI? = runCatching { java.net.URI(if (text.contains("://")) text else "https://$text") }.getOrNull()

    /** The song id behind a link to one song on any source ("yt:…", "sc:…", "bc:…", "sp:…"), or null. Same rules as the PC. */
    fun songIdFromLink(text: String): String? {
        val t = text.trim()
        idFromLink(t)?.let { return Song.STREAM + it }
        if (t.contains(' ')) return null
        val u = uri(t) ?: return null
        val host = (u.host ?: return null).lowercase()
        val parts = (u.path ?: "").split('/').filter { it.isNotEmpty() }
        if (host == "soundcloud.com" || host == "www.soundcloud.com" || host == "m.soundcloud.com")
            return if (parts.size == 2 && parts[1] !in notTracks && parts[0] !in notUsers) SOUNDCLOUD + parts[0] + "/" + parts[1] else null
        if (host.endsWith(".bandcamp.com") && parts.size == 2 && parts[0] == "track") return BANDCAMP + host + "/track/" + parts[1]
        if (host == "open.spotify.com") {
            val i = parts.indexOf("track")
            if (i >= 0 && i + 1 < parts.size && Regex("^[A-Za-z0-9]{22}$").matches(parts[i + 1])) return SPOTIFY + parts[i + 1]
        }
        return null
    }

    /** "youtube", "soundcloud", "bandcamp" or "spotify" for a link to one of them, else null. */
    fun linkSource(text: String): String? {
        val t = text.trim()
        if (t.contains(' ') || (!t.contains("://") && !t.contains('/'))) return null
        val h = uri(t)?.host?.lowercase() ?: return null
        return when {
            h.endsWith("youtube.com") || h == "youtu.be" -> "youtube"
            h.endsWith("soundcloud.com") -> "soundcloud"
            h.endsWith(".bandcamp.com") || h == "bandcamp.com" -> "bandcamp"
            h == "open.spotify.com" || h == "spotify.link" -> "spotify"
            else -> null
        }
    }

    fun isLink(text: String) = linkSource(text) != null
    fun thumbnail(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    /** The address of a streamed song's picture (blocks for the other sources: their pages are asked). */
    fun coverUrl(s: Song): String? = when {
        s.isYouTube -> thumbnail(s.streamId)
        s.id.startsWith(SOUNDCLOUD) -> Sources.oEmbed("https://soundcloud.com/oembed?format=json&url=" + java.net.URLEncoder.encode(link(s.id), "UTF-8"))
        s.id.startsWith(SPOTIFY) -> Sources.oEmbed("https://open.spotify.com/oembed?url=" + java.net.URLEncoder.encode(link(s.id), "UTF-8"))
        s.id.startsWith(BANDCAMP) -> runCatching { start(); StreamInfo.getInfo(ServiceList.Bandcamp, link(s.id)).thumbnails.maxByOrNull { it.height }?.url }.getOrNull()
        else -> null
    }

    @Synchronized
    fun start() {
        if (started) return
        NewPipe.init(OkDownloader)
        started = true
    }

    /**
     * Songs for a search on [source] ("youtube", "soundcloud", "bandcamp" or "all"), or the songs behind a pasted link (a
     * song, playlist or album on any of them, or a Spotify link). Blocks: call it off the main thread.
     */
    fun search(query: String, source: String = "youtube"): List<Song> {
        start()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        when (linkSource(q)) {
            "soundcloud", "bandcamp" -> return Sources.open(q).second
            "spotify" -> return Spotify.open(q).second
        }
        when (source) {
            "soundcloud" -> return Sources.search(ServiceList.SoundCloud, q)
            "bandcamp" -> return Sources.search(ServiceList.Bandcamp, q)
            "all" -> return Sources.all(q)
        }
        if (isLink(q)) {
            val list = listLink.find(q)?.groupValues?.get(1)
            if (list != null && idFromLink(q) == null) {
                val info = PlaylistInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/playlist?list=$list")
                return info.relatedItems.mapNotNull { fromItem(it) }
            }
            val info = StreamInfo.getInfo(ServiceList.YouTube, q)
            val (artist, title) = Song.split(info.name)
            return listOf(Song(Song.STREAM + info.id, cleanTitle(title), artist.ifEmpty { topic(info.uploaderName) }, seconds = info.duration.toDouble(), added = System.currentTimeMillis()))
        }
        // YouTube Music's songs first (proper artist and title), the plain video search when that gives nothing
        val songs = runCatching {
            val e = ServiceList.YouTube.getSearchExtractor(q, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
            e.fetchPage()
            e.initialPage.items.mapNotNull { (it as? StreamInfoItem)?.let(::fromItem) }
        }.getOrDefault(emptyList())
        if (songs.isNotEmpty()) return songs
        val e = ServiceList.YouTube.getSearchExtractor(q)
        e.fetchPage()
        return e.initialPage.items.mapNotNull { (it as? StreamInfoItem)?.let(::fromItem) }
    }

    /**
     * A playlist or album link's own address (a YouTube playlist, SoundCloud set, Bandcamp album, Spotify playlist or album),
     * or null (a mix isn't a playlist to follow).
     */
    fun listUrl(text: String): String? {
        val t = text.trim()
        return when (linkSource(t)) {
            "youtube" -> listLink.find(t)?.groupValues?.get(1)?.takeIf { !it.startsWith("RD") }?.let { "https://www.youtube.com/playlist?list=$it" }
            "soundcloud" -> uri(t)?.path?.split('/')?.filter { it.isNotEmpty() }?.takeIf { it.size == 3 && it[1] == "sets" }?.let { "https://soundcloud.com/${it[0]}/sets/${it[2]}" }
            "bandcamp" -> uri(t)?.let { u -> u.path?.split('/')?.filter { it.isNotEmpty() }?.takeIf { it.size == 2 && it[0] == "album" }?.let { "https://${u.host.lowercase()}/album/${it[1]}" } }
            "spotify" -> Spotify.parse(t)?.takeIf { it.first != "track" }?.let { "https://open.spotify.com/${it.first}/${it.second}" }
            else -> null
        }
    }

    /** A playlist link that isn't one song inside it: it can be saved as a playlist that follows it. */
    fun canFollow(text: String) = listUrl(text) != null && (linkSource(text) != "youtube" || idFromLink(text) == null)

    /** A playlist or album on any source: its title and songs (up to 1000). Blocks. */
    fun list(link: String): Pair<String, List<Song>> {
        start()
        val url = listUrl(link) ?: throw IllegalArgumentException("That isn't a playlist or album link.")
        when (linkSource(url)) {
            "soundcloud", "bandcamp" -> return Sources.open(url)
            "spotify" -> return Spotify.open(url)
        }
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, url)
        return info.name to pagedSongs(ServiceList.YouTube, url, info, ::fromItem)
    }

    /** A playlist's songs, page after page (up to 1000), each once. Blocks. */
    internal fun pagedSongs(service: StreamingService, url: String, info: PlaylistInfo, song: (StreamInfoItem) -> Song?): List<Song> {
        val songs = LinkedHashMap<String, Song>()
        info.relatedItems.mapNotNull(song).forEach { songs.putIfAbsent(it.id, it) }
        var page = info.nextPage
        while (page != null && songs.size < 1000) {
            val more = PlaylistInfo.getMoreItems(service, url, page)
            more.items.mapNotNull(song).forEach { songs.putIfAbsent(it.id, it) }
            page = more.nextPage
        }
        return songs.values.toList()
    }

    /** YouTube's mix (radio) for a video: songs like it, the video itself left out. Blocks. */
    fun mix(id: String): List<Song> {
        start()
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id&list=RD$id")
        val songs = info.relatedItems.mapNotNull { fromItem(it) }.toMutableList()
        if (songs.size < 20 && info.nextPage != null)
            runCatching { songs += PlaylistInfo.getMoreItems(ServiceList.YouTube, info.url, info.nextPage).items.mapNotNull { fromItem(it) } }
        return songs.filter { it.streamId != id }.distinctBy { it.id }
    }

    private fun fromItem(item: StreamInfoItem): Song? {
        val id = idFromLink(item.url) ?: return null
        val (artist, title) = Song.split(item.name)
        return Song(Song.STREAM + id, cleanTitle(title), artist.ifEmpty { topic(item.uploaderName.orEmpty()) }, seconds = maxOf(0L, item.duration).toDouble(), added = System.currentTimeMillis())
    }

    private fun topic(channel: String) = channel.removeSuffix(" - Topic")

    /** "(Official Music Video)" and the like are dropped from titles. */
    fun cleanTitle(title: String): String {
        val cleaned = Regex("""\s*[(\[](official\s*)?(music\s*|lyric\s*|lyrics\s*|audio\s*|video\s*|visualizer\s*|hd\s*|4k\s*|hq\s*)+[)\]]""", RegexOption.IGNORE_CASE).replace(title, "").trim()
        return cleaned.ifEmpty { title }
    }

    /**
     * The audio's address for a video in a [quality]: "saver" (the smallest), "normal" (AAC 128 kbps), "best" (Opus, the
     * cleanest), "dl-normal" / "dl-small" (AAC, for saving: .m4a plays everywhere). Kept for four hours (YouTube's last about
     * six). Blocks.
     */
    fun audioUrl(id: String, quality: String = "normal"): String {
        val key = "$id|$quality"
        synchronized(resolved) { resolved[key]?.let { if (it.second > System.currentTimeMillis()) return it.first } }
        start()
        if (id.startsWith(SOUNDCLOUD) || id.startsWith(BANDCAMP)) {
            val url = Sources.audioUrl(id, quality)
            synchronized(resolved) { resolved[key] = url to System.currentTimeMillis() + 50 * 60_000L }
            return url
        }
        if (id.startsWith(SPOTIFY)) throw IllegalStateException("A Spotify song plays from its match (Spotify.match).")
        val info = StreamInfo.getInfo(ServiceList.YouTube, link(id))
        val streams = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val best = pick(streams, quality) ?: throw java.io.IOException("YouTube didn't give an address for this song.")
        val url = reachable(best.content)
        synchronized(resolved) { resolved[key] = url to System.currentTimeMillis() + 4 * 3600_000L }
        return url
    }

    private val probe = http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build()

    /**
     * The servers that can give a song: the one in its address, then the backups YouTube lists in it ("mn"). The first is
     * often a cache server at the internet provider, and one that's down never answers.
     */
    fun servers(url: String): List<String> {
        val m = Regex("""^https://rr(\d+)---([a-z0-9-]+)\.googlevideo\.com/""").find(url) ?: return listOf(url)
        val mn = Regex("""[?&]mn=([^&]+)""").find(url) ?: return listOf(url)
        val rest = url.substring(m.range.last + 1)
        return listOf(url) + java.net.URLDecoder.decode(mn.groupValues[1], "UTF-8").split(',')
            .filter { it.isNotEmpty() && it != m.groupValues[2] }
            .map { "https://rr${m.groupValues[1]}---$it.googlevideo.com/$rest" }
    }

    /** The song's address on a server that answers (the first one when none does: the error then says why). */
    private fun reachable(url: String): String {
        for (candidate in servers(url)) {
            val ok = runCatching {
                probe.newCall(okhttp3.Request.Builder().url(candidate).header("Range", "bytes=0-0").header("User-Agent", USER_AGENT).build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (ok) return candidate
        }
        return url
    }

    private fun rate(s: AudioStream) = maxOf(s.averageBitrate, s.bitrate)

    private fun pick(streams: List<AudioStream>, quality: String): AudioStream? {
        val m4a = streams.filter { it.format == MediaFormat.M4A }
        val opus = streams.filter { it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.WEBMA }
        return when (quality) {
            "saver" -> streams.filter { rate(it) > 0 }.minByOrNull(::rate)
            "best" -> opus.maxByOrNull(::rate) ?: m4a.maxByOrNull(::rate)
            "dl-small" -> m4a.filter { rate(it) > 0 }.minByOrNull(::rate) ?: m4a.firstOrNull()
            else -> m4a.maxByOrNull(::rate)
        } ?: streams.maxByOrNull(::rate)
    }

    fun forget(id: String) = synchronized(resolved) { resolved.keys.removeAll { it.startsWith("$id|") } }

    /** NewPipe's requests through OkHttp. */
    private object OkDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder().url(request.url()).header("User-Agent", USER_AGENT)
            for ((name, values) in request.headers()) {
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            val body = request.dataToSend()?.toRequestBody()
            builder.method(request.httpMethod(), body ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null)
            http.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw org.schabi.newpipe.extractor.exceptions.ReCaptchaException("YouTube asks for a check (too many requests): try again later", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
            }
        }
    }
}
