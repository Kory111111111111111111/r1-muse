package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class TumbleTest {
    @Test fun systemFollowsAndroidsAutoRotate() {
        assertTrue(Tumble.SYSTEM.allowed(systemAutoRotate = true))
        assertFalse(Tumble.SYSTEM.allowed(systemAutoRotate = false))
    }

    @Test fun onAndOffIgnoreAndroidsSetting() {
        for (system in listOf(true, false)) { assertTrue(Tumble.ON.allowed(system)); assertFalse(Tumble.OFF.allowed(system)) }
    }

    @Test fun nothingStoredOrSomethingUnknownMeansOn() {
        assertEquals(listOf(Tumble.ON, Tumble.ON, Tumble.ON, Tumble.SYSTEM, Tumble.ON, Tumble.OFF),
            listOf(null, "", "sideways", "system", "on", "off").map(Tumble::of))
    }

    @Test fun theSettingStepsThroughItsThreeValuesAndStoresThem() {
        assertEquals(listOf(Tumble.ON, Tumble.OFF, Tumble.SYSTEM), listOf(Tumble.SYSTEM, Tumble.ON, Tumble.OFF).map { it.next() })
        for (value in Tumble.entries) assertEquals(value, Tumble.of(value.stored))
        assertEquals(listOf("System", "On", "Off"), Tumble.entries.map { it.label })
    }
}
