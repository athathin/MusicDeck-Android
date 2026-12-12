package com.athathin.musicdeck

import com.athathin.musicdeck.data.Shuffle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ShuffleTest {
    @Test
    fun sameArtistIsntPlayedTwiceInARow() {
        val songs = (0 until 6).map { "A" to it } + (0 until 4).map { "B" to it } + listOf("" to 0, "" to 1)
        repeat(200) { seed ->
            val list = Shuffle.smart(songs, { 1.0 }, { it.first }, Random(seed))
            assertEquals(songs.sortedBy { it.toString() }, list.sortedBy { it.toString() })
            for (i in 1 until list.size) if (list[i].first.isNotEmpty()) assertNotEquals(list[i - 1].first, list[i].first)
        }
    }

    @Test
    fun keepsTheFirstSongFirst() {
        val list = mutableListOf("A", "A", "B", "A")
        Shuffle.spreadArtists(list, { it }, keepFirst = true)
        assertEquals("A", list[0])
        assertEquals(listOf("A", "B", "A", "A"), list)
    }

    @Test
    fun heavierSongsComeEarlier() {
        var first0 = 0.0
        var first1 = 0.0
        repeat(2000) { seed ->
            val list = Shuffle.smart((0 until 10).toList(), { if (it == 0) 4.0 else if (it == 1) 0.25 else 1.0 }, { "artist$it" }, Random(seed))
            first0 += list.indexOf(0)
            first1 += list.indexOf(1)
        }
        assertTrue(first0 / 2000 < 2.5)
        assertTrue(first1 / 2000 > 6.5)
    }

    @Test
    fun weights() {
        val now = 1_800_000_000_000L
        assertEquals(1.0, Shuffle.weight(false, 0, now), 1e-9)
        assertEquals(1.6, Shuffle.weight(true, 0, now), 1e-9)
        assertEquals(0.25, Shuffle.weight(false, now - 2 * 3600_000L, now), 1e-9)
        assertEquals(0.6, Shuffle.weight(false, now - 2 * 24 * 3600_000L, now), 1e-9)
        assertEquals(1.0, Shuffle.weight(false, now - 5 * 24 * 3600_000L, now), 1e-9)
    }
}
