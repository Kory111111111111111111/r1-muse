package dev.cameronpak.muser1

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class BriefingItem(
    val tag: String,
    val title: String,
    val detail: String,
    val followUp: String = "",
) {
    fun prompt(): String = followUp.trim().ifBlank {
        if (detail.isBlank()) "Tell me more about: $title"
        else "Tell me more about \"$title\" ($detail)."
    }
}

internal data class BriefingSnapshot(
    val headline: String,
    val items: List<BriefingItem>,
    val updatedAt: Long,
)

internal object BriefingParser {
    private val bulletPrefix = Regex("""^(?:[-*•]+|\d+[.)])\s+""")

    fun fromCommandParams(params: JSONObject, nowMs: Long = System.currentTimeMillis()): BriefingSnapshot? {
        val headline = clean(params.optString("headline"), 120)
        val rawItems = params.optJSONArray("items") ?: run {
            val asString = params.optString("items").trim()
            if (asString.startsWith("[")) runCatching { JSONArray(asString) }.getOrNull() else null
        }
        val items = mutableListOf<BriefingItem>()
        if (rawItems != null) {
            for (i in 0 until rawItems.length()) {
                if (items.size >= 8) break
                val row = rawItems.optJSONObject(i) ?: continue
                val title = clean(row.optString("title"), 80)
                val detail = clean(row.optString("detail").ifBlank { row.optString("body") }, 280)
                if (title.isBlank() && detail.isBlank()) continue
                val tag = clean(row.optString("tag").ifBlank { row.optString("label") }, 16)
                    .ifBlank { "BRIEF" }
                    .uppercase()
                val followUp = clean(row.optString("follow_up").ifBlank { row.optString("query") }, 200)
                items.add(
                    BriefingItem(
                        tag = tag,
                        title = title.ifBlank { detail.take(48) },
                        detail = if (title.isBlank()) "" else detail,
                        followUp = followUp,
                    )
                )
            }
        }
        if (headline.isBlank() && items.isEmpty()) return null
        return BriefingSnapshot(
            headline = headline.ifBlank { "Today's briefing" },
            items = items,
            updatedAt = nowMs,
        )
    }

    /**
     * A reply that could be a briefing: bullets, label lines, several lines, or real substance.
     * A short plain sentence is Muse's holding reply ("give me a second"), which the refresh flow
     * must keep waiting past instead of storing as today's briefing.
     */
    fun isBriefingCandidate(text: String): Boolean {
        val lines = text.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return false
        if (lines.any { bulletPrefix.containsMatchIn(it) }) return true
        if (lines.any { it.indexOf(':') in 2..36 && it.indexOf(':') + 1 < it.length }) return true
        return lines.size >= 2 || text.length >= 120
    }

    /** Fallback when Muse replies in plain text without invoking display.show_briefing. */
    fun fromPlainText(text: String, nowMs: Long = System.currentTimeMillis()): BriefingSnapshot? {
        if (!isBriefingCandidate(text)) return null
        val lines = text.replace("\r\n", "\n")
            .split('\n')
            .map { it.trim().replace("**", "").replace("__", "") }
            .filter { it.isNotBlank() }
        if (lines.isEmpty()) return null

        var headline = ""
        val items = mutableListOf<BriefingItem>()
        lines.forEachIndexed { index, raw ->
            val isBullet = bulletPrefix.containsMatchIn(raw)
            val stripped = raw.replace(bulletPrefix, "").trim()
            if (stripped.isBlank()) return@forEachIndexed
            if (index == 0 && !isBullet && lines.size > 1 && stripped.length <= 120) {
                headline = stripped
                return@forEachIndexed
            }
            if (items.size >= 6) return@forEachIndexed
            val colon = stripped.indexOf(':')
            if (colon in 2..36 && colon + 1 < stripped.length) {
                val left = stripped.substring(0, colon).trim()
                val right = stripped.substring(colon + 1).trim()
                val tag = left.split(' ').firstOrNull()?.filter { it.isLetterOrDigit() }?.take(12)?.uppercase()
                    ?.ifBlank { "BRIEF" } ?: "BRIEF"
                items.add(BriefingItem(tag = tag, title = left.take(80), detail = right.take(280)))
            } else {
                val dash = stripped.indexOf(" - ").takeIf { it in 2..48 }
                    ?: stripped.indexOf(" — ").takeIf { it in 2..48 }
                if (dash != null) {
                    val left = stripped.substring(0, dash).trim()
                    val right = stripped.substring(dash + 3).trim()
                    items.add(BriefingItem(tag = "BRIEF", title = left.take(80), detail = right.take(280)))
                } else {
                    items.add(BriefingItem(tag = "BRIEF", title = stripped.take(80), detail = if (stripped.length > 80) stripped.take(280) else ""))
                }
            }
        }
        if (headline.isBlank() && items.isEmpty()) return null
        return BriefingSnapshot(
            headline = headline.ifBlank { "Today's briefing" },
            items = items,
            updatedAt = nowMs,
        )
    }

