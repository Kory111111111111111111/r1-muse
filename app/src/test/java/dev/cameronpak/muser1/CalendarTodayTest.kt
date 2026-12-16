package dev.cameronpak.muser1

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class CalendarTodayTest {
    @Test fun allDayEventsFollowTheirDateOnEitherSideOfUtc() {
        val today = LocalDate.parse("2026-12-12")
        val start = millis("2026-12-12T00:00:00Z")
        val end = millis("2026-12-13T00:00:00Z")
        for (zone in listOf("America/New_York", "Asia/Tokyo")) {
            val bounds = CalendarToday.DayBounds(today, ZoneId.of(zone))
            assertTrue(bounds.queryStart <= start && bounds.queryEnd >= end)
            assertTrue(bounds.contains(start, end, allDay = true))
            assertFalse(bounds.contains(millis("2026-12-11T00:00:00Z"), start, allDay = true))
            assertFalse(bounds.contains(end, millis("2026-12-14T00:00:00Z"), allDay = true))
        }
    }

    @Test fun timedEventsFollowLocalMidnightWhenTheClocksChange() {
        val bounds = CalendarToday.DayBounds(LocalDate.parse("2026-03-08"), ZoneId.of("America/New_York"))
        val start = millis("2026-03-08T05:00:00Z")
        val end = millis("2026-03-09T04:00:00Z")
        assertTrue(bounds.contains(start, start, allDay = false))
        assertTrue(bounds.contains(start - 1, start + 1, allDay = false))
        assertTrue(bounds.contains(end - 1, end + 1, allDay = false))
        assertFalse(bounds.contains(start - 1, start, allDay = false))
        assertFalse(bounds.contains(end, end + 1, allDay = false))
    }

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()
}
