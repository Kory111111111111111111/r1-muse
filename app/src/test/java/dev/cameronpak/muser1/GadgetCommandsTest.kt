package dev.cameronpak.muser1

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GadgetCommandsTest {
    @Test fun cardsStatusAndClockBelongToTheDevice() {
        assertTrue(GadgetCommands.isDeviceUi("display.show_briefing"))
        assertTrue(GadgetCommands.isDeviceUi("display.show_weather"))
        assertTrue(GadgetCommands.isDeviceUi("display.show_score"))
        assertTrue(GadgetCommands.isDeviceUi("display.show_card"))
        assertTrue(GadgetCommands.isDeviceUi("device.status"))
        assertTrue(GadgetCommands.isDeviceUi("clock.set_timer"))
        assertTrue(GadgetCommands.isDeviceUi("clock.set_alarm"))
        assertTrue(GadgetCommands.isDeviceUi("clock.cancel_all"))
    }

    @Test fun appsAndFilesKeepTheirOwnHandler() {
        assertFalse(GadgetCommands.isDeviceUi("app.run"))
        assertFalse(GadgetCommands.isDeviceUi("files.put"))
        assertFalse(GadgetCommands.isDeviceUi("device.guide"))
        assertFalse(GadgetCommands.isDeviceUi("display.show_image"))
    }
}
