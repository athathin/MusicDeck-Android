package com.athathin.musicdeck

import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.Listening
import com.athathin.musicdeck.data.Play
import com.athathin.musicdeck.playback.LiveLyrics
import com.athathin.musicdeck.data.Lyrics
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningTest {
    private val zone = ZoneId.of("Europe/Athens")

    @Test fun statisticsLikeThePc() {
        val today = LocalDate.of(2032, 6, 16)   // a Wednesday
        fun p(day: LocalDate, hour: Int, artist: String, title: String, sec: Double, device: String) =
            Play(day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(), sec, artist, title, "", "x", device)
        val plays = listOf(
            p(today, 9, "Band", "Hit", 180.0, "pc-desk"),
            p(today.minusDays(1), 22, "Band", "Hit", 180.0, "phone-pixel"),
            p(today.minusDays(2), 8, "Other", "Song", 240.0, "phone-pixel"),
            p(today.minusDays(7), 0, "Band", "B-side", 120.0, "pc-desk"),
            p(today.minusDays(7 * 11 + 2), 0, "Old", "Tune", 600.0, "pc-desk"),
            p(today.minusDays(200), 0, "Ancient", "Thing", 300.0, "pc-desk"),
        )
        val all = Listening.of(plays, null, today, zone)
        assertEquals(6, all.plays)
        assertEquals(Triple("Hit", "Band", 2), all.topSongs[0])
        assertEquals(12, all.weeks.size)
        assertEquals(LocalDate.of(2032, 6, 14), all.weeks.last().first)
        assertEquals(10.0, all.weeks.last().second, 0.001)
        assertEquals(2.0, all.weeks[10].second, 0.001)
        assertEquals(10.0, all.weeks[0].second, 0.001)
        assertEquals(3, all.streak)
        assertEquals(7.0, all.phoneMinutes, 0.001)
        val month = Listening.of(plays, today.minusDays(28).atStartOfDay(zone).toInstant().toEpochMilli(), today, zone)
        assertEquals(4, month.plays)
        assertEquals(2, Listening.of(plays.drop(1), null, today, zone).streak)
    }

    @Test fun historySinceKnowsTheDevice() {
        val root = Files.createTempDirectory("hist").toFile()
        History.root = { root }
        val dir = File(root, ".musicdeck/history").apply { mkdirs() }
        File(dir, "pc-desk-2033-02.tsv").writeText("2033-02-03T10:00:00Z\t60\tA\tT\t\tx.m4a\n2033-01-31T10:00:00Z\t60\tA\tOld\t\tx.m4a\n")
        File(dir, "phone-pixel8pro-2033-02.tsv").writeText("2033-02-04T10:00:00Z\t60\tA\tT\t\tx.m4a\n")
        File(dir, "pc-desk-2032-12.tsv").writeText("2032-12-04T10:00:00Z\t60\tA\tT\t\tx.m4a\n")
        val plays = History.since(java.time.Instant.parse("2033-02-01T00:00:00Z").toEpochMilli())
        assertEquals(2, plays.size)
        assertTrue(plays.any { it.onPc && it.device == "pc-desk" } && plays.any { it.device == "phone-pixel8pro" && !it.onPc })
        assertEquals(4, History.since(null).size)
        root.deleteRecursively()
    }

    @Test fun carLineSkipsGapsAndUntimed() {
        val l = Lyrics.parse("[00:01.00]First\n[00:05.00]\n[00:08.00]Third", "test")!!
        assertNull(LiveLyrics.lineOf(l, 500))
        assertEquals("First", LiveLyrics.lineOf(l, 1200))
        assertNull(LiveLyrics.lineOf(l, 6000))     // an empty line: nothing shown
        assertEquals("Third", LiveLyrics.lineOf(l, 9000))
        assertNull(LiveLyrics.lineOf(Lyrics.parse("just words", "test"), 9000))
    }
}

class LyricsMatchTest {
    @Test fun likeThePc() {
        assertEquals("dark light", Lyrics.searchTitle("dark light (slowed + reverb) [432Hz]"))
        assertEquals("Sweater Weather", Lyrics.searchTitle("Sweater Weather (Sped Up)"))
        assertTrue(Lyrics.isSpeedVariant("Song - nightcore"))
        assertTrue(!Lyrics.isSpeedVariant("Reverb") && Lyrics.searchTitle("Reverb") == "Reverb")
        val original = "[00:10.00]one\n[01:00.50]two"
        val found = listOf(Lyrics.Found("Song", null, "plain", 200.0), Lyrics.Found("Song", original, null, 200.0), Lyrics.Found("Song", "[00:01.00]other", null, 150.0))
        assertEquals("[00:12.50]one\n[01:15.62]two", Lyrics.choose(found, 250.0, true))
        assertEquals(original, Lyrics.choose(found, 201.0, false))
        assertEquals("[00:01.00]other", Lyrics.choose(found, 150.0, true))
    }

    @Test fun downloadedFileNamingAnotherRemix() {
        assertEquals("Το Μέγεθος Μετράει", Lyrics.searchTitle("Το Μέγεθος Μετράει (Lyric Video, Official)"))
        assertEquals("Red Lips - Skrillex Remix", Lyrics.searchTitle("Red Lips (feat. Sam Bruno) - Skrillex Remix"))
        assertEquals("Song", Lyrics.searchTitle("Song ft. Someone"))
        assertEquals("aero chord remix", Lyrics.versionOf("Red Lips (Aero Chord Remix)"))
        assertEquals("remix skrillex", Lyrics.versionOf("Red Lips (feat. Sam Bruno) (Skrillex Remix)"))
        assertEquals("", Lyrics.versionOf("Red Lips (feat. Sam Bruno)"))
        val song = com.athathin.musicdeck.data.Song("/sdcard/Music/GTA - Red Lips (Aero Chord Remix).mp3", "Red Lips (feat. Sam Bruno) - Skrillex Remix", "GTA", seconds = 222.0)
        val titles = Lyrics.titlesFor(song)
        assertEquals(listOf("Red Lips (Aero Chord Remix)", "Red Lips - Skrillex Remix"), titles)
        val found = listOf(
            Lyrics.Found("Red Lips (feat. Sam Bruno) (Skrillex Remix)", "[00:05.70]skrillex", null, 223.0),
            Lyrics.Found("Red Lips (Aero Chord Remix)", "[00:16.45]aero", null, 222.0),
            Lyrics.Found("Red Lips", "[00:06.85]original", null, 222.0),
        )
        assertEquals("[00:16.45]aero", Lyrics.choose(found, 222.0, false, Lyrics.versionOf(titles.first())))
        assertEquals("[00:06.85]original", Lyrics.choose(found, 222.0, false, ""))
    }
}
