package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

/** The Setup check verdicts: pure functions, so the branches are pinned without a device. */
class SetupDoctorLogicTest {
    @Test fun homePassesOnlyWhenHolder() {
        assertTrue(SetupDoctorLogic.home(true, 0).verdict!!); assertTrue(SetupDoctorLogic.home(true, 3).verdict!!)
        val taken = SetupDoctorLogic.home(false, 1)
        assertFalse(taken.verdict!!); assertEquals(SetupDoctorLogic.ACTION_FIX_HOME, taken.action)
    }
    @Test fun rabbitFailsWithTheInstalledNames() {
        assertTrue(SetupDoctorLogic.rabbit(emptyList()).verdict!!)
        val found = SetupDoctorLogic.rabbit(listOf("tech.rabbit.r1launcher.r1"))
        assertFalse(found.verdict!!); assertTrue(found.detail.contains("tech.rabbit.r1launcher.r1")); assertTrue(found.detail.contains("pm disable-user"))
    }
    @Test fun keymapIsUntestedUntilProbedThenPassesOnlyWhenAKeyArrived() {
        val untested = SetupDoctorLogic.keymap(false, false)
        assertEquals(null, untested.verdict); assertEquals(SetupDoctorLogic.ACTION_TEST_KEYMAP, untested.action)
        assertTrue(SetupDoctorLogic.keymap(true, true).verdict!!)
        val missing = SetupDoctorLogic.keymap(true, false)
        assertFalse(missing.verdict!!); assertEquals(SetupDoctorLogic.ACTION_KEYMAP_HELP, missing.action)
        assertTrue(missing.detail.contains("power key")) // the explanation names the actual symptom
    }
    @Test fun networkFailsOnlyWhenOffline() {
        assertTrue(SetupDoctorLogic.network(true).verdict!!); assertEquals("", SetupDoctorLogic.network(true).action)
        assertFalse(SetupDoctorLogic.network(false).verdict!!); assertEquals(SetupDoctorLogic.ACTION_OPEN_NETWORK, SetupDoctorLogic.network(false).action)
    }
}
