package dev.cameronpak.muser1.transport

/**
 * Decides whether a finished Muse message that arrives outside an open turn is shown and spoken.
 *
 * What live Muse VMs send:
 * - user and direct assistant turns carry `chat_context.device_id`; ours matches `refreshDeviceId`,
 *   phone and web turns carry another device ID
 * - delayed proactive follow-ups carry `metadata.proactive_reply_to_message_id`, often with no
 *   `chat_context.device_id`
 * - assistant events carry `chat_event_seq` / `seq`, and `metadata.root_message_execution_id` ties
 *   an answer to its user turn
 *
 * With `requirePositiveOwnership = true` an outside message plays only on positive evidence that it
 * belongs to this gadget. Pure so the decision is testable: `MainActivity.receiveOutside` binds it
 * to connection and clock state.
 */
object OutsideRouting {
    /** Chat-sequence slots an unthreaded answer may trail its question by. Muse tasks take slots. */
    const val FOREIGN_ANSWER_WINDOW = 6L

    /** How long an unsequenced foreign question keeps later proactive messages silent. */
    const val FOREIGN_QUESTION_MEMORY_MS = 90_000L

    enum class DeviceOrigin {
        OURS,
        FOREIGN,
        UNKNOWN,
    }

    /**
     * Metadata from an outside assistant event, plus whether the referenced IDs belong to turns
     * opened on this gadget.
     */
    data class Candidate(
        val parent: String = "",
        val proactiveParent: String = "",
        val messageSeq: Long = 0L,
        val deviceOrigin: DeviceOrigin = DeviceOrigin.UNKNOWN,
        val isThread: Boolean = false,
        val scheduledDelivery: Boolean = false,
        val ownTurn: Boolean = false,
        val ownProactiveParent: Boolean = false,
        val ownExec: Boolean = false,
        val foreignExec: Boolean = false,
        val requirePositiveOwnership: Boolean = true,
    )

    /**
     * The caller's memory of the latest user questions: chat sequences (0 when unknown) and when the
     * last foreign question arrived (null when none this session).
     */
    data class Seen(
        val lastForeignUserSeq: Long = 0,
        val lastOwnUserSeq: Long = 0,
        val lastForeignUserAtMs: Long? = null,
    )

    /**
     * True when the outside message belongs to this gadget and should be shown and spoken.
     */
    fun shouldSpeak(
        candidate: Candidate,
        seen: Seen = Seen(),
        nowMs: Long = 0L,
    ): Boolean {
        if (candidate.deviceOrigin == DeviceOrigin.FOREIGN) return false
        if (candidate.scheduledDelivery) return false
        if (candidate.foreignExec) return false
        if (candidate.proactiveParent.isNotBlank()) return candidate.ownProactiveParent
        if (candidate.parent.isNotBlank() && !candidate.ownTurn) return false
        if (candidate.isThread && candidate.deviceOrigin != DeviceOrigin.OURS && !candidate.ownTurn) return false

        val positiveOwn = candidate.deviceOrigin == DeviceOrigin.OURS ||
            candidate.ownTurn ||
            candidate.ownProactiveParent ||
            candidate.ownExec
        if (positiveOwn) return true
        if (candidate.requirePositiveOwnership) return false

        val foreignAnswer = if (seen.lastForeignUserSeq > 0 && candidate.messageSeq > 0) {
            val limit =
                if (seen.lastOwnUserSeq > seen.lastForeignUserSeq) seen.lastOwnUserSeq
                else seen.lastForeignUserSeq + FOREIGN_ANSWER_WINDOW
            candidate.messageSeq > seen.lastForeignUserSeq && candidate.messageSeq <= limit
        } else {
            val askedAt = seen.lastForeignUserAtMs
            askedAt != null && nowMs - askedAt < FOREIGN_QUESTION_MEMORY_MS
        }
        return !foreignAnswer
    }

    /**
     * True when an outside message may finish the turn that is open now. A late answer to an older
     * turn, or one that does not belong to this gadget, stays in its own turn.
     */
    fun joinsCurrentTurn(speak: Boolean, sending: Boolean, previousTurn: Boolean): Boolean =
        speak && sending && !previousTurn
}
