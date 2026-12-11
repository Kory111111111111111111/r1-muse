package dev.cameronpak.muser1.transport

/**
 * Local addition: the speak/stay-silent decision for a finished Muse message arriving outside an
 * open active turn.
 *
 * Protocol facts observed on live Muse VMs:
 * - User and direct assistant turns carry `chat_context.device_id` (ours matches `refreshDeviceId`;
 *   phone/web turns carry another device ID).
 * - Delayed proactive follow-ups carry `metadata.proactive_reply_to_message_id` pointing at the
 *   user turn they follow up on, often without `chat_context.device_id`.
 * - Assistant events carry `chat_event_seq` / `seq` (not `message_seq`), and `metadata.root_message_execution_id`
 *   ties answers to their originating user turn.
 *
 * When a gadget's own device ID is known (`requirePositiveOwnership = true`), outside messages are
 * shown and spoken only with positive ownership evidence for this gadget.
 *
 * This lives beside [ReplyTracker] and is pure so the decision itself is testable: the caller
 * (`MainActivity.receiveOutside`) only binds it to connection and clock state.
 */
object OutsideRouting {
    /** Chat-sequence slots an unthreaded answer may trail its question by (Muse tasks occupy slots). */
    const val FOREIGN_ANSWER_WINDOW = 6L

    /** How long an unsequenced foreign question keeps later proactive messages silent. */
    const val FOREIGN_QUESTION_MEMORY_MS = 90_000L

    enum class DeviceOrigin {
        OURS,
        FOREIGN,
        UNKNOWN,
    }

    /**
     * Metadata extracted from an outside assistant event, together with whether referenced IDs
     * belong to turns opened on this gadget.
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
     * last foreign question arrived (null when none has been seen this session).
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
}
