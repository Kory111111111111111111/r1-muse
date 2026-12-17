package dev.cameronpak.muser1

/**
 * Which voice reads a message when "Muse's own voice" is on.
 *
 * Muse only has audio for a reply the gadget asked for in voice mode. A message Muse sends unprompted has
 * none, and a download can fail. Android's voice then read it, in the display language whatever the
 * language of the text. Settings > Agent > Without Muse's voice lets the owner keep that or have such
 * messages shown without being read.
 */
internal object VoiceFallback {
    enum class Voice { MUSE, SYSTEM, NONE }

    fun voice(museAudio: Boolean, systemVoice: Boolean) = when {
        museAudio -> Voice.MUSE
        systemVoice -> Voice.SYSTEM
        else -> Voice.NONE
    }

    fun label(systemVoice: Boolean) = if (systemVoice) "System voice" else "Text only"
}
