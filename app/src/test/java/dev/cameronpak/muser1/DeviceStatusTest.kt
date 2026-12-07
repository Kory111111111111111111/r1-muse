package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class DeviceStatusTest {
    @Test fun formatsBatteryNotesAndSkipsOffClockEntries() {
        val entries = listOf(
            ClockEntry(id = "t1", kind = "timer", due = 100_000L, state = "active", title = "Tea"),
            ClockEntry(id = "t2", kind = "timer", due = 10_000L, state = "off", title = "Done"),
            ClockEntry(id = "a1", kind = "alarm", due = 200_000L, state = "active", weekdays = true, hour = 7, minute = 30, title = "Wake"),
            ClockEntry(id = "a2", kind = "alarm", due = 300_000L, state = "off", hour = 9, minute = 0, title = "Off"),
        )
        val out = DeviceStatusFormatter.build(
            batteryPercent = 82,
            charging = true,
            quietMode = false,
            queuedVoiceNotes = 2,
            entries = entries,
            remainingMs = { if (it.id == "t1") 45_200L else -500L }
        )
        assertEquals(82, out.getInt("battery_percent"))
        assertTrue(out.getBoolean("charging"))
        assertFalse(out.getBoolean("quiet_mode"))
        assertEquals(2, out.getInt("queued_voice_notes"))
        val timers = out.getJSONArray("timers")
        assertEquals(1, timers.length())
        assertEquals("Tea", timers.getJSONObject(0).getString("title"))
        assertEquals(45L, timers.getJSONObject(0).getLong("remaining_seconds"))
        val alarms = out.getJSONArray("alarms")
        assertEquals(1, alarms.length())
        assertEquals(7, alarms.getJSONObject(0).getInt("hour"))
        assertEquals(30, alarms.getJSONObject(0).getInt("minute"))
        assertTrue(alarms.getJSONObject(0).getBoolean("weekdays"))
    }
}
