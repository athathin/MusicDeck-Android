package com.athathin.musicdeck

import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.LyricsIndex
import com.athathin.musicdeck.data.Play
import com.athathin.musicdeck.data.Shuffle
import com.athathin.musicdeck.data.Skips
import com.athathin.musicdeck.data.SmartLists
import com.athathin.musicdeck.data.SmartRules
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.TagCheck
import com.athathin.musicdeck.data.TagEdit
import com.athathin.musicdeck.data.Trim
import com.athathin.musicdeck.data.Trims
import com.athathin.musicdeck.playback.Alarm
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed, skips, smart playlists with rules, tag check, lyrics search and the alarm: the same files and answers as the PC (0.7.0). */
class MoreFeatureTest {
    private val music = Files.createTempDirectory("md-more").toFile()

    @Test fun speedIsKeptWithTheTrimLikeThePc() {
        Trims.root = { music }
        val song = Song("yt:speedsong001", "Slow me", "A", seconds = 200.0)
        Trims.setSpeed(song, 0.85, keepPitch = false)
        assertEquals(Trim(0, null, 0.85, false), Trims.forSong(song))
        // the PC's line, exactly
        assertTrue(Trims.file().readText().contains("yt:speedsong001\t0\t0\t0.85\t0\n"))
        Trims.set(song, 5_000, null)
        assertEquals(Trim(5_000, null, 0.85, false), Trims.forSong(song))
        Trims.setSpeed(song, 1.0, keepPitch = true)
        assertEquals(Trim(5_000, null), Trims.forSong(song))
        assertTrue(Trims.file().readText().contains("yt:speedsong001\t5000\t0\n"))
        // written by the PC: 1.25, pitch kept
        Trims.file().appendText("yt:pcsong000001\t0\t0\t1.25\t1\n")
        assertEquals(Trim(0, null, 1.25, true), Trims.forSong(Song("yt:pcsong000001", "B", "A")))
        Trims.set(song, 0, null)
        assertNull(Trims.forSong(song))
    }

    @Test fun skipsLikeThePc() {
        Skips.root = { music }
        val song = Song("yt:skipsong0001", "Skip Me", "Skip Artist")
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        Skips.add(song, now - day)
        Skips.add(song, now - 2 * day)
        Skips.add(song, now - 200 * day)
        // the PC's file
        File(Skips.folder(), "pc-desktop.tsv").writeText("2026-12-12T08:00:00Z\tSkip Artist\tSkip Me\tyt:skipsong0001\n")
        assertEquals(2 + (if (java.time.Instant.parse("2026-12-12T08:00:00Z").toEpochMilli() >= now - 90 * day) 1 else 0), Skips.counts(now - 90 * day)[song.nameKey])
        assertEquals(Triple("Skip Artist", "Skip Me", 4), Skips.top(null).first { it.second == "Skip Me" })
        // a file gone: the counts forget it
        File(Skips.folder(), "pc-desktop.tsv").delete()
        assertEquals(3, Skips.top(null).first { it.second == "Skip Me" }.third)
        assertEquals(1.0, Shuffle.weight(false, 0, now, 0), 1e-9)
        assertEquals(1 / 1.8, Shuffle.weight(false, 0, now, 2), 1e-9)
        assertEquals(0.3, Shuffle.weight(false, 0, now, 10), 1e-9)
    }

