package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Test

class TrayStatusTest {
    @Test fun formats12And24HourClocks() {
        assertEquals("12:05", TrayStatus.formatTime(0, 5, twentyFourHour = false))
        assertEquals("00:05", TrayStatus.formatTime(0, 5, twentyFourHour = true))
        assertEquals("12:30", TrayStatus.formatTime(12, 30, twentyFourHour = false))
        assertEquals("12:30", TrayStatus.formatTime(12, 30, twentyFourHour = true))
        assertEquals("7:04", TrayStatus.formatTime(19, 4, twentyFourHour = false))
        assertEquals("19:04", TrayStatus.formatTime(19, 4, twentyFourHour = true))
    }

    @Test fun mapsNetworkConnectivityToSignalRings() {
        assertEquals(-1, TrayStatus.wifiRings(online = false, signalLevel = 3))
        assertEquals(-1, TrayStatus.wifiRings(online = false, signalLevel = null))
        assertEquals(3, TrayStatus.wifiRings(online = true, signalLevel = null))
        assertEquals(0, TrayStatus.wifiRings(online = true, signalLevel = 0))
        assertEquals(2, TrayStatus.wifiRings(online = true, signalLevel = 2))
        assertEquals(3, TrayStatus.wifiRings(online = true, signalLevel = 5))
    }
}
