package com.athathin.musicdeck

import com.athathin.musicdeck.data.Tags
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** New tags go in by swapping the file for a new copy: whatever goes wrong, the song stays. */
class ReplaceTest {
    private val dir = File.createTempFile("replace", "").let { it.delete(); it.mkdirs(); it }
    private val song = File(dir, "a.opus").apply { writeText("old") }

    @Test fun theNewCopyTakesTheSongsPlace() {
        val new = File(dir, "new").apply { writeText("new") }
        assertTrue(Tags.replace(new, song))
        assertEquals("new", song.readText())
        assertEquals(listOf("a.opus"), dir.list()!!.toList())
    }

    @Test fun theSongStaysWhenTheNewCopyCantTakeItsPlace() {
        assertFalse(Tags.replace(File(dir, "not there"), song))
        assertEquals("old", song.readText())
        assertEquals(listOf("a.opus"), dir.list()!!.toList())
    }
}
