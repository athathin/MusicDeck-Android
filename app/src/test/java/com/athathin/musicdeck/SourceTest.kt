package com.athathin.musicdeck

import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Sources
import com.athathin.musicdeck.data.Spotify
import com.athathin.musicdeck.data.Streaming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo

/** The same cases as the PC's SourceTests: both apps must read each other's playlists. */
class SourceTest {
    @Test fun songIdsInLinks() {
        val cases = mapOf(
            "https://www.youtube.com/watch?v=2pScWD7ay1I" to "yt:2pScWD7ay1I",
            "https://soundcloud.com/daft-punk-id/daft-punk-one-more-time" to "sc:daft-punk-id/daft-punk-one-more-time",
            "https://soundcloud.com/daft-punk-id/daft-punk-one-more-time?si=abc&utm_source=x" to "sc:daft-punk-id/daft-punk-one-more-time",
            "https://soundcloud.com/daftpunkofficialmusic/sets/homework" to null,
            "https://soundcloud.com/discover/sets" to null,
            "https://gunshipmusic.bandcamp.com/track/woken-furies" to "bc:gunshipmusic.bandcamp.com/track/woken-furies",
            "https://gunshipmusic.bandcamp.com/album/dark-all-day" to null,
            "https://open.spotify.com/track/0KZi2EIPlUGzm75Mcp9MGo?si=1" to "sp:0KZi2EIPlUGzm75Mcp9MGo",
            "https://open.spotify.com/intl-de/track/0KZi2EIPlUGzm75Mcp9MGo" to "sp:0KZi2EIPlUGzm75Mcp9MGo",
            "../Artist/Song.mp3" to null,
            "Daft Punk/One More Time.mp3" to null,
        )
        for ((link, id) in cases) assertEquals(link, id, Streaming.songIdFromLink(link))
        for (id in listOf("sc:daft-punk-id/daft-punk-one-more-time", "bc:gunshipmusic.bandcamp.com/track/woken-furies", "sp:0KZi2EIPlUGzm75Mcp9MGo", "yt:2pScWD7ay1I")) {
            val s = Song(id, "x")
            assertTrue(s.isStream)
            assertEquals(id, Streaming.songIdFromLink(Streaming.link(s.streamId)))
        }
    }

    @Test fun listLinks() {
        val cases = mapOf(
            "https://www.youtube.com/playlist?list=PLabc" to "https://www.youtube.com/playlist?list=PLabc",
            "https://soundcloud.com/daftpunkofficialmusic/sets/homework-25th-anniversary?si=1" to "https://soundcloud.com/daftpunkofficialmusic/sets/homework-25th-anniversary",
            "https://soundcloud.com/daft-punk-id/daft-punk-one-more-time" to null,
            "https://GunshipMusic.bandcamp.com/album/dark-all-day?from=x" to "https://gunshipmusic.bandcamp.com/album/dark-all-day",
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x" to "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            "https://open.spotify.com/album/4m2880jivSbbyEGAKfITCa" to "https://open.spotify.com/album/4m2880jivSbbyEGAKfITCa",
            "https://open.spotify.com/track/0KZi2EIPlUGzm75Mcp9MGo" to null,
            "daft punk" to null,
        )
        for ((text, url) in cases) assertEquals(text, url, Streaming.listUrl(text))
    }

    @Test fun loudnessLikeThePc() {
        assertEquals(1.0, com.athathin.musicdeck.data.Loudness.gain(-16.0, 0.5), 0.001)
        assertEquals(Math.pow(10.0, -4 / 20.0), com.athathin.musicdeck.data.Loudness.gain(-12.0, 1.0), 0.001)
        assertEquals(Math.pow(10.0, 9 / 20.0), com.athathin.musicdeck.data.Loudness.gain(-40.0, 0.05), 0.001)
        assertEquals(0.98 / 0.7, com.athathin.musicdeck.data.Loudness.gain(-22.0, 0.7), 0.001)
        val parsed = com.athathin.musicdeck.data.Loudness.parse("# MusicDeck loudness\nArtist/Song.mp3\t1234\t-9.50\t0.9990\nbad line\n")
        assertEquals(Triple(1234L, -9.5, 0.999), parsed["artist/song.mp3"])
        assertEquals(1, parsed.size)
    }

