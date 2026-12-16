package dev.cameronpak.muser1

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Header text for the Today page. The device clock sets the date labels and briefing age.
 * A headline that names a different weekday is dropped.
 */
internal object BriefingHeader {
    private val dayMillis = TimeUnit.DAYS.toMillis(1)
    private val weekdays: Map<String, DayOfWeek> = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
        "tuesday" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY,
        "thu" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
        "월요일" to DayOfWeek.MONDAY, "화요일" to DayOfWeek.TUESDAY, "수요일" to DayOfWeek.WEDNESDAY,
        "목요일" to DayOfWeek.THURSDAY, "금요일" to DayOfWeek.FRIDAY, "토요일" to DayOfWeek.SATURDAY,
        "일요일" to DayOfWeek.SUNDAY,
        "月曜日" to DayOfWeek.MONDAY, "火曜日" to DayOfWeek.TUESDAY, "水曜日" to DayOfWeek.WEDNESDAY,
        "木曜日" to DayOfWeek.THURSDAY, "金曜日" to DayOfWeek.FRIDAY, "土曜日" to DayOfWeek.SATURDAY,
        "日曜日" to DayOfWeek.SUNDAY,
    )
    private val latin = Regex(
        """(?i)\b(mon|monday|tue|tues|tuesday|wed|wednesday|thu|thur|thurs|thursday|fri|friday|sat|saturday|sun|sunday)\b""",
    )
    private val cjk = weekdays.keys.filter { it.any { char -> char.code > 0x2000 } }

    /** The weekday this text names first, if it names one. */
    fun namedWeekday(text: String): DayOfWeek? {
        val match = latin.find(text)
        if (match != null) return weekdays[match.value.lowercase(Locale.ROOT)]
        return cjk.firstOrNull { text.contains(it) }?.let { weekdays[it] }
    }

    /** The headline to draw, or blank when it claims a day that is not today. */
    fun headline(text: String, today: LocalDate): String {
        val named = namedWeekday(text) ?: return text.trim()
        return if (named == today.dayOfWeek) text.trim() else ""
    }

    /** True when the briefing was written on the day the owner is looking at. */
    fun isToday(updatedAtMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (updatedAtMs <= 0L) return false
        val written = Instant.ofEpochMilli(updatedAtMs).atZone(zone).toLocalDate()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return written == now
    }

    /** "SATURDAY · DEC 12" */
    fun dateLine(date: LocalDate, locale: Locale = Locale.getDefault()): String =
        date.format(DateTimeFormatter.ofPattern("EEEE · MMM d", locale)).uppercase(locale)

    /** "UPDATED 2:31 PM" for today's briefing, "FROM TUE" for an older one. */
    fun updateLine(
        updatedAtMs: Long,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String {
        if (updatedAtMs <= 0L) return ""
        val at = Instant.ofEpochMilli(updatedAtMs).atZone(zone)
        return if (isToday(updatedAtMs, nowMs, zone)) {
            "UPDATED " + at.format(DateTimeFormatter.ofPattern("h:mm a", locale)).uppercase(locale)
        } else {
            // The notice card names the old date in full; the header only flags the age.
            "FROM " + at.format(DateTimeFormatter.ofPattern("EEE", locale)).uppercase(locale)
        }
    }

    fun isStale(updatedAtMs: Long, nowMs: Long): Boolean =
        updatedAtMs > 0L && nowMs - updatedAtMs > dayMillis

    fun timeoutNotice(updatedAtMs: Long?, nowMs: Long): String? =
        if (updatedAtMs == null || isStale(updatedAtMs, nowMs)) "Briefing timed out." else null

    fun staleNotice(
        updatedAtMs: Long,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (!isStale(updatedAtMs, nowMs)) return null
        val at = Instant.ofEpochMilli(updatedAtMs).atZone(zone)
            .format(DateTimeFormatter.ofPattern("EEEE, MMM d", locale))
        return "From $at. Pull down or tap to refresh."
    }
}
