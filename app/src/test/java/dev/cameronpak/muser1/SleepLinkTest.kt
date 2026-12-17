package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class SleepLinkTest {
    @Test fun anOpenLinkGetsAKeepAliveAndAShortWake() =
        assertEquals(SleepLink.Beat(keepAlive = true, reconnect = false, awakeMs = 10_000), SleepLink.beat(connected = true, connecting = false))

    @Test fun aLostLinkIsReconnectedWithALongerWake() =
        assertEquals(SleepLink.Beat(keepAlive = false, reconnect = true, awakeMs = 30_000), SleepLink.beat(connected = false, connecting = false))

    @Test fun aReconnectAlreadyUnderWayIsNotStartedAgain() =
        assertEquals(SleepLink.Beat(keepAlive = false, reconnect = false, awakeMs = 30_000), SleepLink.beat(connected = false, connecting = true))

    @Test fun withTheScreenOnAFailureIsRetriedAsBefore() {
        assertEquals(SleepLink.Lost(retryNow = true, awakeMs = 0), SleepLink.lost(dark = false, wasUp = true))
        assertEquals(SleepLink.Lost(retryNow = true, awakeMs = 0), SleepLink.lost(dark = false, wasUp = false))
    }

    @Test fun inTheDarkALinkThatDropsIsBroughtBackAtOnce() =
        assertEquals(SleepLink.Lost(retryNow = true, awakeMs = 30_000), SleepLink.lost(dark = true, wasUp = true))

    // Muse asleep or no network all night: one attempt per beat, and nothing keeps the processor up in between.
    @Test fun inTheDarkAFailedAttemptWaitsForTheNextBeat() =
        assertEquals(SleepLink.Lost(retryNow = false, awakeMs = 0), SleepLink.lost(dark = true, wasUp = false))

    @Test fun theBeatStaysWellInsideTheSilenceTheServerAccepted() {
        assertEquals(5 * 60_000L, SleepLink.BEAT_MS) // ten minutes of silence were always survived on the device
        assertTrue(SleepLink.BEAT_AWAKE_MS < SleepLink.RECONNECT_AWAKE_MS && SleepLink.RECONNECT_AWAKE_MS < SleepLink.BEAT_MS)
    }
}
