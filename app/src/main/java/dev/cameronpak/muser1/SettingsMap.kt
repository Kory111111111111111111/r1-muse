package dev.cameronpak.muser1

/**
 * How the settings are laid out: a first page of a few named pages, each with its own rows, as Android's own
 * settings are, and a search over all of them.
 *
 * The rows themselves are still made where they always were, with the group they had in the old flat list. This
 * says which page each one goes on and in what order. A row nobody placed goes by its old group, at the end of
 * that page, so a new row shows up without being listed here.
 */
internal object SettingsMap {
    private val placed = linkedMapOf(
        "Voice and sound" to listOf("Sound", "Muse's own voice", "Without Muse's voice"),
        "Display" to listOf("Theme", "Avatar shape", "Avatar size", "Screen timeout", "Conversation", "Rotation", "Tray buttons", "Display language"),
        "Muse" to listOf("Live call", "Phone link", "Reconnect to Muse", "Refresh avatar", "Pair with Muse again", "Android RPA bonding", "Ignored from Muse"),
        "Device" to listOf("Wi-Fi and system", "Bluetooth", "Music controls", "Side button", "Block Android"),
        "About" to listOf("Version", "Apps", "Show all features"))
    private val byGroup = mapOf("Appearance" to "Display", "Agent" to "Muse", "Security" to "Muse", "More" to "About", "Device" to "Device")
    private val hints = mapOf(
        "Sound" to "What is read aloud",
        "Muse's own voice" to "Replies in Muse's voice, not Android's",
        "Without Muse's voice" to "For messages Muse has no voice for",
        "Conversation" to "Charm: centred, Muse at the bottom. Sides: bubbles left and right")

    fun page(row: SettingsRow) = placed.entries.firstOrNull { row.title in it.value }?.key ?: byGroup[row.group] ?: row.group

    /** The pages that have at least one row: the known ones in their order, then any other. */
    fun pages(rows: List<SettingsRow>) = rows.map { page(it) }.distinct().let { used -> placed.keys.filter { it in used } + used.filter { it !in placed } }

    fun rows(rows: List<SettingsRow>, page: String): List<SettingsRow> {
        val order = placed[page].orEmpty()
        return rows.filter { page(it) == page }.sortedBy { order.indexOf(it.title).let { at -> if (at < 0) Int.MAX_VALUE else at } }
    }

    /** The line under a page's name on the first page: its first rows, as Android does. */
    fun summary(titles: List<String>) = titles.take(3).joinToString(", ")

    /** One line that says what a row is for, where its name alone does not. */
    fun hint(title: String) = hints[title]

    /** Which of the rows, given as shown (title, value), match what was typed. */
    fun search(shown: List<Pair<String, String>>, typed: String): List<Int> {
        val wanted = plain(typed)
        if (wanted.isEmpty()) return emptyList()
        return shown.indices.filter { wanted in plain(shown[it].first) || wanted in plain(shown[it].second) }
    }
    private fun plain(text: String) = java.text.Normalizer.normalize(text.trim().lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** On or off, for a row drawn with a switch; null for any other value. */
    fun switched(value: String) = when (value) { "On" -> true; "Off" -> false; else -> null }
}

/**
 * A setting with a few named values: the page lists them all and the owner picks one, where a tap used to step
 * to the next value without showing what the others were.
 */
internal class SettingsChoice(val options: List<String>, val current: () -> Int, val pick: (Int) -> Unit)
