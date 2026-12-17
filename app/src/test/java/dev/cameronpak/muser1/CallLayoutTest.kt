package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class CallLayoutTest {
    @Test fun theWholeAvatarIsOnScreenFromEarsToFeet() {
        // Measured on a call: the avatar runs from about 8.5% to 86.5% of the picture's height.
        val p = CallLayout.picture(480, 640)
        val head = p.top + p.height * .085f; val feet = p.top + p.height * .865f
        assertTrue("head at $head", head >= 6f); assertTrue("feet at $feet", feet <= 634f)
        assertTrue("fills the height", feet - head >= 600f)
    }
    @Test fun thePictureIsCentredAndNeverWiderThanTheScreen() {
        val p = CallLayout.picture(480, 640)
        assertTrue(p.width in 440..480); assertEquals((480 - p.width) / 2, p.left); assertEquals(p.width * 768 / 448, p.height)
        val wide = CallLayout.picture(800, 480)
        assertTrue(wide.width < 800); assertEquals((800 - wide.width) / 2, wide.left)
    }
    @Test fun theTimerCountsMinutesAndSeconds() {
        assertEquals("0:00", CallLayout.timer(0)); assertEquals("0:42", CallLayout.timer(42_900))
        assertEquals("5:07", CallLayout.timer(307_000)); assertEquals("1:02:03", CallLayout.timer(3_723_000))
        assertEquals("0:00", CallLayout.timer(-5))
    }
}