    @Test fun smartListsLikeThePc() {
        val rules = SmartRules(favorites = true, notPlayedDays = 30, maxSeconds = 240, artist = "Lorna, Spirit", order = "most", limit = 2, yearFrom = 2010)
        val text = SmartLists.format(rules)
        // the same file the PC writes
        assertEquals("favorites=1\nnotPlayedDays=30\nmaxSeconds=240\nartist=Lorna, Spirit\nyearFrom=2010\norder=most\nlimit=2\n", text)
        assertEquals(rules, SmartLists.parse(text))
        assertEquals("Favourites · by Lorna, Spirit · not played in 30 days · under 4:00 · from 2010 on · 2 songs at most", SmartLists.describe(rules))

        val now = System.currentTimeMillis()
        val day = 86_400_000L
        fun s(artist: String, title: String, seconds: Int, year: Int) = Song("/m/$title.mp3", title, artist, year = year, seconds = seconds.toDouble())
        val a = s("Lorna Shore", "A", 200, 2020); val b = s("Spiritbox", "B", 230, 2021); val c = s("Lorna Shore", "C", 300, 2020)
        val d = s("Spiritbox", "D", 200, 2021); val e = s("Lorna Shore", "E", 180, 2005); val f = s("Other", "F", 200, 2020); val g = s("Lorna Shore", "G", 190, 2019)
        val plays = SmartLists.playCounts(listOf(
            Play(now - 100 * day, 200.0, "Lorna Shore", "A", "", ""), Play(now - 90 * day, 200.0, "Lorna Shore", "A", "", ""), Play(now - 80 * day, 200.0, "Lorna Shore", "A", "", ""),
            Play(now - 60 * day, 230.0, "Spiritbox", "B", "", ""), Play(now - 50 * day, 230.0, "Spiritbox", "B", "", ""),
            Play(now - 7 * day, 200.0, "Spiritbox", "D", "", ""),
        ))
        val all = listOf(a, b, c, d, e, f, g)
        assertEquals(listOf("A", "B"), SmartLists.apply("x", rules, all, plays, { true }, now).map { it.title })
        assertEquals(listOf("B", "G"), SmartLists.apply("x", rules, all, plays, { it.title != "A" }, now).map { it.title })
        val random = SmartRules(order = "random")
        assertEquals(SmartLists.apply("r", random, all, plays, { false }, now).map { it.id }, SmartLists.apply("r", random, all.reversed(), plays, { false }, now).map { it.id })

        SmartLists.root = { music }
        SmartLists.save("Short favourites", SmartRules(favorites = true, maxSeconds = 200))
        assertTrue(File(music, ".musicdeck/smart/Short favourites.txt").exists())
        SmartLists.save("Short faves", SmartRules(maxSeconds = 200), "Short favourites")
        assertEquals(listOf("Short faves"), SmartLists.all().map { it.first })
        SmartLists.delete("Short faves")
        assertTrue(SmartLists.all().isEmpty())
    }

    @Test fun smartListPlaysKeepUpWithTheHistory() {
        History.root = { music }
        History.device = "phone-test"
        val song = Song("yt:cacheplays01", "Cache Plays", "Cache Artist")
        assertNull(SmartLists.playCounts()[song.nameKey])
        History.add(song)
        assertEquals(1, SmartLists.playCounts()[song.nameKey]?.plays)
        History.add(song)
        assertEquals(2, SmartLists.playCounts()[song.nameKey]?.plays)
    }

    @Test fun tagCheckLikeThePc() {
        fun s(file: String, artist: String, title: String) = Song(File(music, file).path, title, artist)
        val redLips = s("GTA - Red Lips (Aero Chord Remix).mp3", "GTA", "Red Lips (feat. Sam Bruno) - Skrillex Remix")
        val fine = s("GTA - Red Lips (Aero Chord Remix).m4a", "GTA", "Red Lips (feat. Sam Bruno) - Aero Chord Remix")
        val plain = s("Lorna Shore - Glenwood.mp3", "Lorna Shore", "Glenwood")
        val shortName = s("Glenwood.mp3", "Lorna Shore", "Glenwood (Live)")
        val otherArtist = s("Spiritbox - Holy Roller.mp3", "Lorna Shore", "Holy Roller")
        val feat = s("Skrillex - Bangarang.mp3", "Skrillex feat. Sirah", "Bangarang")
        val found = TagCheck.find(listOf(redLips, fine, plain, shortName, otherArtist, feat))
        assertEquals(2, found.size)
        assertEquals(TagEdit(title = "Red Lips (Aero Chord Remix)"), TagCheck.fixFor(found.single { it.song == redLips }))
        assertEquals(TagEdit(artist = "Spiritbox"), TagCheck.fixFor(found.single { it.song == otherArtist }))
        assertEquals(1, TagCheck.find(listOf(redLips, otherArtist), setOf(redLips.id)).size)
    }

