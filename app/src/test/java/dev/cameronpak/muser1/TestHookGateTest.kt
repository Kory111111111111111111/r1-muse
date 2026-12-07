package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class TestHookGateTest {
    @Test fun rejectsNonDebugBuildsRegardlessOfKeyOrToggle() {
        assertFalse(TestHookGate.allow(isDebug = false, enabledInPrefs = true, expectedKey = "abc", providedKey = "abc"))
    }

    @Test fun rejectsMissingOrMismatchedKeyWhenPrefsDisabled() {
        assertFalse(TestHookGate.allow(isDebug = true, enabledInPrefs = false, expectedKey = "secret1234567890", providedKey = null))
        assertFalse(TestHookGate.allow(isDebug = true, enabledInPrefs = false, expectedKey = "secret1234567890", providedKey = ""))
        assertFalse(TestHookGate.allow(isDebug = true, enabledInPrefs = false, expectedKey = "secret1234567890", providedKey = "wrong"))
        assertFalse(TestHookGate.allow(isDebug = true, enabledInPrefs = false, expectedKey = "", providedKey = ""))
    }

    @Test fun acceptsValidPerInstallKeyOrExplicitToggleOnDebugBuild() {
        assertTrue(TestHookGate.allow(isDebug = true, enabledInPrefs = false, expectedKey = "secret1234567890", providedKey = "secret1234567890"))
        assertTrue(TestHookGate.allow(isDebug = true, enabledInPrefs = true, expectedKey = "secret1234567890", providedKey = null))
    }
}
