package dev.cameronpak.muser1

import org.json.JSONArray
import org.json.JSONObject

/** Builds the read-only payload returned to Muse when it invokes `device.status`. */
internal object DeviceStatusFormatter {
    fun build(
        batteryPercent: Int,
        charging: Boolean,
        quietMode: Boolean,
        queuedVoiceNotes: Int,
        entries: List<ClockEntry>,
        remainingMs: (ClockEntry) -> Long,
    ): JSONObject {
        val timers = JSONArray()
        val alarms = JSONArray()
        for (entry in entries) {
            if (entry.state == "off") continue
            when (entry.kind) {
                "timer" -> timers.put(
                    JSONObject()
                        .put("title", entry.title)
                        .put("remaining_seconds", (remainingMs(entry) / 1000L).coerceAtLeast(0L))
                        .put("state", entry.state)
                )
                "alarm" -> alarms.put(
                    JSONObject()
                        .put("hour", entry.hour)
                        .put("minute", entry.minute)
                        .put("weekdays", entry.weekdays)
                        .put("title", entry.title)
                        .put("state", entry.state)
                )
            }
        }
        return JSONObject()
            .put("battery_percent", batteryPercent)
            .put("charging", charging)
            .put("quiet_mode", quietMode)
            .put("queued_voice_notes", queuedVoiceNotes)
            .put("timers", timers)
            .put("alarms", alarms)
    }
}
