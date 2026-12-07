package dev.cameronpak.muser1

import java.security.MessageDigest

/**
 * Guards the `r1_test` intent hook on MainActivity so third-party apps cannot inject turns or fake messages.
 *
 * Hooks are allowed only on debug-flagged builds, and only when the owner explicitly enables test hooks in
 * preferences or the caller presents the app-private per-install token (readable via `adb shell run-as`).
 */
internal object TestHookGate {
    fun allow(isDebug: Boolean, enabledInPrefs: Boolean, expectedKey: String?, providedKey: String?): Boolean {
        if (!isDebug) return false
        if (enabledInPrefs) return true
        if (expectedKey.isNullOrBlank() || providedKey.isNullOrBlank()) return false
        return MessageDigest.isEqual(
            expectedKey.toByteArray(Charsets.UTF_8),
            providedKey.toByteArray(Charsets.UTF_8)
        )
    }
}
