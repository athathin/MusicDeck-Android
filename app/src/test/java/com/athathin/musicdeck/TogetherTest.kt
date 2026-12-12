package com.athathin.musicdeck

import com.athathin.musicdeck.playback.Together
import org.junit.Assert.assertEquals
import org.junit.Test

class TogetherTest {
    @Test
    fun clockUsesTheQuickestAnswer() {
        val c = Together.Clock()
        // the PC's clock is 5000 ms ahead; one slow answer (300 ms there and back, uneven) would make it look 5100
        c.add(sentMs = 1000, gotMs = 1020, pcAtMs = 6010.0)
        c.add(sentMs = 2000, gotMs = 2300, pcAtMs = 7250.0)
        assertEquals(5000.0, c.offset, 0.01)
        assertEquals(20.0, c.rtt, 0.01)
    }

    @Test
    fun expectedPosition() {
        // the PC said 10 s at its 6000 ms; now is phone 1500 = PC 6500: half a second further
        assertEquals(10_500.0, Together.expectedMs(10.0, 6000.0, true, 5000.0, 1500, 0), 0.01)
        assertEquals(10_000.0, Together.expectedMs(10.0, 6000.0, false, 5000.0, 1500, 0), 0.01)
        assertEquals(10_540.0, Together.expectedMs(10.0, 6000.0, true, 5000.0, 1500, 40), 0.01)
    }

    @Test
    fun speed() {
        assertEquals(1f, Together.speedFor(20.0))
        assertEquals(0.98f, Together.speedFor(80.0), 0.0001f)   // phone ahead: slower
        assertEquals(1.02f, Together.speedFor(-80.0), 0.0001f)
        assertEquals(0.97f, Together.speedFor(250.0), 0.0001f)
    }
}
