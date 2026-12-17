package dev.cameronpak.muser1.transport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the speak/stay-silent decision for messages arriving outside an open active turn, covering
 * protocol provenance (`chat_context.device_id`, `reply_to_message_id`, `proactive_reply_to_message_id`,
 * `root_message_execution_id`) as well as the unregistered sequence/time fallback.
 */
class OutsideRoutingTest {
    private fun speak(
        parent: String = "",
        proactiveParent: String = "",
        messageSeq: Long = 0,
        deviceOrigin: OutsideRouting.DeviceOrigin = OutsideRouting.DeviceOrigin.UNKNOWN,
        isThread: Boolean = false,
        scheduledDelivery: Boolean = false,
        ownTurn: Boolean = false,
        ownProactiveParent: Boolean = false,
        ownExec: Boolean = false,
        foreignExec: Boolean = false,
        requirePositiveOwnership: Boolean = true,
        seen: OutsideRouting.Seen = OutsideRouting.Seen(),
        nowMs: Long = 0,
    ) = OutsideRouting.shouldSpeak(
        OutsideRouting.Candidate(
            parent = parent,
            proactiveParent = proactiveParent,
            messageSeq = messageSeq,
            deviceOrigin = deviceOrigin,
            isThread = isThread,
            scheduledDelivery = scheduledDelivery,
            ownTurn = ownTurn,
            ownProactiveParent = ownProactiveParent,
            ownExec = ownExec,
            foreignExec = foreignExec,
            requirePositiveOwnership = requirePositiveOwnership,
        ),
        seen,
        nowMs,
    )

    @Test fun messageAddressedToThisDeviceIsSpoken() {
        assertTrue(speak(deviceOrigin = OutsideRouting.DeviceOrigin.OURS, messageSeq = 31126))
    }

    @Test fun scheduledDeliveryWithInheritedDeviceIdStaysSilent() {
        assertFalse(speak(deviceOrigin = OutsideRouting.DeviceOrigin.OURS, scheduledDelivery = true, messageSeq = 31126))
    }

    @Test fun messageAddressedToAnotherDeviceStaysSilent() {
        assertFalse(speak(deviceOrigin = OutsideRouting.DeviceOrigin.FOREIGN, messageSeq = 31695))
    }

    @Test fun proactiveFollowUpToOurTurnIsSpoken() {
        assertTrue(speak(parent = "tool-1", proactiveParent = "u-ours", ownProactiveParent = true))
    }

    @Test fun proactiveFollowUpToForeignOrUnknownTurnStaysSilent() {
        assertFalse(speak(parent = "tool-1", proactiveParent = "u-web", ownProactiveParent = false))
    }

    @Test fun foreignExecutionIdStaysSilentEvenWithoutDeviceId() {
        assertFalse(speak(foreignExec = true))
    }

    @Test fun ownExecutionIdIsSpoken() {
        assertTrue(speak(ownExec = true))
    }

    @Test fun unlabelledMessageStaysSilentWhenPositiveOwnershipRequired() {
        assertFalse(speak(messageSeq = 31800, requirePositiveOwnership = true))
    }

    @Test fun threadedAnswerToOurOwnTurnIsSpoken() {
        assertTrue(speak(parent = "u-mine", ownTurn = true))
    }

    @Test fun threadedAnswerToAForeignTurnStaysSilent() {
        assertFalse(speak(parent = "u-phone", ownTurn = false))
    }

    @Test fun threadMessageWithoutOwnProvenanceStaysSilent() {
        assertFalse(speak(isThread = true, requirePositiveOwnership = false))
    }

    @Test fun legacyFallbackSpeaksProactiveWithNoForeignQuestionWhenDeviceIdUnknown() {
        assertTrue(speak(messageSeq = 120, requirePositiveOwnership = false))
    }

    @Test fun legacyFallbackSilencesUnthreadedAnswerInsideForeignWindow() {
        assertFalse(
            speak(
                messageSeq = 103,
                requirePositiveOwnership = false,
                seen = OutsideRouting.Seen(lastForeignUserSeq = 100),
            )
        )
        assertFalse(
            speak(
                messageSeq = 106,
                requirePositiveOwnership = false,
                seen = OutsideRouting.Seen(lastForeignUserSeq = 100),
            )
        )
        assertTrue(
            speak(
                messageSeq = 107,
                requirePositiveOwnership = false,
                seen = OutsideRouting.Seen(lastForeignUserSeq = 100),
            )
        )
    }

    @Test fun legacyFallbackSilencesUnsequencedForeignQuestionForNinetySeconds() {
        val seen = OutsideRouting.Seen(lastForeignUserAtMs = 1_000)
        assertFalse(speak(requirePositiveOwnership = false, seen = seen, nowMs = 60_000))
        assertFalse(speak(requirePositiveOwnership = false, seen = seen, nowMs = 90_999))
        assertTrue(speak(requirePositiveOwnership = false, seen = seen, nowMs = 91_000))
    }

    @Test fun onlyTheCurrentTurnsOwnMessageFinishesIt() {
        assertTrue(OutsideRouting.joinsCurrentTurn(speak = true, sending = true, previousTurn = false))
        assertFalse(OutsideRouting.joinsCurrentTurn(speak = true, sending = true, previousTurn = true))
        assertFalse(OutsideRouting.joinsCurrentTurn(speak = false, sending = true, previousTurn = false))
        assertFalse(OutsideRouting.joinsCurrentTurn(speak = true, sending = false, previousTurn = false))
    }
}
