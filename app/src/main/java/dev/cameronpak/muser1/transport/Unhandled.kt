package dev.cameronpak.muser1.transport

/**
 * Local addition: a tally of what Muse sends that this app does nothing with: device commands it does not
 * offer, event types it ignores, and cards it cannot show. Names and counts only, never content. It shows on the settings page,
 * so a new Muse feature the app lacks is noticed.
 */
internal object Unhandled {
    /** Set by the activity; called with "command" or "event" and the name. */
    @Volatile var sink: ((String, String) -> Unit)? = null
    /** Events the app acts on, or knows and has no use for. */
    private val known = setOf("message.user", "message.assistant", "delta.message_start", "delta.text_append", "delta.message_done",
        "delta.presentation", "agent.status", "task.status", "model_lock.updated", "approvals.snapshot")
    fun command(name: String) = report("command", name)
    /** A card on a message that the app can neither draw nor replace with text. */
    fun card(kind: String) = report("card", kind.ifBlank { "unnamed" })
    fun event(name: String) { if (name.isNotBlank() && name !in known) report("event", name) }
    private fun report(kind: String, name: String) {
        val safe = name.filter { it.isLetterOrDigit() || it in "._-" }.take(60)
        if (safe.isNotBlank()) runCatching { sink?.invoke(kind, safe) }
    }
}
