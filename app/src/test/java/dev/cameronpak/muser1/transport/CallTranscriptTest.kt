package dev.cameronpak.muser1.transport

import org.junit.Assert.*
import org.junit.Test

/** What the owner says on a live call arrives as message.user events; the tracker hands them on while the gadget is on a call. */
class CallTranscriptTest {
    private var onCall = true
    private val heard = mutableListOf<String>()
    private val tracker = ReplyTracker({}) { _, _, _ -> }.also { it.onCall = { onCall }; it.onCallUser = { id, text -> heard.add("$id:$text") } }

    private fun said(id: String, text: String, ready: Boolean? = true) =
        tracker.event("""{"type":"event","seq":5,"event":"message.user","payload":{"message_id":"$id","display_text":"$text"${if (ready == null) "" else ""","display_text_ready":$ready"""}}}""")

    @Test fun whatTheOwnerSaysOnACallIsReportedOncePerMessage() {
        said("a", "Hello"); said("a", "Hello") // the server sends each one twice
        said("b", "How are you", ready = null) // a message with no readiness flag is a finished one
        assertEquals(listOf("a:Hello", "b:How are you"), heard)
    }

    @Test fun aCorrectedTranscriptIsReportedAgain() {
        said("a", "Helo"); said("a", "Hello")
        assertEquals(listOf("a:Helo", "a:Hello"), heard)
    }

    @Test fun offACallNothingIsReported() {
        onCall = false
        said("typed-on-the-phone", "Buy milk")
        onCall = true; said("a", "Hello"); onCall = false; said("b", "Typed after the call")
        assertEquals(listOf("a:Hello"), heard)
    }

    @Test fun placeholdersAndUnfinishedTranscriptsAreSkipped() {
        said("a", "[Voice note]"); said("b", "half a sente", ready = false); said("c", "")
        assertTrue(heard.isEmpty())
    }

    @Test fun theGadgetsOwnVoiceNotesAreNeverCallLines() {
        tracker.begin()
        said("first", "Asked before the acknowledgement arrives") // not yet known to be the gadget's own: held back
        tracker.ack("""{"result":{"message_id":"first"}}""")
        said("first", "Asked with the side button")
        tracker.begin(); tracker.ack("""{"result":{"message_id":"second"}}""")
        said("first", "Asked with the side button, sent again by the server") // an earlier note is still the gadget's own
        said("second", "Another one")
        assertTrue(heard.toString(), heard.isEmpty())
    }
}
