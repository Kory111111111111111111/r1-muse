package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrayPressTest {
    private val gap = 32f
    private val top = 200f

    @Test fun pressThatStartsOnAButtonActs() {
        val result = TrayPress.resolve(downIndex = 2, upIndex = 2, upY = 260f, top = top, dismissGap = gap)
        assertEquals(2, result.action)
        assertFalse(result.dismiss)
    }

    @Test fun dragFromOutsideOntoAButtonDoesNothing() {
        val result = TrayPress.resolve(downIndex = -1, upIndex = 2, upY = 260f, top = top, dismissGap = gap)
        assertNull(result.action)
        assertFalse(result.dismiss)
    }

    @Test fun releaseAboveTheButtonsDismissesTheTray() {
        val result = TrayPress.resolve(downIndex = 2, upIndex = -1, upY = top - gap - 1f, top = top, dismissGap = gap)
        assertNull(result.action)
        assertTrue(result.dismiss)
    }

    @Test fun releaseBelowTheButtonsKeepsTheTrayOpen() {
        val result = TrayPress.resolve(downIndex = 2, upIndex = -1, upY = top - gap + 1f, top = top, dismissGap = gap)
        assertNull(result.action)
        assertFalse(result.dismiss)
    }

    @Test fun draggingToAnotherButtonDoesNotActOnIt() {
        val result = TrayPress.resolve(downIndex = 1, upIndex = 3, upY = 260f, top = top, dismissGap = gap)
        assertNull(result.action)
        assertFalse(result.dismiss)
    }
}
