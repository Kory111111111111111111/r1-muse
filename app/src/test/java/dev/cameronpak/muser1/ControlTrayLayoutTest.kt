package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class ControlTrayLayoutTest {
    @Test fun fiveButtonsFitWithoutOverlapAt320Dpi() {
        val m = TrayLayout.compute(width = 480, height = 640, count = 5, density = 2.0f)
        assertTrue("gap must be positive at 320dpi, was ${m.gap}", m.gap >= 8f)
        assertTrue(m.size in 32f..120f)
        for (i in 0 until 5) {
            val left = TrayLayout.leftAt(m, i)
            val right = left + m.size
            assertTrue(left >= 0f)
            assertTrue(right <= 480f)
            if (i > 0) {
                val prevRight = TrayLayout.leftAt(m, i - 1) + m.size
                assertTrue("button $i overlapped button ${i - 1}", left >= prevRight + 7f)
            }
        }
    }

    @Test fun buttonsScaleUpCappedAt160DpiAndStayCentered() {
        val m = TrayLayout.compute(width = 480, height = 640, count = 5, density = 1.0f)
        assertEquals(60f, m.size, 0.01f)
        assertEquals(18f, m.gap, 0.01f)
        val total = 5 * m.size + 4 * m.gap
        assertEquals((480f - total) / 2f, m.left, 0.01f)
    }

    @Test fun handlesEmptyOrSingleOrSixItemsCleanly() {
        val empty = TrayLayout.compute(480, 640, 0, 2.0f)
        assertEquals(0f, empty.size, 0.01f)
        val single = TrayLayout.compute(480, 640, 1, 2.0f)
        assertEquals(120f, single.size, 0.01f)
        assertEquals(180f, single.left, 0.5f)
        val six = TrayLayout.compute(480, 640, 6, 2.0f)
        assertTrue(six.gap >= 0f)
        assertTrue(TrayLayout.leftAt(six, 5) + six.size <= 480f)
    }
}
