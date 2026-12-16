package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class BriefingHeaderTest {
    private val saturday = LocalDate.of(2026, 12, 12)

    @Test fun headlineNamingAnotherWeekdayIsDropped() {
        assertEquals("", BriefingHeader.headline("Tuesday", saturday))
        assertEquals("", BriefingHeader.headline("Tuesday's plan", saturday))
        assertEquals("", BriefingHeader.headline("Things to do on Tue", saturday))
        assertEquals("Tuesday", BriefingHeader.headline("Tuesday", LocalDate.of(2026, 12, 8)))
        assertEquals("Your day", BriefingHeader.headline("Your day", saturday))
        assertEquals("Saturday looks quiet", BriefingHeader.headline("Saturday looks quiet", saturday))
    }

    @Test fun weekdayIsOnlyReadAsAWholeWord() {
        assertNull(BriefingHeader.namedWeekday("Manage the money"))
        assertNull(BriefingHeader.namedWeekday("Saturation point"))
        assertEquals(DayOfWeek.SUNDAY, BriefingHeader.namedWeekday("Sunday travel"))
        assertEquals(DayOfWeek.TUESDAY, BriefingHeader.namedWeekday("TUE"))
    }

    @Test fun onlyTodaysBriefingIsLabelledUpdated() {
        val zone = ZoneId.of("UTC")
        val now = Instant.parse("2026-12-12T14:31:00Z").toEpochMilli()
        val today = Instant.parse("2026-12-12T09:05:00Z").toEpochMilli()
        val tuesday = Instant.parse("2026-12-08T16:00:00Z").toEpochMilli()
        assertTrue(BriefingHeader.isToday(today, now, zone))
        assertFalse(BriefingHeader.isToday(tuesday, now, zone))
        assertTrue(BriefingHeader.updateLine(today, now, zone).startsWith("UPDATED"))
        assertTrue(BriefingHeader.updateLine(tuesday, now, zone).startsWith("FROM"))
        assertNull(BriefingHeader.staleNotice(today, now, zone))
        val stale = BriefingHeader.staleNotice(tuesday, now, zone)
        assertNotNull(stale)
        assertTrue(stale!!, stale.contains("Pull down or tap to refresh"))
    }

    @Test fun midnightDoesNotExpireARecentBriefing() {
        val zone = ZoneId.of("UTC")
        val written = Instant.parse("2026-12-11T23:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-12-12T00:05:00Z").toEpochMilli()
        assertNull(BriefingHeader.staleNotice(written, now, zone))
        assertNull(BriefingHeader.timeoutNotice(written, now))
    }

    @Test fun warningsStartOnlyAfterMoreThanTwentyFourHours() {
        val zone = ZoneId.of("UTC")
        val written = Instant.parse("2026-12-11T10:00:00Z").toEpochMilli()
        val oneDayLater = written + TimeUnit.DAYS.toMillis(1)
        assertNull(BriefingHeader.staleNotice(written, oneDayLater, zone))
        assertNull(BriefingHeader.timeoutNotice(written, oneDayLater))
        assertNotNull(BriefingHeader.staleNotice(written, oneDayLater + 1, zone))
        assertEquals("Briefing timed out.", BriefingHeader.timeoutNotice(written, oneDayLater + 1))
        assertEquals("Briefing timed out.", BriefingHeader.timeoutNotice(null, oneDayLater))
        assertNull(BriefingHeader.timeoutNotice(0L, oneDayLater))
    }

    @Test fun refreshPromptCarriesTheDeviceDate() {
        val prompt = BriefingPrompts.refresh(ZonedDateTime.of(2026, 12, 12, 9, 5, 0, 0, ZoneId.of("UTC")))
        assertTrue(prompt, prompt.contains("Saturday, 12 December 2026, 9:05"))
        assertTrue(prompt, prompt.contains("do not name any weekday"))
    }
}
