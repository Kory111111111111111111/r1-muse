package dev.cameronpak.muser1

/**
 * Which buttons the tray shows when the owner swipes up, and in what order: Settings > Appearance > Tray buttons.
 *
 * All of them show, in the usual order, until the owner changes something. Settings can be moved but always
 * shows, so there is a way back to this choice.
 */
internal object TrayItems {
    private val all = listOf("camera", "notes", "chat", "spaces", "toys", "settings")
    /** The buttons the owner may hide. */
    val choices = all - "settings"

    /** The owner's order as stored, with any button it does not name after the others. */
    fun order(stored: String?) = (stored.orEmpty().split(',').filter { it in all } + all).distinct()
    fun stored(order: List<String>) = order.joinToString(",")

    fun shown(hidden: Set<String>, order: List<String> = all) = order.filter { it == "settings" || it !in hidden }

    /** One place earlier or later; a button at the end it is pushed against stays where it is. */
    fun move(order: List<String>, item: String, up: Boolean): List<String> {
        val at = order.indexOf(item); val to = if (up) at - 1 else at + 1
        if (at < 0 || to !in order.indices) return order
        return order.toMutableList().also { it[at] = order[to]; it[to] = item }
    }

    fun name(item: String) = when (item) {
        "camera" -> "Camera"; "notes" -> "Voice notes"; "chat" -> "Conversation"; "spaces" -> "Spaces"; "toys" -> "Games"; else -> "Settings"
    }

    fun label(hidden: Set<String>) = "${choices.count { it !in hidden }} of ${choices.size}"

    fun set(hidden: Set<String>, item: String, shown: Boolean) = if (shown) hidden - item else hidden + item
}
