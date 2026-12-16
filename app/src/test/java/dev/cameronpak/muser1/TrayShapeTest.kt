package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrayShapeTest {
    private val density = 2f

    @Test fun restUsesSixteenDp() {
        // M3 medium square button: 16dp corners at rest. At density 2 that is 32px.
        assertEquals(32f, TrayShape.corner(size = 120f, pressed = 0f, density = density), .001f)
    }

    @Test fun pressingTightensToTwelveDp() {
        // M3 medium square button: 12dp corners while pressed, so 24px at density 2.
        assertEquals(24f, TrayShape.corner(size = 120f, pressed = 1f, density = density), .001f)
        assertTrue("pressed corners must be tighter", TrayShape.corner(120f, 1f, density) < TrayShape.corner(120f, 0f, density))
    }

    @Test fun radiusNeverExceedsHalfTheButton() {
        // An 8px button cannot take a 32px corner: half its size is 4px.
        assertEquals(4f, TrayShape.corner(size = 8f, pressed = 0f, density = density), .001f)
        // 40px button, half-pressed: 14dp is 28px, but half the button is 20px.
        assertEquals(20f, TrayShape.corner(size = 40f, pressed = .5f, density = density), .001f)
    }

    @Test fun pressAmountIsClamped() {
        assertEquals(TrayShape.corner(120f, 1f, density), TrayShape.corner(120f, 4f, density), .001f)
        assertEquals(TrayShape.corner(120f, 0f, density), TrayShape.corner(120f, -2f, density), .001f)
    }
}
