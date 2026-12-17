package dev.cameronpak.muser1

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test fun comparesDottedNumbers() {
        assertTrue(UpdateCheck.isNewer("1.3", "1.2"))
        assertTrue(UpdateCheck.isNewer("1.10", "1.9"))
        assertTrue(UpdateCheck.isNewer("v2.0", "1.9.9"))
        assertTrue(UpdateCheck.isNewer("1.2.1", "1.2"))
    }
    @Test fun sameOrOlderIsNotNewer() {
        assertFalse(UpdateCheck.isNewer("1.2", "1.2"))
        assertFalse(UpdateCheck.isNewer("1.2", "1.2.0"))
        assertFalse(UpdateCheck.isNewer("1.1", "1.2"))
        assertFalse(UpdateCheck.isNewer("1.2", "1.2-offline-demo"))
        assertFalse(UpdateCheck.isNewer("", "1.2"))
        assertFalse(UpdateCheck.isNewer("latest", "1.2"))
    }
}
