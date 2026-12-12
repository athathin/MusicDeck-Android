package com.athathin.musicdeck

import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.LinkQueue
import com.athathin.musicdeck.data.LinkSong
import com.athathin.musicdeck.data.Lyrics
import com.athathin.musicdeck.data.Roundup
import com.athathin.musicdeck.data.Mp4Tags
import com.athathin.musicdeck.data.TagEdit
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Streaming
import com.athathin.musicdeck.playback.Engine
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    @Test fun timedLyrics() {
        val l = Lyrics.parse("[ti:x]\n[offset:500]\n[00:01.00]one\n[00:03.50][00:10.00]two\n[00:05]three", "t")!!
        assertTrue(l.timed)
        assertEquals(listOf(500L, 3000L, 4500L, 9500L), l.lines.map { it.first })
        assertEquals("two", l.lines[1].second)
        assertEquals(-1, l.lineAt(100))
        assertEquals(1, l.lineAt(3200))
    }

    @Test fun plainLyrics() {
        val l = Lyrics.parse("\nHello\n\nWorld\n\n", "t")!!
        assertFalse(l.timed)
        assertEquals(listOf("Hello", "", "World"), l.lines.map { it.second })
        assertNull(Lyrics.parse("[ar:x]\n", "t"))
    }

    @Test fun usltFromMp3() {
        val text = "la la".toByteArray()
        val frame = byteArrayOf(3, 'e'.code.toByte(), 'n'.code.toByte(), 'g'.code.toByte(), 0) + text
        val header = "USLT".toByteArray() + byteArrayOf(0, 0, 0, frame.size.toByte(), 0, 0)
        val tag = header + frame
        val f = File.createTempFile("lyrics", ".mp3")
        f.writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, tag.size.toByte()) + tag + ByteArray(100))
        assertEquals("la la", Lyrics.id3Lyrics(f))
        f.delete()
    }

    @Test fun links() {
        assertEquals("dQw4w9WgXcQ", Streaming.idFromLink("https://youtu.be/dQw4w9WgXcQ?si=abc"))
        assertEquals("dQw4w9WgXcQ", Streaming.idFromLink("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD"))
        assertNull(Streaming.idFromLink("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("Song", Streaming.cleanTitle("Song (Official Music Video)"))
        assertEquals("Artist" to "Title", Song.split("Artist - Title"))
    }

    @Test fun playlistRoundTrip() {
        val root = Files.createTempDirectory("md").toFile()
        Playlists.root = { root }
        File(root, "A/b.mp3").apply { parentFile!!.mkdirs(); writeText("x") }
        val local = Song(File(root, "A/b.mp3").canonicalPath, "Bee", "Ay", seconds = 61.4)
        val stream = Song(Song.STREAM + "dQw4w9WgXcQ", "Never", "Rick", seconds = 213.0)
        Playlists.write("Mix", listOf(local, stream))
        val text = File(root, "Playlists/Mix.m3u8").readText()
        assertTrue(text, text.contains("#EXTINF:61,Ay - Bee\n../A/b.mp3\n"))
        assertTrue(text.contains("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        // what the PC writes: relative with forward slashes
        File(root, "Playlists/Pc.m3u8").writeText("#EXTM3U\n#EXTINF:213,Rick - Never\nhttps://youtu.be/dQw4w9WgXcQ\n#EXTINF:10,Gone - Song\n../Missing/song.mp3\n")
        val pc = Playlists.get("Pc")!!
        assertEquals(listOf("yt:dQw4w9WgXcQ", File(root, "Missing/song.mp3").canonicalPath), pc.songs.map { it.id })
        assertEquals("Gone", pc.songs[1].artist)
        assertTrue(pc.songs[1].missing)
        assertTrue(Playlists.validName("Road trip"))
        assertFalse(Playlists.validName("a/b"))
        root.deleteRecursively()
    }

    @Test fun eqCurve() {
        val g = listOf(0.0, 0.0, 0.0, 0.0, 0.0, 6.0, 0.0, 0.0, 0.0, 0.0)
        assertEquals(6.0, Engine.curveAt(g, 1000.0), 1e-9)
        assertEquals(3.0, Engine.curveAt(g, Math.sqrt(500.0 * 1000.0)), 1e-9)
        assertEquals(0.0, Engine.curveAt(g, 20.0), 1e-9)
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).apply { writeInt(body.size + 8); write(type.toByteArray(Charsets.ISO_8859_1)); write(body) }
        return out.toByteArray()
    }

    @Test fun mp4TagsMoveChunkOffsets() {
        // ftyp, moov(trak/mdia/minf/stbl/stco pointing into mdat), mdat
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1))
        fun moov(offset: Int): ByteArray {
            val stco = box("stco", java.nio.ByteBuffer.allocate(12).putInt(0).putInt(1).putInt(offset).array())
            return box("moov", box("trak", box("mdia", box("minf", box("stbl", stco)))))
        }
        val audio = "AUDIODATA".toByteArray()
        val firstMoov = moov(0)
        val audioAt = ftyp.size + firstMoov.size + 8
        val file = java.io.File.createTempFile("tags", ".m4a")
        file.writeBytes(ftyp + moov(audioAt) + box("mdat", audio))

        assertTrue(Mp4Tags.write(file, TagEdit(title = "Glenwood", artist = "Lorna Shore", comment = "https://www.youtube.com/watch?v=2pScWD7ay1I", cover = byteArrayOf(1, 2, 3))))
        val bytes = file.readBytes()
        assertEquals("Glenwood", Mp4Tags.readTitle(file))
        // the chunk offset still points at the audio
        val stco = String(bytes, Charsets.ISO_8859_1).indexOf("stco")
        val newOffset = java.nio.ByteBuffer.wrap(bytes, stco + 12, 4).int
        assertEquals("AUDIODATA", String(bytes, newOffset, 9))
        // writing again replaces the tags rather than adding more
        assertTrue(Mp4Tags.write(file, TagEdit(title = "Glenwood 2", artist = "Lorna Shore", comment = "", cover = null)))
        val again = String(file.readBytes(), Charsets.ISO_8859_1)
        assertEquals(1, Regex("udta").findAll(again).count())
        assertEquals("Glenwood 2", Mp4Tags.readTitle(file))
        val off2 = java.nio.ByteBuffer.wrap(file.readBytes(), again.indexOf("stco") + 12, 4).int
        assertEquals("AUDIODATA", String(file.readBytes(), off2, 9))
        file.delete()
    }

    /** Tags a real YouTube file (only with MUSICDECK_TAG_FILE set; the PC then checks it with TagLib and Windows). */
    @Test fun mp4TagsOnARealFile() {
        val path = System.getenv("MUSICDECK_TAG_FILE") ?: return
        val f = File(path)
        assertTrue(Mp4Tags.write(f, TagEdit(title = "To the Hellfire", artist = "Lorna Shore", comment = "https://www.youtube.com/watch?v=qyYmS_iBcy4", cover = ByteArray(2000) { (it % 251).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() })))
        assertEquals("To the Hellfire", Mp4Tags.readTitle(f))
    }

    @Test fun followedPlaylistKeepsItsLink() {
        val root = Files.createTempDirectory("md").toFile()
        Playlists.root = { root }
        val a = Song("yt:aaaaaaaaaaa", "One", "A", seconds = 100.0)
        val b = Song("yt:bbbbbbbbbbb", "Two", "B", seconds = 120.0)
        Playlists.write("Followed", listOf(a, b), "https://www.youtube.com/playlist?list=PLxyz" to listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc"))
        Playlists.removeAt("Followed", listOf(0))
        val back = Playlists.get("Followed")!!
        assertEquals("https://www.youtube.com/playlist?list=PLxyz", back.source)
        assertEquals(3, back.seen.size)
        assertEquals(listOf("yt:bbbbbbbbbbb"), back.songs.map { it.id })
        // the PC's file reads the same
        val pc = File(Playlists.folder(), "FromPc.m3u8")
        pc.writeText("#EXTM3U\r\n#MUSICDECK-SOURCE:https://www.youtube.com/playlist?list=PLabc\r\n#MUSICDECK-SEEN:aaaaaaaaaaa\r\n#EXTINF:100,A - One\r\nhttps://www.youtube.com/watch?v=aaaaaaaaaaa\r\n")
        val fromPc = Playlists.get("FromPc")!!
        assertEquals("https://www.youtube.com/playlist?list=PLabc", fromPc.source)
        assertEquals(1, fromPc.songs.size)
        Playlists.write("Followed", back.songs, "" to emptyList())
        assertEquals(null, Playlists.get("Followed")!!.source)
        assertEquals("https://www.youtube.com/playlist?list=PL1", Streaming.listUrl("https://music.youtube.com/playlist?list=PL1"))
        assertEquals(null, Streaming.listUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RDdQw4w9WgXcQ"))
    }

    @Test fun historyAndRoundup() {
        val root = Files.createTempDirectory("md").toFile()
        History.root = { root }
        History.device = "phone-test"
        val utc = java.time.ZoneId.of("UTC")
        fun at(y: Int, m: Int, d: Int, h: Int) = java.time.ZonedDateTime.of(y, m, d, h, 0, 0, 0, utc).toInstant().toEpochMilli()
        val hit = Song("yt:aaaaaaaaaaa", "Hit", "Band", seconds = 180.0)
        History.add(hit, at(2031, 3, 5, 20))
        History.add(hit, at(2031, 3, 6, 20))
        History.add(Song("yt:bbbbbbbbbbb", "Song", "Other", seconds = 240.0), at(2031, 7, 1, 12))
        History.add(hit, at(2030, 7, 1, 12))
        // the PC's file, synced over (its format, CRLF-free like the PC writes)
        File(History.folder(), "pc-desk-2031-03.tsv").writeText("2031-03-07T21:00:00Z\t180\tBand\tHit\t\tBand - Hit.m4a\n")
        val plays = History.read(2031, utc)
        assertEquals(4, plays.size)
        val r = Roundup.of(2031, plays, utc)
        assertEquals(2, r.songs)
        assertEquals(Triple("Hit", "Band", 3), r.topSongs[0])
        assertEquals(13, Math.round(r.minutes).toInt())
        assertEquals(20, r.busiestHour)
        assertEquals(listOf(2031, 2030), History.years())
    }

    @Test fun linkSongsResolve() {
        val root = Files.createTempDirectory("md").toFile()
        File(root, "Band").mkdirs()
        val f = File(root, "Band/x.mp3").apply { writeText("not really") }
        val byName = mapOf("someone|mine" to Song("/elsewhere/mine.mp3", "Mine", "Someone"))
        assertEquals("yt:dQw4w9WgXcQ", LinkSong(yt = "dQw4w9WgXcQ", artist = "Rick", title = "Never").resolve(root, emptyMap())!!.id)
        assertEquals("/elsewhere/mine.mp3", LinkSong(path = "PC/only.m4a", artist = "Someone", title = "Mine").resolve(root, byName)!!.id)
        assertEquals(null, LinkSong(path = "../../etc/passwd", title = "x").resolve(root, emptyMap()))
        assertEquals("Band/x.mp3", LinkSong.of(Song(f.canonicalPath, "x"), root).path)
        val q = kotlinx.serialization.json.Json.decodeFromString(LinkQueue.serializer(),
            """{"items":[{"path":"Band/Band - One.wav","artist":"Band","title":"One","album":"","seconds":20}],"index":0,"position":9.23,"playing":false}""")
        assertEquals(9.23, q.position, 0.001)
    }

    @Test fun levelerBringsQuietUpAndLoudDown() {
        fun run(value: Short): Short {
            val l = com.athathin.musicdeck.playback.Leveler()
            l.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48000, 2, androidx.media3.common.C.ENCODING_PCM_16BIT))
            l.flush()
            var last: Short = 0
            repeat(130) {   // thirteen seconds in 0.1 s pieces
                val buf = java.nio.ByteBuffer.allocateDirect(9600 * 2).order(java.nio.ByteOrder.nativeOrder())
                repeat(9600) { buf.putShort(value) }
                buf.flip()
                l.queueInput(buf)
                val out = l.output
                last = out.getShort(out.limit() - 2)
            }
            return last
        }
        val quiet = run((0.04 * 32767).toInt().toShort()) / 32767.0
        val loud = run((0.6 * 32767).toInt().toShort()) / 32767.0
        assertTrue("quiet $quiet", quiet in 0.10..0.12)
        assertTrue("loud $loud", loud in 0.14..0.18)
    }

    /** Against YouTube and LRCLIB, only with MUSICDECK_LIVE set. */
    @Test fun liveMixPlaylistAndLyrics() {
        if (System.getenv("MUSICDECK_LIVE") == null) return
        val mix = Streaming.mix("2pScWD7ay1I")
        assertTrue("mix ${mix.size}", mix.size >= 10)
        assertTrue(mix.none { it.streamId == "2pScWD7ay1I" })
        val (title, songs) = Streaming.list("https://www.youtube.com/playlist?list=PLKYuRaCNVxElwmUUM4EJbYce-nLAKpcag")
        assertTrue(title, title.contains("Nothingness"))
        assertTrue(songs.isNotEmpty())
        Lyrics.cacheDir = Files.createTempDirectory("lyr").toFile()
        val l = Lyrics.online(Song("yt:2pScWD7ay1I", "Glenwood", "Lorna Shore", seconds = 565.0))
        assertTrue(l != null && l.timed && l.lines.last().first > 300_000)
        println("LIVE mix=${mix.size} list=${songs.size} '$title' lyrics=${l!!.lines.size}")
    }

    @Test fun backupServers() {
        val u = "https://rr2---sn-fpoqixaa5n-n3be.googlevideo.com/videoplayback?expire=1&mn=sn-fpoqixaa5n-n3be%2Csn-ajnv45-5p&ms=aub"
        assertEquals(listOf(u, "https://rr2---sn-ajnv45-5p.googlevideo.com/videoplayback?expire=1&mn=sn-fpoqixaa5n-n3be%2Csn-ajnv45-5p&ms=aub"), Streaming.servers(u))
        assertEquals(listOf("https://example.com/x"), Streaming.servers("https://example.com/x"))
    }
}
