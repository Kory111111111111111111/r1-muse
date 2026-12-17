package dev.cameronpak.muser1

/**
 * How a live call is written into the conversation: what the owner said, and under it what Muse answered.
 *
 * Muse sends both halves as separate messages, and its answers do not name the words they answer, so they are
 * paired by order: an answer goes under the latest thing said, while that is recent. Things said before any
 * answer share one turn, and so do several answers to one thing said.
 */
internal class CallRecord {
    companion object {
        /** An answer later than this after the last word of the call is not put under it: it is about something else. */
        const val FRESH_MS = 60_000L
    }

    private class Open(val turn: ConversationTurn) { val lines = LinkedHashMap<String, String>() }
    private var current: Open? = null
    private var lastAt = 0L
    private val byId = object : LinkedHashMap<String, Open>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Open>?) = size > 64
    }

    /** A call starts. The last thing said on the call before it often got no answer; it must not take this call's. */
    fun begin() { current = null }

    fun knows(id: String) = id in byId

    /**
     * The owner said something. A known id is a corrected transcript. [before] is a turn the owner has since
     * opened with the side button, if any: the call line goes ahead of it, since the last turn is the open one.
     */
    fun said(id: String, text: String, now: Long, history: MutableList<ConversationTurn>, before: ConversationTurn?) {
        val open = byId[id] ?: current?.takeIf { fresh(now) && !answered(it.turn) } ?: Open(ConversationTurn()).also { made ->
            val at = if (before == null) -1 else history.indexOfFirst { it === before }
            if (at >= 0) history.add(at, made.turn) else history.add(made.turn)
            current = made
        }
        open.lines[id] = text
        open.turn.user = open.lines.values.joinToString("\n")
        byId[id] = open
        lastAt = now
    }

    /** The turn Muse's next answer on the call belongs under, or null for a turn of its own. */
    fun turnForAnswer(now: Long): ConversationTurn? = current?.takeIf { fresh(now) }?.turn?.also { lastAt = now }

    private fun fresh(now: Long) = now - lastAt < FRESH_MS
    /** Cards and browser notes are added to a turn too; only a reply in words counts as Muse's answer. */
    private fun answered(turn: ConversationTurn) = turn.replies.keys.any { !it.startsWith("card-") && !it.startsWith("browser-") }
}