    private fun clean(value: String?, maxLen: Int): String {
        val trimmed = value?.trim().orEmpty()
        if (trimmed == "null") return ""
        return trimmed.replace(Regex("""\s+"""), " ").take(maxLen)
    }
}

internal fun encodeBriefing(snapshot: BriefingSnapshot): String = JSONObject()
    .put("headline", snapshot.headline)
    .put("updated_at", snapshot.updatedAt)
    .put("items", JSONArray().apply {
        snapshot.items.forEach { item ->
            put(
                JSONObject()
                    .put("tag", item.tag)
                    .put("title", item.title)
                    .put("detail", item.detail)
                    .put("follow_up", item.followUp)
            )
        }
    })
    .toString()

internal fun decodeBriefing(raw: String): BriefingSnapshot? = runCatching {
    val root = JSONObject(raw)
    val headline = root.optString("headline").trim()
    val updatedAt = root.optLong("updated_at", 0L)
    val rows = root.optJSONArray("items") ?: JSONArray()
    val items = (0 until rows.length()).mapNotNull { i ->
        val row = rows.optJSONObject(i) ?: return@mapNotNull null
        val title = row.optString("title").trim()
        val detail = row.optString("detail").trim()
        if (title.isBlank() && detail.isBlank()) return@mapNotNull null
        BriefingItem(
            tag = row.optString("tag").trim().ifBlank { "BRIEF" },
            title = title,
            detail = detail,
            followUp = row.optString("follow_up").trim(),
        )
    }
    if (headline.isBlank() && items.isEmpty()) null
    else BriefingSnapshot(headline = headline.ifBlank { "Today's briefing" }, items = items, updatedAt = updatedAt)
}.getOrNull()

internal object BriefingPrompts {
    fun refresh(): String =
        "Silently refresh my Today's Briefing on the Rabbit r1. Call display.show_briefing with a concise headline and 3 to 5 items (tag, title, detail, follow_up) covering what matters today (schedule, reminders, weather, or recent context). Keep it concise and do not ask follow-up questions."

    fun askToUpdateItem(current: BriefingSnapshot?, item: BriefingItem): String = buildString {
        append("I want to update or fix this outdated item on my Today's Briefing hub: ")
        append("[").append(item.tag).append("] ").append(item.title)
        if (item.detail.isNotBlank()) append(" — ").append(item.detail)
        append(". Briefly ask me what I'd like to change about it (or if I want it removed or refreshed). Once I reply, update it and call display.show_briefing with the refreshed headline and items, keeping the other relevant items intact.")
        appendCurrentContext(current)
    }

    private fun StringBuilder.appendCurrentContext(current: BriefingSnapshot?) {
        if (current == null || current.items.isEmpty()) return
        append("\nCurrent briefing items:\n")
        current.items.forEach { existing ->
            append("- [").append(existing.tag).append("] ").append(existing.title)
            if (existing.detail.isNotBlank()) append(": ").append(existing.detail)
            append('\n')
        }
    }
}

internal class BriefingStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "today-briefing.json"))

    suspend fun load(): BriefingSnapshot? = withContext(Dispatchers.IO) {
        if (!file.baseFile.exists()) return@withContext null
        runCatching { decodeBriefing(file.readFully().toString(Charsets.UTF_8)) }.getOrNull()
    }

    suspend fun save(snapshot: BriefingSnapshot) = withContext(Dispatchers.IO) {
        val bytes = encodeBriefing(snapshot).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}