    @Test fun bandcampUploader() {
        assertEquals("Shawn Zen" to "A tribute to Gunship", Sources.uploader("from A tribute to Gunship by Shawn Zen"))
        assertEquals("GUNSHIP" to "", Sources.uploader("by GUNSHIP"))
        assertEquals("GUNSHIP" to "", Sources.uploader("GUNSHIP"))
    }

    @Test fun spotifyPage() {
        val html = """<html><script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"type":"playlist","name":"Mix","trackList":[
            {"uri":"spotify:track:0KZi2EIPlUGzm75Mcp9MGo","title":"VOGUE (feat. Tame Impala & FKA Twigs)","subtitle":"Don Toliver,\u00a0Tame Impala","duration":187906},
            {"uri":"spotify:episode:xyz","title":"A podcast","subtitle":"Someone","duration":1000},
            {"uri":"spotify:track:4cOdK2wGLETKBW3PvgPWqT","title":"One More Time","subtitle":"Daft Punk","duration":320357}]}}}}}}</script></html>"""
        val (title, songs) = Spotify.read(html)
        assertEquals("Mix", title)
        assertEquals(2, songs.size)
        assertEquals("sp:0KZi2EIPlUGzm75Mcp9MGo", songs[0].id)
        assertEquals("Don Toliver", songs[0].artist)
        assertEquals(187.906, songs[0].seconds, 0.001)
        assertEquals("VOGUE", Spotify.bare(songs[0].title))
        assertEquals("Bohemian Rhapsody", Spotify.bare("Bohemian Rhapsody - Remastered 2011"))
        val wanted = Song("sp:x", "One More Time", "Daft Punk", seconds = 320.0)
        val found = listOf(
            Song("yt:aaaaaaaaaaa", "One More Time (Live 2007)", "Daft Punk", seconds = 330.0),
            Song("yt:bbbbbbbbbbb", "Something else", "Someone", seconds = 320.0),
            Song("yt:ccccccccccc", "One More Time", "Daft Punk", seconds = 322.0),
        )
        assertEquals("yt:ccccccccccc", Spotify.best(wanted, found)!!.id)
        assertEquals(listOf("YouTube", "SoundCloud", "Bandcamp", "Spotify"), listOf("yt:aaaaaaaaaaa", "sc:a/b", "bc:a.bandcamp.com/track/b", "sp:x").map { Song(it, "").sourceName })
    }

    /** Against SoundCloud, Bandcamp and Spotify, only with MUSICDECK_LIVE set. */
    @Test fun liveSources() {
        if (System.getenv("MUSICDECK_LIVE") == null) return
        Streaming.start()
        val sc = Streaming.search("daft punk one more time", "soundcloud")
        println("LIVE soundcloud ${sc.size}: " + sc.take(3).joinToString { "${it.id} ${it.artist} - ${it.title} ${it.seconds}" })
        assertTrue(sc.isNotEmpty() && sc.all { it.id.startsWith("sc:") && !Sources.isPreview(it) })
        val info = StreamInfo.getInfo(ServiceList.SoundCloud, Streaming.link(sc[0].id))
        println("LIVE soundcloud streams: " + info.audioStreams.joinToString { "${it.deliveryMethod} ${it.format} ${it.codec} ${it.averageBitrate}" })
        val url = Streaming.audioUrl(sc[0].streamId)
        println("LIVE soundcloud url: ${url.take(100)}")
        val playlist = Streaming.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { it.body?.string().orEmpty() }
        assertTrue(playlist.take(200), playlist.startsWith("#EXTM3U"))

        val bc = Streaming.search("gunship dark all day", "bandcamp")
        println("LIVE bandcamp ${bc.size}: " + bc.take(3).joinToString { "${it.id} ${it.artist} - ${it.title}" })
        assertTrue(bc.isNotEmpty() && bc.all { it.id.startsWith("bc:") && !it.artist.startsWith("from ") })
        val (album, tracks) = Streaming.list("https://gunshipmusic.bandcamp.com/album/dark-all-day")
        println("LIVE bandcamp album '$album' ${tracks.size}: ${tracks.first()}")
        assertTrue(tracks.size >= 5)
        val mp3 = Streaming.audioUrl(tracks[0].streamId)
        assertTrue(mp3, mp3.contains("bcbits.com"))
        assertNotNull(Streaming.coverUrl(tracks[0]))

        val (name, sp) = Spotify.open("https://open.spotify.com/album/4m2880jivSbbyEGAKfITCa")
        assertEquals("Random Access Memories", name)
        assertEquals(13, sp.size)
        Spotify.init(java.nio.file.Files.createTempDirectory("sp").toFile())
        val m = Spotify.match(sp[0])
        println("LIVE spotify ${sp[0].title} → ${m.id} ${m.artist} - ${m.title} ${m.seconds}s vs ${sp[0].seconds}s")
        assertTrue(m.isYouTube && kotlin.math.abs(m.seconds - sp[0].seconds) < 15)
        assertNotNull(Streaming.coverUrl(sp[0]))
        val all = Streaming.search("gunship", "all")
        println("LIVE all: " + all.take(9).joinToString { it.sourceName })
        assertTrue(all.any { it.isYouTube } && all.any { it.id.startsWith("sc:") } && all.any { it.id.startsWith("bc:") })
    }

