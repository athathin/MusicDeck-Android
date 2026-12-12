package com.athathin.musicdeck

import com.athathin.musicdeck.data.Duplicates
import com.athathin.musicdeck.data.Id3Tags
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.SavedLinks
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Trim
import com.athathin.musicdeck.data.Trims
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Trims, playlist folders, duplicates and credits: the same files and answers as the PC (0.6.0). */
class FeatureTest {
    private val music = Files.createTempDirectory("md-features").toFile()

    @Test fun trimsLikeThePc() {
        Trims.root = { music }
        SavedLinks.root = { music }
        val stream = Song("yt:trimvideo01", "Long intro", "A", seconds = 300.0)
        val file = Song(File(music, "Trim/Song.mp3").path, "Song", "A", seconds = 200.0)
        Trims.set(stream, 12_500, 280_000)
        Trims.set(file, 0, 190_000)
        assertEquals(Trim(12_500, 280_000), Trims.forSong(stream))
        assertEquals(Trim(0, 190_000), Trims.forSong(file))
        assertTrue(Trims.file().readText().contains("Trim/Song.mp3\t0\t190000\n"))
        // the PC's line reads the same; a saved copy uses its stream's trim
        val saved = File(music, "Downloads/A - Long intro.m4a").path
        SavedLinks.add(saved, "yt:trimvideo01")
        assertEquals(12_500L, Trims.forSong(Song(saved, "Long intro", "A"))!!.startMs)
        Trims.set(stream, 0, null)
        assertNull(Trims.forSong(stream))
        assertEquals(65_000L, Trims.parse("1:05")); assertEquals(65_500L, Trims.parse("65.5")); assertEquals(-1L, Trims.parse("a:b")); assertNull(Trims.parse(""))
        assertEquals("1:05", Trims.show(65_000)); assertEquals("1:05.5", Trims.show(65_500))
    }

    @Test fun foldersLikeThePc() {
        Playlists.root = { music }
        val song = Song("yt:foldersong01", "B", "A", seconds = 100.0)
        Playlists.write("Folder test", listOf(song))
        Playlists.setFolder("Folder test", "Gym")
        assertTrue(File(music, "Playlists/Folder test.m3u8").readText().startsWith("#EXTM3U\n#MUSICDECK-FOLDER:Gym\n"))
        Playlists.write("Folder test", listOf(song, song.copy(id = "yt:foldersong02")))
        assertEquals("Gym", Playlists.get("Folder test")!!.folder)
        assertEquals(listOf("Gym"), Playlists.folders())
        Playlists.renameFolder("Gym", "")
        assertEquals("", Playlists.get("Folder test")!!.folder)
    }

    @Test fun duplicatesLikeThePc() {
        Playlists.root = { music }
        val a = File(music, "Dupes/a.mp3").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        val b = File(music, "Dupes/Downloads/b.mp3").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        File(b.parentFile, "b.lrc").writeText("[00:01.00]words")
        val songs = listOf(
            Song(a.path, "Red Lips", "GTA", seconds = 222.0),
            Song(b.path, "Red lips.", "gta", seconds = 224.0),
            Song(File(music, "Dupes/live.mp3").path, "Red Lips", "GTA", seconds = 300.0),
            Song("yt:dupestream01", "Red Lips", "GTA", seconds = 222.0),
        )
        val sizes = mapOf(a.path to 3_000_000L, b.path to 8_000_000L)
        val group = Duplicates.find(songs) { sizes[it.id] ?: 1 }.single()
        assertEquals(listOf(b.path, a.path), group.map { it.id })
        Playlists.write("Dupes", listOf(songs[1]))
        assertEquals(listOf(b.path), Duplicates.keep(group[1], group))
        assertFalse(b.exists())
        assertTrue(File(a.parentFile, "a.lrc").exists())
        assertEquals(a.path, Playlists.get("Dupes")!!.songs[0].id)
    }

    @Test fun id3TextFramesForCredits() {
        fun frame(id: String, body: ByteArray) = ByteArrayOutputStream().apply {
            write(id.toByteArray()); write(byteArrayOf(0, 0, (body.size shr 8).toByte(), body.size.toByte(), 0, 0)); write(body)
        }.toByteArray()
        fun utf16(vararg s: String) = byteArrayOf(1) + s.flatMap { (it.toByteArray(Charsets.UTF_16LE).let { b -> byteArrayOf(-1, -2) + b + byteArrayOf(0, 0) }).toList() }.toByteArray()
        val frames = frame("TCOM", byteArrayOf(0) + "Writer One".toByteArray()) +
            frame("TIPL", utf16("producer", "Prod Person", "engineer", "Someone")) +
            frame("TXXX", byteArrayOf(3) + "LABEL".toByteArray() + byteArrayOf(0) + "Some Label".toByteArray())
        val size = frames.size
        val header = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, (size shr 21 and 0x7F).toByte(), (size shr 14 and 0x7F).toByte(), (size shr 7 and 0x7F).toByte(), (size and 0x7F).toByte())
        val f = File(music, "credits.mp3").apply { writeBytes(header + frames + ByteArray(100)) }
        val t = Id3Tags.texts(f)
        assertEquals(listOf("Writer One"), t["TCOM"])
        assertEquals(listOf("producer", "Prod Person", "engineer", "Someone"), t["TIPL"])
        assertEquals(listOf("Some Label"), t["TXXX:LABEL"])
    }
}
