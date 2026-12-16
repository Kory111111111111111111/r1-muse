package dev.cameronpak.muser1

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One event on this device's own calendar. Read only; nothing leaves the device. */
internal data class DayEvent(
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
) {
    fun ended(nowMs: Long): Boolean = !allDay && end in 1..nowMs
}

/**
 * Today's events from the calendar app on this device. No network, no Muse turn: the widget
 * reads the provider directly and shows nothing when the owner has not allowed it.
 */
internal object CalendarToday {
    const val PERMISSION = Manifest.permission.READ_CALENDAR
    const val REQUEST_CODE = 742
    private const val MAX_EVENTS = 40

    fun permitted(context: Context): Boolean =
        context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun request(host: Activity) = host.requestPermissions(arrayOf(PERMISSION), REQUEST_CODE)

    /** Android stores the dates of all-day events at midnight UTC. */
    internal class DayBounds(date: LocalDate, zone: ZoneId) {
        private val localStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
        private val localEnd = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        private val utcStart = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        private val utcEnd = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val queryStart = minOf(localStart, utcStart)
        val queryEnd = maxOf(localEnd, utcEnd)

        fun contains(begin: Long, end: Long, allDay: Boolean): Boolean {
            val start = if (allDay) utcStart else localStart
            val finish = if (allDay) utcEnd else localEnd
            return begin < finish && (begin >= start || end > start)
        }
    }

    fun events(context: Context, date: LocalDate, zone: ZoneId): List<DayEvent> {
        if (BuildConfig.DEMO) return demoEvents(date.atStartOfDay(zone).toInstant().toEpochMilli())
        val bounds = DayBounds(date, zone)
        val columns = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        )
        val found = mutableListOf<DayEvent>()
        val cursor = checkNotNull(CalendarContract.Instances.query(
            context.contentResolver, columns, bounds.queryStart, bounds.queryEnd,
        ))
        cursor.use {
            val title = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
            val start = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
            val finish = cursor.getColumnIndex(CalendarContract.Instances.END)
            val whole = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
            val status = cursor.getColumnIndex(CalendarContract.Instances.STATUS)
            val own = cursor.getColumnIndex(CalendarContract.Instances.SELF_ATTENDEE_STATUS)
            while (found.size < MAX_EVENTS && cursor.moveToNext()) {
                if (status >= 0 && cursor.getInt(status) == CalendarContract.Events.STATUS_CANCELED) continue
                if (own >= 0 && cursor.getInt(own) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                val from = cursor.getLong(start)
                val to = if (finish >= 0) cursor.getLong(finish) else from
                val allDay = whole >= 0 && cursor.getInt(whole) != 0
                if (!bounds.contains(from, to, allDay)) continue
                val name = if (title >= 0) cursor.getString(title).orEmpty().trim() else ""
                found.add(DayEvent(name.ifBlank { "Untitled event" }, from, to, allDay))
            }
        }
        return found.sortedWith(compareBy({ !it.allDay }, { it.start }))
    }

    /** "9:30 AM", "14:30" or the all-day label. The device chooses its own clock format. */
    fun timeLabel(event: DayEvent, zone: ZoneId, twentyFour: Boolean, allDayLabel: String): String {
        if (event.allDay) return allDayLabel
        val pattern = if (twentyFour) "HH:mm" else "h:mm a"
        return Instant.ofEpochMilli(event.start).atZone(zone)
            .format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    private fun demoEvents(start: Long): List<DayEvent> = listOf(
        DayEvent("Groceries", start, start, true),
        DayEvent("Standup", start + 9 * 3_600_000L + 30 * 60_000L, start + 9 * 3_600_000L + 45 * 60_000L, false),
        DayEvent("Call the dentist", start + 14 * 3_600_000L, start + 14 * 3_600_000L + 1_800_000L, false),
    )
}
