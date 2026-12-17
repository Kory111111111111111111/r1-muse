package dev.cameronpak.muser1

import org.json.JSONObject

internal object SpaceLookup {
    const val COMMAND = "spaces.show_results"
    const val MAX_RESULTS = 60
    private const val MAX_NAME_LENGTH = 80

    fun queryPrompt(query: String, lookupId: String): String {
        val search = if (query.isBlank()) "List existing published Spaces, newest first when dates are available."
            else "Find existing Spaces whose titles or slugs match this literal search text: ${JSONObject.quote(query)}."
        return """
            Find published Muse Spaces in this account so they can appear in the Spaces list on my Rabbit R1.
            $search
            Look in workspace/ts-spaces, or ts-spaces relative to the workspace root. Include only folders with .space-build/index.html. Use the actual folder slug and display name when available.
            Call $COMMAND on this Rabbit R1 with lookup_id ${JSONObject.quote(lookupId)} and a spaces array of up to $MAX_RESULTS objects with string fields slug and name. Use an empty array if none match.
            The command carries the results. Do not list the Spaces in your reply.
        """.trimIndent()
    }

    fun parseResults(params: JSONObject): List<Pair<String, String>>? {
        val spaces = params.optJSONArray("spaces") ?: return null
        if (spaces.length() > MAX_RESULTS) return null

        val bySlug = linkedMapOf<String, String>()
        for (index in 0 until spaces.length()) {
            val space = spaces.optJSONObject(index) ?: continue
            val slug = (space.opt("slug") as? String)?.trim() ?: continue
            if (!SpaceFiles.slug.matches(slug) || slug in bySlug) continue

            val name = (space.opt("name") as? String).orEmpty().trim().take(MAX_NAME_LENGTH).trimEnd()
            bySlug[slug] = name.ifBlank { slug }
        }
        if (spaces.length() > 0 && bySlug.isEmpty()) return null
        return bySlug.toList()
    }

    val authoringGuide: String = """
        Apply this layout to the current Space build when requested from the Rabbit R1 or when the user asks for an R1 layout.
        The R1 has a 480 × 640 pixel portrait touchscreen. Set the viewport to width=device-width, initial-scale=1.
        Use a responsive single column, readable text, a visible primary action, and touch targets at least 48 CSS pixels across and tall.
        Fit widths down to 240 CSS pixels without horizontal scrolling. Keep controls clear of the top-right 58 × 58 CSS pixel area occupied by the native close button.
        Bundle lightweight assets with relative URLs and make the core experience usable without Muse services.
    """.trimIndent()

    fun buildPrompt(brief: String): String =
        "Build and publish a Muse Space for this Rabbit R1 using the brief below.\n\n$authoringGuide\n\nUser's brief\n$brief"
}
