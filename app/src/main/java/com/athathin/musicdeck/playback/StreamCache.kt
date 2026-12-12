package com.athathin.musicdeck.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.athathin.musicdeck.data.Downloads
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Streaming
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Played streams kept on the phone (YouTube, and Bandcamp songs not saved): playing one again starts at once, with no
 * look-up, no download, and no internet. Kept by song and quality (the addresses expire); least recently played go first
 * when the cache is full. SoundCloud isn't kept: it comes as a list of pieces whose addresses expire.
 *
 * A song half kept in one format must not be finished from another (YouTube sometimes gives a different one): the format
 * each song was kept in is remembered, and a different one drops it and plays it fresh (Engine's retry).
 */
@OptIn(UnstableApi::class)
object StreamCache {
    private var cache: SimpleCache? = null
    private lateinit var dir: File
    private val formats = ConcurrentHashMap<String, String>()
    private val formatsFile get() = File(dir, "formats.tsv")
    var quality: () -> String = { "normal" }

    /** Opens the cache ([maxMb] 0: off, nothing kept). Once, at start. */
    fun start(context: Context, maxMb: Int) {
        dir = File(context.filesDir, "stream-cache")
        if (maxMb <= 0) return
        cache = SimpleCache(File(dir, "media"), LeastRecentlyUsedCacheEvictor(maxMb * 1024L * 1024L), StandaloneDatabaseProvider(context))
        runCatching {
            formatsFile.takeIf { it.exists() }?.forEachLine { l -> l.split('\t').takeIf { it.size == 2 }?.let { formats[it[0]] = it[1] } }
        }
    }

    val on get() = cache != null

    /** Bytes kept now. */
    fun usedBytes(): Long = cache?.cacheSpace ?: 0L

    /** Drops everything kept. */
    fun clear() {
        val c = cache ?: return
        for (k in c.keys.toList()) runCatching { c.removeResource(k) }
        formats.clear()
        runCatching { formatsFile.delete() }
    }

    /** Streams worth keeping: YouTube, and Bandcamp songs not saved. */
    fun wants(uri: Uri): Boolean = when (uri.scheme) {
        "ytstream" -> true
        "mdstream" -> uri.getQueryParameter("id").orEmpty().let { id ->
            id.startsWith(Streaming.BANDCAMP) && Downloads.fileFor(Song(id, id))?.let { File(it).exists() } != true
        }
        else -> false
    }

    fun keyOf(uri: Uri) = uri.toString() + "|" + quality()

    /**
     * Called with the address a kept song was just looked up at: when it's a different format from what's kept, the kept
     * part is dropped and this fails, so the Engine plays the song again from scratch.
     */
    fun checkFormat(uri: Uri, resolved: String) {
        val c = cache ?: return
        val key = keyOf(uri)
        val now = formatOf(resolved)
        val was = formats[key]
        if (was == now) return
        formats[key] = now
        saveFormats()
        if (was != null) {
            runCatching { c.removeResource(key) }
            throw IOException("The song came in another format; playing it fresh.")
        }
    }

    /** What identifies the bytes at an address: YouTube's format and length, or the address without its expiring parts. */
    internal fun formatOf(url: String): String {
        val u = Uri.parse(url)
        if (u.host.orEmpty().endsWith("googlevideo.com")) return "itag=${u.getQueryParameter("itag")}&clen=${u.getQueryParameter("clen")}"
        return (u.host ?: "") + (u.path ?: "")
    }

    @Synchronized private fun saveFormats() {
        runCatching {
            dir.mkdirs()
            formatsFile.writeText(formats.entries.joinToString("") { "${it.key}\t${it.value}\n" })
        }
    }

    /** The data source the player uses: kept streams through the cache, everything else as it was. */
    fun factory(upstream: DataSource.Factory): DataSource.Factory {
        val c = cache ?: return upstream
        val cached = CacheDataSource.Factory().setCache(c).setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory { spec -> keyOf(spec.uri) }
        return DataSource.Factory { Router(cached.createDataSource(), upstream.createDataSource()) }
    }

    /** Sends each opening to the cache or straight on. */
    private class Router(private val cached: DataSource, private val plain: DataSource) : DataSource {
        private var current: DataSource? = null
        override fun addTransferListener(transferListener: TransferListener) { cached.addTransferListener(transferListener); plain.addTransferListener(transferListener) }
        override fun open(dataSpec: DataSpec): Long {
            val d = if (wants(dataSpec.uri)) cached else plain
            current = d
            return d.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)
        override fun getUri(): Uri? = current?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()
        override fun close() { try { current?.close() } finally { current = null } }
    }
}
