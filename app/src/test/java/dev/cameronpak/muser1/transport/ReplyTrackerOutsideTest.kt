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

    @Test fun finishTurnPreventsLaterUnthreadedPhoneRepliesFromHijackingDeliver() {
        val replies = mutableListOf<String>()
        val candidates = mutableListOf<OutsideRouting.Candidate>()
        val cards = mutableListOf<String>()
        val options = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { id, _, done -> if (done) replies.add(id) }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { _, _, candidate -> candidates.add(candidate) }
        tracker.onExtra = { kind, _ -> if (kind == "card") cards.add(kind) }
        tracker.onOptions = { id, _, _ -> options.add(id) }

        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-r1"}}""")
        tracker.event("""{"type":"event","seq":10,"event":"message.assistant","payload":{"message_id":"a-r1","chat_event_seq":10,"display_text":"On it.","chat_context":{"device_id":"r1-node"}}}""")
        tracker.finishTurn()

        // Phone asks a question and gets an unthreaded reply with widgets/options.
        tracker.event("""{"type":"event","seq":11,"event":"message.user","payload":{"message_id":"u-phone","chat_event_seq":11,"display_text":"Phone question","chat_context":{"device_id":"phone-dev"},"metadata":{"root_message_execution_id":"ex-phone"}}}""")
        tracker.event("""{"type":"event","seq":12,"event":"delta.text_append","payload":{"message_id":"a-phone","text":"Phone reply"}}""")
        tracker.event("""{"type":"event","seq":13,"event":"message.assistant","payload":{"message_id":"a-phone","chat_event_seq":12,"display_text":"Phone reply","chat_context":{"device_id":"phone-dev"},"metadata":{"root_message_execution_id":"ex-phone"},"widgets":[{"kind":"option","widget_id":"w1","data":{"options":["Yes","No"]}},{"kind":"card","widget_id":"c1","fallback_text":"Card"}]}}""")

        assertEquals(listOf("a-r1"), replies)
        assertTrue(cards.isEmpty())
        assertTrue(options.isEmpty())
        assertEquals(1, candidates.size)
        assertFalse(OutsideRouting.shouldSpeak(candidates.single()))
    }

    @Test fun proactiveReplyToMessageIdMatchesOwnTurnAndRejectsForeignTurn() {
        val candidates = mutableListOf<Pair<String, OutsideRouting.Candidate>>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { id, _, candidate -> candidates.add(id to candidate) }

        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-r1"}}""")
        tracker.finishTurn()

        tracker.event("""{"type":"event","seq":20,"event":"message.user","payload":{"message_id":"u-web","chat_event_seq":20,"display_text":"Web question","chat_context":{"device_id":"web-uuid"}}}""")
        tracker.event("""{"type":"event","seq":21,"event":"message.assistant","payload":{"message_id":"a-pro-ours","reply_to_message_id":"internal-1","chat_event_seq":21,"display_text":"Follow up for R1","metadata":{"proactive_reply_to_message_id":"u-r1"}}}""")
        tracker.event("""{"type":"event","seq":22,"event":"message.assistant","payload":{"message_id":"a-pro-web","reply_to_message_id":"internal-2","chat_event_seq":22,"display_text":"Follow up for Web","metadata":{"proactive_reply_to_message_id":"u-web"}}}""")

        assertEquals(2, candidates.size)
        assertTrue(OutsideRouting.shouldSpeak(candidates[0].second))
        assertFalse(OutsideRouting.shouldSpeak(candidates[1].second))
    }

    @Test fun unlabelledDeltaMessageDoneWaitsForAuthoritativeMessageAssistant() {
        val candidates = mutableListOf<Pair<String, OutsideRouting.Candidate>>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { id, _, candidate -> candidates.add(id to candidate) }

        // Live delta arrives first without chat_context or metadata.
        tracker.event("""{"type":"event","seq":30,"event":"delta.message_done","payload":{"message_id":"a-live","display_text":"Hello"}}""")
        assertTrue(candidates.isEmpty())

        // Stored message.assistant arrives right after with chat_context.device_id.
        tracker.event("""{"type":"event","seq":31,"event":"message.assistant","payload":{"message_id":"a-live","chat_event_seq":31,"display_text":"Hello","chat_context":{"device_id":"r1-node"}}}""")
        assertEquals(1, candidates.size)
        assertTrue(OutsideRouting.shouldSpeak(candidates.single().second))
    }

    @Test fun concurrentForeignUserAndReplyDuringActiveTurnCannotLeakIntoOnReply() {
        val replies = mutableListOf<String>()
        val candidates = mutableListOf<OutsideRouting.Candidate>()
        val tracker = ReplyTracker(onReply = { id, _, done -> if (done) replies.add(id) }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { _, _, candidate -> candidates.add(candidate) }

        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-r1"}}""")
        tracker.event("""{"type":"event","seq":40,"event":"message.user","payload":{"message_id":"u-phone","chat_event_seq":40,"display_text":"Phone","chat_context":{"device_id":"phone-dev"},"metadata":{"root_message_execution_id":"ex-phone"}}}""")
        // Unlabelled delta while foreign turn is pending must not hijack onReply.
        tracker.event("""{"type":"event","seq":41,"event":"delta.message_done","payload":{"message_id":"a-phone","display_text":"Phone answer"}}""")
        // Stored message.assistant confirms it belongs to phone-dev.
        tracker.event("""{"type":"event","seq":42,"event":"message.assistant","payload":{"message_id":"a-phone","chat_event_seq":42,"display_text":"Phone answer","chat_context":{"device_id":"phone-dev"},"metadata":{"root_message_execution_id":"ex-phone"}}}""")
        // R1's own answer arrives with chat_context.device_id == r1-node.
        tracker.event("""{"type":"event","seq":43,"event":"message.assistant","payload":{"message_id":"a-r1","chat_event_seq":43,"display_text":"R1 answer","chat_context":{"device_id":"r1-node"}}}""")

        assertEquals(listOf("a-r1"), replies)
        assertEquals(1, candidates.size)
        assertFalse(OutsideRouting.shouldSpeak(candidates.single()))
    }

    @Test fun ackDoesNotClaimReplyToMessageIdAsOwn() {
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-r1","reply_to_message_id":"u-phone"}}""")
        assertTrue(tracker.isOwn("u-r1"))
        assertFalse(tracker.isOwn("u-phone"))
    }

    @Test fun foreignPresentationEventsAreDropped() {
        val images = mutableListOf<String>()
        val extras = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.onImages = { id, _ -> images.add(id) }
        tracker.onExtra = { kind, _ -> extras.add(kind) }

        tracker.event("""{"type":"event","seq":50,"event":"delta.presentation","payload":{"id":"img-1","kind":"image","image_path":"workspace/a.png","chat_context":{"device_id":"phone-dev"}}}""")
        tracker.event("""{"type":"event","seq":51,"event":"delta.presentation","payload":{"id":"br-1","kind":"browser_task","data":{"display_state":"completed","activity_title":"Search"},"chat_context":{"device_id":"phone-dev"}}}""")

        assertTrue(images.isEmpty())
        assertTrue(extras.isEmpty())
    }

    @Test fun scheduledDeliveryCarryingInheritedDeviceIdAcrossStartAndDoneStaysSilent() {
        val candidates = mutableListOf<OutsideRouting.Candidate>()
        val cards = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { _, _, candidate -> candidates.add(candidate) }
        tracker.onExtra = { kind, _ -> if (kind == "card") cards.add(kind) }

        // Matches live wire behavior: delta.message_start carries metadata.message_kind=scheduled_delivery,
        // while delta.message_done carries chat_context.device_id without metadata.
        tracker.event("""{"type":"event","seq":60,"event":"delta.message_start","payload":{"message_id":"sched-1","chat_context":{"device_id":"r1-node"},"metadata":{"message_kind":"scheduled_delivery"}}}""")
        tracker.event("""{"type":"event","seq":61,"event":"delta.message_done","payload":{"message_id":"sched-1","message_seq":31126,"display_text":"Morning recap","chat_context":{"device_id":"r1-node"},"widgets":[{"kind":"card","widget_id":"c-sched","fallback_text":"Recap"}]}}""")

        assertTrue(cards.isEmpty())
        assertEquals(1, candidates.size)
        assertTrue(candidates.single().scheduledDelivery)
        assertFalse(OutsideRouting.shouldSpeak(candidates.single()))
    }

    @Test fun blankStreamedDoneOutsideWaitsForTheStoredMessage() {
        val delivered = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { id, text, _ -> delivered.add("$id:$text") }
        tracker.event("""{"type":"event","seq":70,"event":"delta.message_done","payload":{"message_id":"a-blank","chat_context":{"device_id":"r1-node"},"display_text":""}}""")
        tracker.event("""{"type":"event","seq":71,"event":"message.assistant","payload":{"message_id":"a-blank","chat_event_seq":71,"chat_context":{"device_id":"r1-node"},"display_text":"Real answer"}}""")
        assertEquals(listOf("a-blank:Real answer"), delivered)
    }

    @Test fun lateAnswerToAnOlderTurnIsRoutedOutsideAndMarkedAsPrevious() {
        val outside = mutableListOf<String>()
        val replies = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { id, _, done -> if (done) replies.add(id) }).apply { ourDeviceId = "r1-node" }
        tracker.onOutsideCandidate = { id, text, candidate ->
            outside.add("$id:$text:${candidate.ownTurn}:${tracker.isFromPreviousTurn(candidate.parent)}")
        }
        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-old"}}""")
        tracker.event("""{"type":"event","seq":80,"event":"message.assistant","payload":{"message_id":"a-old-first","chat_event_seq":80,"chat_context":{"device_id":"r1-node"},"display_text":"One sec."}}""")
        tracker.finishTurn()
        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-new"}}""")
        tracker.event("""{"type":"event","seq":81,"event":"delta.message_done","payload":{"message_id":"a-new","reply_to_message_id":"u-new","display_text":"New answer"}}""")
        tracker.event("""{"type":"event","seq":82,"event":"message.assistant","payload":{"message_id":"a-old-late","chat_event_seq":82,"reply_to_message_id":"u-old","display_text":"Old answer"}}""")
        assertEquals(listOf("a-old-first", "a-new"), replies)
        assertEquals(listOf("a-old-late:Old answer:true:true"), outside)
        assertFalse(tracker.isFromPreviousTurn("u-new"))
    }

    @Test fun acknowledgementReportsOwnTurnIdForRestarts() {
        val acked = mutableListOf<String>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { onOwnTurnAcked = { acked.add(it) } }
        tracker.begin()
        tracker.ack("""{"result":{"message_id":"u-acked"}}""")
        assertEquals(listOf("u-acked"), acked)
        assertTrue(tracker.isOwn("u-acked"))
    }

    @Test fun seededOwnTurnStaysOwnAcrossReconnect() {
        val seen = mutableListOf<OutsideRouting.Candidate>()
        val tracker = ReplyTracker(onReply = { _, _, _ -> }).apply { ourDeviceId = "r1-node" }
        tracker.seedOwnUserIds(listOf("u-before-restart"))
        tracker.onOutsideCandidate = { _, _, candidate -> seen.add(candidate) }
        tracker.event("""{"type":"event","seq":90,"event":"message.assistant","payload":{"message_id":"a-after","proactive_reply_to_message_id":"u-before-restart","chat_event_seq":90,"display_text":"Your delayed answer"}}""")
        assertTrue(seen.single().ownProactiveParent)
        assertTrue(OutsideRouting.shouldSpeak(seen.single()))
    }
}
