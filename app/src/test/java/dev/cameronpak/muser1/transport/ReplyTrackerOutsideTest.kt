package dev.cameronpak.muser1.transport

import org.junit.Assert.*
import org.junit.Test

/**
 * The outside-message contract the cross-device fix rests on: the parent id this message answers travels
 * through intact, so the caller can speak only about turns this gadget opened.
 */
class ReplyTrackerOutsideTest {
    private fun outsideEvent(id: String, parent: String, text: String, messageSeq: Long = 0) = """{"type":"event","seq":1,"event":"delta.message_done","payload":{"message_id":"$id","reply_to_message_id":"$parent","message_seq":$messageSeq,"display_text":"$text"}}"""
    @Test fun passesTheParentThroughForThreadedAnswers() {
        val r = ReplyTracker(onReply = { _, _, _ -> })
        var seen: Triple<String, String, String>? = null
        r.onOutside = { id, text, parent, _ -> seen = Triple(id, text, parent) }
        r.event(outsideEvent("a1", "phone-u7", "The parade starts at seven."))
        assertEquals(Triple("a1", "The parade starts at seven.", "phone-u7"), seen)
    }
    @Test fun blankParentForProactiveMessages() {
        val r = ReplyTracker(onReply = { _, _, _ -> })
        var parent: String? = null
        r.onOutside = { _, _, p, _ -> parent = p }
        r.event("""{"type":"event","seq":2,"event":"delta.message_done","payload":{"message_id":"a2","display_text":"News"}}""")
        assertEquals("", parent)
    }
    @Test fun passesTheChatSequenceThroughForUnthreadedAnswers() {
        val r = ReplyTracker(onReply = { _, _, _ -> })
        var seq = -1L
        r.onOutside = { _, _, _, messageSeq -> seq = messageSeq }
        r.event(outsideEvent("a4", "", "Answered the phone question", messageSeq = 30904))
        assertEquals(30904L, seq)
    }
    @Test fun isOwnMatchesOnlyThisGadgetAcknowledgedIds() {
        val r = ReplyTracker(onReply = { _, _, _ -> })
        r.ack("""{"message_id":"u-mine"}""")
        assertTrue(r.isOwn("u-mine")); assertFalse(r.isOwn("u-phone"))
        r.event(outsideEvent("a3", "u-phone", "answered the phone question"))
        assertFalse(r.isOwn("a3"))
    }
    @Test fun surfacesUserQuestionsBeforeTheInactiveRouting() {
        val r = ReplyTracker(onReply = { _, _, _ -> })
        val ids = mutableListOf<String>()
        r.onUserMessage = { id, _ -> ids.add(id) }
        // While the reply stream is inactive, user events would otherwise be swallowed by outside().
        r.event("""{"type":"event","seq":3,"event":"message.user","payload":{"message_id":"u9","display_text":"Asked on the phone"}}""")
        assertEquals(listOf("u9"), ids)
    }
}
