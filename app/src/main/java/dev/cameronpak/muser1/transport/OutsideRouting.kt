package dev.cameronpak.muser1.transport

/**
 * Local addition: the speak/stay-silent decision for a finished Muse message this gadget did not open.
 *
 * Muse sends two kinds of "outside" messages. Proactive ones (blank [parent]) are news and are spoken.
 * Answers carry no parent id on this account, so the chat sequence decides instead: an answer belongs to
 * the latest question before it. A question asked on the phone keeps the gadget silent; a question asked
 * here makes the answer ours. Muse's tasks can take extra sequence slots between a question and its
 * answer, so a bounded window is matched rather than one exact position.
 *
 * This lives beside [ReplyTracker] and is pure so the decision itself is testable: the caller
 * (`MainActivity.receiveOutside`) only binds it to connection and clock state.
 */
internal object OutsideRouting {
    /** Chat-sequence slots an unthreaded answer may trail its question by (Muse tasks occupy slots). */
    const val FOREIGN_ANSWER_WINDOW = 6L

    /** How long an unsequenced foreign question keeps later proactive messages silent. */
    const val FOREIGN_QUESTION_MEMORY_MS = 90_000L

    /**
     * The caller's memory of the latest user questions: chat sequences (0 when unknown) and when the
     * last foreign question arrived (null when none has been seen this session).
     */
    data class Seen(
        val lastForeignUserSeq: Long = 0,
        val lastOwnUserSeq: Long = 0,
        val lastForeignUserAtMs: Long? = null,
    )

    /**
     * True when the message should be shown and spoken. `ownTurn` is the caller's answer to
     * "did this gadget open the turn [parent] belongs to"; it is only consulted when [parent] is set.
     */
    fun shouldSpeak(
        parent: String,
        messageSeq: Long,
        ownTurn: Boolean,
        seen: Seen,
        nowMs: Long,
    ): Boolean {
        // Threaded answer: the parent id is protocol truth.
        if (parent.isNotBlank()) return ownTurn
        // Unthreaded: sequence decides when both sides have one, otherwise the recent-question memory.
        val foreignAnswer = if (seen.lastForeignUserSeq > 0 && messageSeq > 0) {
            val limit =
                if (seen.lastOwnUserSeq > seen.lastForeignUserSeq) seen.lastOwnUserSeq
                else seen.lastForeignUserSeq + FOREIGN_ANSWER_WINDOW
            messageSeq > seen.lastForeignUserSeq && messageSeq <= limit
        } else {
            val askedAt = seen.lastForeignUserAtMs
            askedAt != null && nowMs - askedAt < FOREIGN_QUESTION_MEMORY_MS
        }
        return !foreignAnswer
    }
}
