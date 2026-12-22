package com.athathin.musicdeck

import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.Id3Tags
import com.athathin.musicdeck.data.Lyrics
import com.athathin.musicdeck.data.Mp4Tags
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.SavedLinks
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.TagEdit
import com.athathin.musicdeck.data.Tags
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagsTest {
    /** The text frames of an ID3v2 tag (enough to check what was written). */
    private fun frames(f: File): Map<String, ByteArray> {
        val b = f.readBytes()
        assertEquals("ID3", String(b, 0, 3))
        val v4 = b[3].toInt() == 4
        fun ss(o: Int) = ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)
        fun i32(o: Int) = java.nio.ByteBuffer.wrap(b, o, 4).int
        val size = ss(6)
        val out = LinkedHashMap<String, ByteArray>()
        var at = 10
        while (at + 10 <= 10 + size && b[at].toInt() != 0) {
            val len = if (v4) ss(at + 4) else i32(at + 4)
            out[String(b, at, 4)] = b.copyOfRange(at + 10, at + 10 + len)
            at += 10 + len
        }
        return out
    }

    private fun text(body: ByteArray): String = when (body[0].toInt()) {
        1 -> String(body, 3, body.size - 3, Charsets.UTF_16LE)
        3 -> String(body, 1, body.size - 1, Charsets.UTF_8)
        else -> String(body, 1, body.size - 1, Charsets.ISO_8859_1)
    }.trimEnd('\u0000')

    private val audio = ByteArray(5000) { (it * 7).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xFB.toByte() }

    @Test fun id3WithoutATagGetsOne() {
        val f = File.createTempFile("notag", ".mp3").apply { writeBytes(audio) }
        assertTrue(Tags.write(f, TagEdit(title = "Woken Furies", artist = "GUNSHIP", comment = "https://x", cover = byteArrayOf(1, 2, 3))))
        val fr = frames(f)
        assertEquals("Woken Furies", text(fr.getValue("TIT2")))
        assertEquals("GUNSHIP", text(fr.getValue("TPE1")))
        assertTrue(fr.containsKey("APIC") && fr.containsKey("COMM"))
        // the sound is untouched, right after the tag
        val b = f.readBytes()
        assertArrayEquals(audio, b.copyOfRange(b.size - audio.size, b.size))
        f.delete()
    }

    @Test fun id3KeepsLyricsAndOtherFramesAndFitsInPlace() {
        val lyrics = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) + "la la".toByteArray()
        fun frame(id: String, body: ByteArray) = id.toByteArray() + java.nio.ByteBuffer.allocate(4).putInt(body.size).array() + byteArrayOf(0, 0) + body
        val tag = frame("TIT2", byteArrayOf(0) + "Old".toByteArray()) + frame("USLT", lyrics) + frame("TPE2", byteArrayOf(0) + "Band".toByteArray())
        val room = tag.size + 500
        val f = File.createTempFile("tagged", ".mp3")
        f.writeBytes("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, (room shr 7).toByte(), (room and 0x7F).toByte()) + tag + ByteArray(500) + audio)
        val before = f.length()
        assertTrue(Tags.write(f, TagEdit(title = "New", album = "Album", year = "2014", track = 3, genre = "Synthwave")))
        assertEquals(before, f.length())                 // written in the old tag's room
        val fr = frames(f)
        assertEquals("New", text(fr.getValue("TIT2")))
        assertEquals("Band", text(fr.getValue("TPE2")))
        assertEquals("3", text(fr.getValue("TRCK")))
        assertEquals("2014", text(fr.getValue("TYER")))
        assertEquals("la la", Lyrics.id3Lyrics(f))
        // removing: an empty value takes the frame away
        assertTrue(Tags.write(f, TagEdit(album = "", track = 0)))
        assertFalse(frames(f).containsKey("TALB") || frames(f).containsKey("TRCK"))
        val b = f.readBytes()
        assertArrayEquals(audio, b.copyOfRange(b.size - audio.size, b.size))
        f.delete()
    }

    @Test fun id3TooBigForTheRoomRewritesTheFile() {
        val f = File.createTempFile("small", ".mp3")
        f.writeBytes("ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, 20) + ByteArray(20) + audio)
        assertTrue(Id3Tags.write(f, TagEdit(title = "T", cover = ByteArray(3000) { 9 })))
        assertEquals(4, f.readBytes()[3].toInt())          // 2.4 stays 2.4
        assertEquals("T", text(frames(f).getValue("TIT2")))
        val b = f.readBytes()
        assertArrayEquals(audio, b.copyOfRange(b.size - audio.size, b.size))
        f.delete()
    }

    /** MUSICDECK_ID3_FILE=a copy of a real MP3: tagged here, then checked on the PC with TagLib and Windows. */
    @Test fun realMp3() {
        val f = File(System.getenv("MUSICDECK_ID3_FILE") ?: return)
        val cover = File(f.parentFile, "cover.jpg").takeIf { it.exists() }?.readBytes()
        assertTrue(Tags.write(f, TagEdit(title = "Τίτλος Test", artist = "Artist Test", album = "Album Test", year = "2021", track = 7, genre = "Hip hop", cover = cover)))
    }

    @Test fun mp4MergeKeepsOtherTags() {
        fun box(type: String, body: ByteArray) = java.nio.ByteBuffer.allocate(8).putInt(body.size + 8).put(type.toByteArray(Charsets.ISO_8859_1)).array() + body
        val f = File.createTempFile("merge", ".m4a")
        f.writeBytes(box("ftyp", ByteArray(8)) + box("moov", box("mvhd", ByteArray(100))) + box("mdat", "AUDIO".toByteArray()))
        assertTrue(Mp4Tags.write(f, TagEdit(title = "One", artist = "A", album = "Al", cover = byteArrayOf(5))))
        assertTrue(Mp4Tags.write(f, TagEdit(title = "Two", genre = "House", track = 4)))
        val s = String(f.readBytes(), Charsets.ISO_8859_1)
        assertEquals("Two", Mp4Tags.readTitle(f))
        assertTrue("©ART" in s && "©alb" in s && "covr" in s && "©gen" in s && "trkn" in s)
        assertEquals(1, Regex("©nam").findAll(s).count())
        assertTrue(s.endsWith("AUDIO"))
        f.delete()
    }

    @Test fun aDeletedSavedCopyPlaysItsStreamAgain() {
        val root = Files.createTempDirectory("saved").toFile()
        Playlists.root = { root }
        SavedLinks.root = { root }
        History.device = "phone-test"
        val saved = File(root, "Downloads/GUNSHIP - Woken Furies.mp3").apply { parentFile!!.mkdirs(); writeBytes(audio) }
        SavedLinks.add(saved.path, "bc:gunshipmusic.bandcamp.com/track/woken-furies")
        Playlists.write("Night", listOf(Song(saved.canonicalPath, "Woken Furies", "GUNSHIP", seconds = 307.0)))
        assertTrue(File(root, "Playlists/Night.m3u8").readText().contains("../Downloads/GUNSHIP - Woken Furies.mp3"))
        saved.delete()
        val song = Playlists.get("Night")!!.songs.single()
        assertEquals("bc:gunshipmusic.bandcamp.com/track/woken-furies", song.id)
        assertEquals("GUNSHIP", song.artist)
        // another device saving it a minute ago means its copy is probably on its way
        assertFalse(SavedLinks.savedElsewhereJustNow(song.id))
        File(root, ".musicdeck/saved/pc-desk.tsv").writeText("Downloads/x.m4a\tsc:a/b\t${System.currentTimeMillis()}\n")
        File(root, ".musicdeck/saved/pc-desk.tsv").setLastModified(System.currentTimeMillis() - 3600_000)   // (synced: older than this phone's)
        assertTrue(SavedLinks.savedElsewhereJustNow("sc:a/b"))
        assertNull(SavedLinks.streamFor(File(root, "Elsewhere.mp3").path))
        root.deleteRecursively()
    }
}
