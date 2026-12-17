package dev.cameronpak.muser1

/**
 * Whether the Muse tumbles over, and the screen with it, when the device is held upside down:
 * Settings > Appearance > Rotation.
 *
 * The app reads the motion sensor itself, so Android's rotation lock did not stop it. SYSTEM follows that
 * lock; ON and OFF ignore it.
 */
internal enum class Tumble(val stored: String, val label: String) {
    SYSTEM("system", "System"), ON("on", "On"), OFF("off", "Off");

    fun allowed(systemAutoRotate: Boolean) = when (this) { SYSTEM -> systemAutoRotate; ON -> true; OFF -> false }
    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(stored: String?) = entries.firstOrNull { it.stored == stored } ?: ON
    }
}
