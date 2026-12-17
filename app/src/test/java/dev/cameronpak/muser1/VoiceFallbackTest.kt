package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class VoiceFallbackTest {
    @Test fun museAudioIsPlayedWhateverTheSetting() {
        assertEquals(VoiceFallback.Voice.MUSE, VoiceFallback.voice(museAudio = true, systemVoice = true))
        assertEquals(VoiceFallback.Voice.MUSE, VoiceFallback.voice(museAudio = true, systemVoice = false))
    }

    // Muse has no audio for a message it sends unprompted, and a download can fail.
    @Test fun withoutMuseAudioTheSystemVoiceReadsUnlessSwitchedOff() {
        assertEquals(VoiceFallback.Voice.SYSTEM, VoiceFallback.voice(museAudio = false, systemVoice = true))
        assertEquals(VoiceFallback.Voice.NONE, VoiceFallback.voice(museAudio = false, systemVoice = false))
    }

    @Test fun theSettingReadsAsItsTwoChoices() {
        assertEquals("System voice", VoiceFallback.label(true))
        assertEquals("Text only", VoiceFallback.label(false))
    }
}
