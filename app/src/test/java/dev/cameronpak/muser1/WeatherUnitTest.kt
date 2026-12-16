package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Test

class WeatherUnitTest {
    @Test fun celsiusIsRoundedNotTruncated() {
        assertEquals(24, WeatherSettings.show(23.6, WeatherUnit.CELSIUS))
        assertEquals(-3, WeatherSettings.show(-2.6, WeatherUnit.CELSIUS))
    }

    @Test fun fahrenheitConvertsFromTheRawApiValue() {
        assertEquals(32, WeatherSettings.show(0.0, WeatherUnit.FAHRENHEIT))
        assertEquals(74, WeatherSettings.show(23.6, WeatherUnit.FAHRENHEIT))
        assertEquals(75, WeatherSettings.show(24.0, WeatherUnit.FAHRENHEIT))
        assertEquals(100, WeatherSettings.show(37.8, WeatherUnit.FAHRENHEIT))
        assertEquals(27, WeatherSettings.show(-2.6, WeatherUnit.FAHRENHEIT))
    }
}