    @Test fun hlsPieces() {
        val list = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:10,\nseg/1.m4s\n#EXTINF:10,\nhttps://cdn.example/2.m4s\n#EXT-X-ENDLIST\n"
        assertEquals(listOf("https://a.example/x/init.mp4", "https://a.example/x/seg/1.m4s", "https://cdn.example/2.m4s"),
            com.athathin.musicdeck.data.Hls.pieces(list, "https://a.example/x/playlist.m3u8"))
        assertTrue(runCatching { com.athathin.musicdeck.data.Hls.pieces("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\na.ts", "https://a.example/") }.isFailure)
    }

    /** Saves a SoundCloud song's pieces into one file (live, with MUSICDECK_LIVE). */
    @Test fun liveSoundCloudSave() {
        if (System.getenv("MUSICDECK_LIVE") == null) return
        Streaming.start()
        val url = com.athathin.musicdeck.data.Sources.saveUrl("sc:hephestosmusic/super-mario-world-game-over")
        val out = java.io.File.createTempFile("scsave", ".m4a")
        var last = 0
        kotlinx.coroutines.runBlocking { com.athathin.musicdeck.data.Hls.save(url, out) { last = it } }
        val head = out.readBytes().copyOfRange(4, 8).toString(Charsets.US_ASCII)
        println("LIVE soundcloud save: ${out.length() / 1024} KB, starts with $head")
        assertEquals("ftyp", head)
        assertEquals(100, last)
        assertTrue(out.length() > 1_000_000)
        // one index for the whole song, and the header knows its length
        val bytes = out.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertEquals(1, Regex("sidx").findAll(text).count())
        val mvhd = text.indexOf("mvhd") + 4
        val ms = java.nio.ByteBuffer.wrap(bytes).getInt(mvhd + 16).toLong() and 0xFFFFFFFFL
        println("LIVE soundcloud save length: ${ms / 1000.0} s")
        assertTrue(ms > 20_000)
        out.delete()
    }

    /** MUSICDECK_FMP4_SAMPLE=a joined SoundCloud .m4a: fixed exactly like the PC fixes it (its .fixed.m4a next to it). */
    @Test fun fmp4LikeThePc() {
        val path = System.getenv("MUSICDECK_FMP4_SAMPLE") ?: return
        val mine = com.athathin.musicdeck.data.Fmp4.whole(java.io.File(path).readBytes())
        val pc = java.io.File(path.removeSuffix(".m4a") + ".fixed.m4a").readBytes()
        assertTrue(mine.contentEquals(pc))
        val plain = "not an mp4".toByteArray()
        assertTrue(com.athathin.musicdeck.data.Fmp4.whole(plain) === plain)
    }
}