    @Test fun lyricsSearchLikeThePc() {
        assertEquals("το μεγεθος μετραει", LyricsIndex.plain("Το Μέγεθος, Μετράει!"))
        val a = Song("a", "A"); val b = Song("b", "B")
        val la = listOf("I'm on the edge of glory", "And I'm hanging on a moment of truth")
        val lb = listOf("Το μέγεθος μετράει", "Πάντα")
        val entries = listOf(Triple(a, la, la.map(LyricsIndex::plain)), Triple(b, lb, lb.map(LyricsIndex::plain)))
        assertEquals(listOf(a to la[0]), LyricsIndex.match(entries, LyricsIndex.plain("edge of GLORY"), 10))
        assertEquals(listOf(b to lb[0]), LyricsIndex.match(entries, LyricsIndex.plain("μεγεθος μετραει"), 10))
        assertEquals(listOf(a to la[0]), LyricsIndex.match(entries, LyricsIndex.plain("glory and i'm"), 10))
        assertTrue(LyricsIndex.match(entries, LyricsIndex.plain("nowhere at all"), 10).isEmpty())
    }

    @Test fun alarmRingsAtTheNextSetDay() {
        val zone = ZoneId.of("Europe/Athens")
        val saturdayNoon = ZonedDateTime.of(2026, 12, 12, 12, 0, 0, 0, zone)   // a Saturday
        val weekdays = setOf(1, 2, 3, 4, 5)
        assertEquals(ZonedDateTime.of(2026, 12, 14, 7, 0, 0, 0, zone), Alarm.nextAt(7 * 60, weekdays, saturdayNoon))
        // once: later today, or tomorrow when the time has passed
        assertEquals(ZonedDateTime.of(2026, 12, 12, 13, 30, 0, 0, zone), Alarm.nextAt(13 * 60 + 30, emptySet(), saturdayNoon))
        assertEquals(ZonedDateTime.of(2026, 12, 13, 7, 0, 0, 0, zone), Alarm.nextAt(7 * 60, emptySet(), saturdayNoon))
        // today's day, but the time has passed: next week
        assertEquals(ZonedDateTime.of(2026, 12, 19, 7, 0, 0, 0, zone), Alarm.nextAt(7 * 60, setOf(6), saturdayNoon))
    }

    @Test fun devicesSendThePiecesThePcExpects() {
        // the queue window: 20 songs back, 200 ahead, inside the queue
        assertEquals(0 until 0, com.athathin.musicdeck.data.DeviceState.window(-1, 0))
        assertEquals(0 until 205, com.athathin.musicdeck.data.DeviceState.window(5, 500))
        assertEquals(280 until 500, com.athathin.musicdeck.data.DeviceState.window(300, 500))
        // the PC reads "do", "to" and "queue" (camelCase, like its own LinkCommand)
        val json = kotlinx.serialization.json.Json { explicitNulls = false }
        val text = json.encodeToString(com.athathin.musicdeck.data.LinkCommand.serializer(), com.athathin.musicdeck.data.LinkCommand("playAt", to = 7))
        assertEquals("""{"do":"playAt","to":7}""", text)
        val back = json.decodeFromString(com.athathin.musicdeck.data.LinkCommand.serializer(), """{"do":"take","queue":{"items":[{"path":"a.mp3","title":"A"}],"index":0,"position":12.5,"playing":true}}""")
        assertEquals(12.5, back.queue!!.position, 1e-9)
    }
}
