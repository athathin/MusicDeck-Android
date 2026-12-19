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

@Serializable
data class LinkQueue(val items: List<LinkSong> = emptyList(), val index: Int = 0, val position: Double = 0.0, val playing: Boolean = false)

/**
 * One thing for a device to do, sent either way (the same as the PC's `LinkCommand`): toggle, play, pause, next, previous,
 * seek (value s), volume (value 0–1), shuffle, repeat, playAt (to), remove (to), move (value → to), clear, load (queue,
 * shuffle), add (items, value 1 = next), radio (items[0]), sleep (value minutes, -1 end of song, 0 off; to = fade s),
 * take (queue: you play now), give (send me your queue: I play now). Queue places count from the whole queue's start.
 */
@Serializable
data class LinkCommand(
    val `do`: String,
    val value: Double? = null,
    val to: Int? = null,
    val queue: LinkQueue? = null,
    val items: List<LinkSong>? = null,
    val shuffle: Boolean? = null,
)

/** What a device plays (the same as the PC's `DeviceState`): the song, where it is, and a piece of the queue around it. */
@Serializable
data class DeviceState(
    val name: String = "",
    val song: LinkSong? = null,
    /** playing, loading, paused or stopped. */
    val state: String = "stopped",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Double = 1.0,
    val shuffle: Boolean = false,
    /** off, all or one. */
    val repeat: String = "off",
    val queue: List<LinkSong> = emptyList(),
    val queueStart: Int = 0,
    val index: Int = -1,
    val count: Int = 0,
) {
    companion object {
        /** The piece of the queue a device sends: a few songs back, then up to 200 ahead (the same as the PC). */
        fun window(index: Int, count: Int): IntRange {
            val start = (index - 20).coerceIn(0, maxOf(0, count))
            return start until minOf(count, maxOf(start, index) + 200)
        }
    }
}

@Serializable
data class PhoneSync(val state: DeviceState, val wait: Boolean)

@Serializable
private data class SyncAnswer(val commands: List<LinkCommand> = emptyList())

@Serializable
data class FoundPc(val name: String, val address: String)

/**
 * The phone link: talks to MusicDeck on the PC (Settings › Phone there) on the home network: port 47870, paired once
 * with the code the PC shows; the PC's token goes with every request. See playback/Devices for what it's used for.
 */
object PcLink {
    const val PORT = 47870
    private const val DISCOVER = "MusicDeck-Discover-1"
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
    /** For POST /phone, which the PC holds up to 25 s while there's nothing to do. */
    private val waiting = http.newBuilder().readTimeout(40, TimeUnit.SECONDS).build()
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

    private fun call(address: String, token: String?, path: String, body: String? = null, client: OkHttpClient = http): String {
        val b = Request.Builder().url(base(address) + path)
        if (!token.isNullOrEmpty()) b.header("Authorization", "Bearer $token")
        if (body != null) b.post(body.toRequestBody(jsonType))
        client.newCall(b.build()).execute().use { r ->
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

    /** What the PC plays. Blocks. */
    fun state(address: String, token: String): DeviceState = json.decodeFromString(DeviceState.serializer(), call(address, token, "/state"))

    /** One of the controls, on the PC. Blocks. */
    fun control(address: String, token: String, c: LinkCommand): String = call(address, token, "/control", json.encodeToString(LinkCommand.serializer(), c))

    /** The PC's queue; the PC stops and its controls come here. Blocks. */
    fun give(address: String, token: String): LinkQueue = json.decodeFromString(LinkQueue.serializer(), control(address, token, LinkCommand("give")))

    /** Tells the PC what the phone plays; with [wait], waits there (up to 25 s) for things to do. Blocks. */
    fun sync(address: String, token: String, state: DeviceState, wait: Boolean): List<LinkCommand> =
        json.decodeFromString(SyncAnswer.serializer(), call(address, token, "/phone", json.encodeToString(PhoneSync.serializer(), PhoneSync(state, wait)), if (wait) waiting else http)).commands

    fun cover(address: String, token: String): ByteArray? = runCatching {
        http.newCall(Request.Builder().url(base(address) + "/cover").header("Authorization", "Bearer $token").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() else null
        }
    }.getOrNull()
}
