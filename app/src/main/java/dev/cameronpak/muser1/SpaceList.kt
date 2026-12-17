package dev.cameronpak.muser1

import org.json.JSONArray
import org.json.JSONObject

/** The Spaces this r1 knows of, newest first, with removed slugs kept as hidden. */
internal object SpaceList {
    const val LIMIT = 60

    fun parse(raw: String?): List<Pair<String, String>> = runCatching {
        val rows = JSONArray(raw ?: "[]")
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val slug = row.optString("slug")
            val name = row.optString("name")
            if (!SpaceFiles.slug.matches(slug) || name.isBlank()) null else slug to name
        }
    }.getOrDefault(emptyList())

    fun encode(spaces: List<Pair<String, String>>): String = JSONArray().apply {
        spaces.forEach { (slug, name) -> put(JSONObject().put("slug", slug).put("name", name)) }
    }.toString()

    class Merge(val list: List<Pair<String, String>>, val hidden: Set<String>, val changed: Boolean)

    /** Adds [found] without duplicates. [restoreHidden] lets a named search or explicit open bring removed Spaces back. */
    fun merge(
        before: List<Pair<String, String>>,
        hidden: Set<String>,
        found: List<Pair<String, String>>,
        front: Boolean,
        restoreHidden: Boolean = false,
    ): Merge {
        val nextHidden = if (restoreHidden) hidden - found.map { it.first }.toSet() else hidden
        val fresh = ArrayList<Pair<String, String>>()
        for ((slug, name) in found) {
            if (slug.isBlank() || (!restoreHidden && slug in hidden) || fresh.any { it.first == slug }) continue
            if (before.any { it.first == slug && it.second == name }) continue
            fresh += slug to name
        }
        val next = if (fresh.isEmpty()) before else {
            val kept = before.filter { old -> fresh.none { it.first == old.first } }
            (if (front) fresh + kept else kept + fresh).take(LIMIT)
        }
        return Merge(next, nextHidden, next != before || nextHidden != hidden)
    }
}
