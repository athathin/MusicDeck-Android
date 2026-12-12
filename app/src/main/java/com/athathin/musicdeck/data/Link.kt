package com.athathin.musicdeck.data

import android.os.Build
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A song as the PC and the phone tell each other about it: a path inside the music folder, or a YouTube id. */
@Serializable
data class LinkSong(
    val path: String? = null,
    val yt: String? = null,
    val artist: String = "",
    val title: String = "",
    val album: String = "",
    val seconds: Double = 0.0,
    /** A SoundCloud, Bandcamp or Spotify song's id ("sc:…", "bc:…", "sp:…"); YouTube songs use [yt]. */
    val stream: String? = null,
) {
    val label get() = if (artist.isNotEmpty()) "$title · $artist" else title

    /** The song here: the same file, else a song of yours with the same artist and title, else the stream. */
    fun resolve(root: File, byName: Map<String, Song>): Song? {
        val path = path
        if (!path.isNullOrEmpty()) {
            val f = runCatching { File(root, path).canonicalFile }.getOrNull()
            if (f != null && f.path.startsWith(root.canonicalPath) && f.exists()) return Library.get(f.path) ?: Library.read(f.path)
        }
        byName["$artist|$title".lowercase()]?.let { return it }
        if (yt?.length == 11) return Song(Song.STREAM + yt, title, artist, album, seconds = seconds)
        if (stream != null && Streaming.isStreamId(stream)) return Song(stream, title, artist, album, seconds = seconds)
        return null
    }

    companion object {
        fun of(s: Song, root: File): LinkSong {
            val rel = if (s.isStream) null else runCatching {
                val base = root.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
                File(s.id).canonicalPath.takeIf { it.startsWith(base) }?.removePrefix(base)?.replace(File.separatorChar, '/')
            }.getOrNull()
            return LinkSong(rel, if (s.isYouTube) s.streamId else null, s.artist, s.title, s.album, s.seconds, if (s.isStream && !s.isYouTube) s.id else null)
        }
    }
}

/** Songs for the PC's queue (listening together): after the one playing, or at the end. */
@Serializable
data class LinkAdd(val items: List<LinkSong>, val next: Boolean)

@Serializable
data class LinkQueue(val items: List<LinkSong> = emptyList(), val index: Int = 0, val position: Double = 0.0, val playing: Boolean = false)

/** What the PC is playing. */
@Serializable
data class PcState(
    val song: LinkSong? = null,
    val state: String = "stopped",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Double = 1.0,
    val shuffle: Boolean = false,
    val repeat: String = "off",
    val index: Int = -1,
    val count: Int = 0,
    val next: LinkSong? = null,
)

/** What the PC's speakers play right now, for listening together: [position] (s) was right at [at] (ms, the PC's clock). */
@Serializable
data class TogetherState(
    val song: LinkSong? = null,
    val next: LinkSong? = null,
    val state: String = "stopped",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val at: Double = 0.0,
)

@Serializable
data class FoundPc(val name: String, val address: String)

/**
 * The phone link: talks to MusicDeck on the PC (Settings › Phone link there) on the home network: port 47870, paired once
 * with the code the PC shows; the PC's token goes with every request.
 */
object PcLink {
    const val PORT = 47870
    private const val DISCOVER = "MusicDeck-Discover-1"
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    private val jsonType = "application/json".toMediaType()

    class NotPaired(message: String) : IOException(message)

    /** MusicDeck on the PCs of this network (asks everyone, waits a moment for answers). Blocks. */
    fun discover(waitMs: Int = 1500): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 300
            val msg = DISCOVER.toByteArray()
            val targets = broadcastAddresses() + InetAddress.getByName("255.255.255.255")
            for (t in targets.distinct()) runCatching { socket.send(DatagramPacket(msg, msg.size, InetSocketAddress(t, PORT))) }
            val until = System.currentTimeMillis() + waitMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < until) {
                val packet = DatagramPacket(buf, buf.size)
                try { socket.receive(packet) } catch (e: java.net.SocketTimeoutException) { continue }
                val o = runCatching { json.parseToJsonElement(String(packet.data, 0, packet.length)) as JsonObject }.getOrNull() ?: continue
                if ((o["app"] as? JsonPrimitive)?.content != "MusicDeck") continue
                val address = packet.address.hostAddress ?: continue
                found[address] = FoundPc((o["name"] as? JsonPrimitive)?.content ?: address, address)
            }
        }
        return found.values.toList()
    }

    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
    }.getOrDefault(emptyList())

    private fun base(address: String) = "http://${if (address.contains(':') && !address.startsWith("[")) "[$address]" else address}:$PORT"

    private fun call(address: String, token: String?, path: String, body: String? = null): String {
        val b = Request.Builder().url(base(address) + path)
        if (!token.isNullOrEmpty()) b.header("Authorization", "Bearer $token")
        if (body != null) b.post(body.toRequestBody(jsonType))
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val error = runCatching { ((json.parseToJsonElement(text) as JsonObject)["error"] as? JsonPrimitive)?.content }.getOrNull()
            if (r.code == 401) throw NotPaired(error ?: "Pair again with the PC.")
            if (!r.isSuccessful) throw IOException(error ?: "The PC said ${r.code}.")
            return text
        }
    }

    /** Is MusicDeck there? Its name. Blocks. */
    fun hello(address: String): String {
        val o = json.parseToJsonElement(call(address, null, "/musicdeck")) as JsonObject
        if ((o["app"] as? JsonPrimitive)?.content != "MusicDeck") throw IOException("That isn't MusicDeck.")
        return (o["name"] as? JsonPrimitive)?.content ?: address
    }

    /** Pairs with the code the PC shows; returns the token. Blocks. */
    fun pair(address: String, code: String): String {
        val body = buildJsonObject { put("code", code.trim()); put("device", (Build.MODEL ?: "Phone")) }.toString()
        val o = json.parseToJsonElement(call(address, null, "/pair", body)) as JsonObject
        return (o["token"] as? JsonPrimitive)?.content ?: throw IOException("The PC didn't pair.")
    }

    fun state(address: String, token: String): PcState = json.decodeFromString(PcState.serializer(), call(address, token, "/state"))

    fun together(address: String, token: String): TogetherState = json.decodeFromString(TogetherState.serializer(), call(address, token, "/together"))

    fun control(address: String, token: String, what: String, value: Double? = null) {
        val body = buildJsonObject { put("do", what); if (value != null) put("value", value) }.toString()
        call(address, token, "/control", body)
    }

    /** The PC's queue (take: the PC pauses, the music carries on here). */
    fun queue(address: String, token: String, take: Boolean): LinkQueue =
        json.decodeFromString(LinkQueue.serializer(), call(address, token, if (take) "/queue?take=1" else "/queue"))

    /** Plays this queue on the PC. */
    fun send(address: String, token: String, q: LinkQueue) {
        call(address, token, "/queue", json.encodeToString(LinkQueue.serializer(), q))
    }

    /** Adds songs to the PC's queue; returns how many it could play. Blocks. */
    fun add(address: String, token: String, a: LinkAdd): Int =
        runCatching { ((json.parseToJsonElement(call(address, token, "/queue/add", json.encodeToString(LinkAdd.serializer(), a))) as JsonObject)["songs"] as? JsonPrimitive)?.content?.toIntOrNull() }
            .getOrElse { throw it } ?: 0

    fun cover(address: String, token: String): ByteArray? = runCatching {
        http.newCall(Request.Builder().url(base(address) + "/cover").header("Authorization", "Bearer $token").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() else null
        }
    }.getOrNull()
}
