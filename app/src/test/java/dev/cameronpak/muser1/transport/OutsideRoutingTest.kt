package dev.cameronpak.muser1.transport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the speak/stay-silent decision for messages this gadget did not open, including the fallback
 * direction when the chat sequence is missing or no longer lines up.
 */
class OutsideRoutingTest {
    private fun speak(
        parent: String = "",
        messageSeq: Long = 0,
        ownTurn: Boolean = false,
        seen: OutsideRouting.Seen = OutsideRouting.Seen(),
        nowMs: Long = 0,
    ) = OutsideRouting.shouldSpeak(parent, messageSeq, ownTurn, seen, nowMs)

    @Test fun proactiveMessageWithNoForeignQuestionIsSpoken() {
        assertTrue(speak(parent = "", messageSeq = 120))
    }

    @Test fun threadedAnswerToOurOwnTurnIsSpoken() {
        assertTrue(speak(parent = "u-mine", ownTurn = true))
    }

    @Test fun threadedAnswerToAForeignTurnStaysSilent() {
        assertFalse(speak(parent = "u-phone", ownTurn = false))
    }

    @Test fun unthreadedAnswerInsideTheForeignWindowStaysSilent() {
        assertFalse(speak(messageSeq = 103, seen = OutsideRouting.Seen(lastForeignUserSeq = 100)))
    }

    @Test fun foreignWindowAllowsForTaskSlots() {
        // Six slots after the question is still its answer; the seventh is a new message.
        assertFalse(speak(messageSeq = 106, seen = OutsideRouting.Seen(lastForeignUserSeq = 100)))
        assertTrue(speak(messageSeq = 107, seen = OutsideRouting.Seen(lastForeignUserSeq = 100)))
    }

    @Test fun ourLaterQuestionEndsTheForeignClaim() {
        val seen = OutsideRouting.Seen(lastForeignUserSeq = 100, lastOwnUserSeq = 104)
        assertFalse(speak(messageSeq = 103, seen = seen)) // still trailing the phone's question
        assertTrue(speak(messageSeq = 105, seen = seen)) // after ours
    }

    @Test fun unsequencedForeignQuestionSilencesForNinetySeconds() {
        val seen = OutsideRouting.Seen(lastForeignUserAtMs = 1_000)
        assertFalse(speak(seen = seen, nowMs = 60_000))
        assertFalse(speak(seen = seen, nowMs = 90_999))
        assertTrue(speak(seen = seen, nowMs = 91_000))
    }

    @Test fun missingSequenceOnTheAnswerUsesTheTimeMemory() {
        val seen = OutsideRouting.Seen(lastForeignUserSeq = 100, lastForeignUserAtMs = 1_000)
        assertFalse(speak(messageSeq = 0, seen = seen, nowMs = 5_000))
        assertTrue(speak(messageSeq = 0, seen = seen, nowMs = 120_000))
    }
}
