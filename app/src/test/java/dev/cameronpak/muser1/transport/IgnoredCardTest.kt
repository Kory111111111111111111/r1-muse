package dev.cameronpak.muser1.transport

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** A card the app cannot show used to vanish without a trace; now the tracker reports its kind so it can be counted. */
class IgnoredCardTest {
    private val ignored = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val asked = mutableListOf<List<String>>()
    private val notes = mutableListOf<String>()
    private val tracker = ReplyTracker({}) { _, _, _ -> }.also {
        it.onExtra = { kind, data ->
            if (kind == "card") shown.add(data.optString("text"))
            if (kind == "ignored") ignored.add(data.optString("id") + ":" + data.optString("kind"))
        }
        it.onOptions = { _, _, labels -> asked.add(labels) }
        it.log = { line -> notes.add(line) }
    }

    private fun payload(id: String, widget: String) = JSONObject("""{"message_id":"$id","content":"Here is your week.","widgets":[$widget]}""")
    private fun message(id: String, widget: String) =
        tracker.event(JSONObject().put("type", "event").put("seq", 0).put("event", "message.assistant").put("payload", payload(id, widget)).toString())

    @Test fun aCardOfAnUnknownKindWithNoFallbackTextIsReportedByKind() {
        message("m1", """{"widget_id":"w1","kind":"week_ahead","data":{"title":"The week ahead","items":[{"label":"Dentist"}]}}""")
        assertEquals(listOf("w1:week_ahead"), ignored)
        assertTrue(shown.isEmpty())
    }

    @Test fun itsFieldNamesAreNotedButNeverItsContent() {
        message("m1", """{"widget_id":"w1","kind":"week_ahead","data":{"title":"The week ahead","items":[{"label":"Dentist"}]}}""")
        val note = notes.single { it.startsWith("card ignored") }
        assertTrue(note, "week_ahead" in note && "title" in note && "items" in note)
        assertFalse(note, "Dentist" in note || "The week ahead" in note)
    }

    // A card whose data is keyed by something personal must not put that in the log.
    @Test fun fieldNamesAreMadeSafeShortenedAndCapped() {
        val keys = (1..50).joinToString(",") { """"k$it":1""" }
        message("m1", """{"widget_id":"w1","kind":"contacts","data":{"jane.doe@example.com <Jane Doe>":1,"${"x".repeat(90)}":1,$keys}}""")
        val note = notes.single { it.startsWith("card ignored") }
        assertFalse(note, "@" in note || "<" in note || " Doe" in note)
        assertFalse(note, "x".repeat(41) in note)
        assertTrue(note, note.substringAfter("fields=").split(",").size <= 30)
    }

    @Test fun cardsThatAreShownAreNotReported() {
        message("m1", """{"widget_id":"w1","kind":"anything","fallback_text":"Three things today"}""")
        message("m2", """{"widget_id":"w2","kind":"option","data":{"options":["Yes","No"]}}""")
        assertEquals(listOf("Three things today"), shown)
        assertEquals(listOf(listOf("Yes", "No")), asked)
        assertTrue(ignored.isEmpty())
    }

    // A Space that failed to build is a kind the app knows and leaves out on purpose.
    @Test fun aKindThatIsHandledElsewhereIsNotReported() {
        message("m1", """{"widget_id":"w1","kind":"space_build_completed","data":{"space_slug":"dice","construction_status":"failed"}}""")
        assertTrue(ignored.isEmpty())
    }

    @Test fun theSameCardSeenAgainIsReportedOnce() {
        val widget = """{"widget_id":"w1","kind":"week_ahead","data":{}}"""
        message("m1", widget); message("m1", widget)
        assertEquals(listOf("w1:week_ahead"), ignored)
    }

    // The test aid that shows stored cards again must not count them again.
    @Test fun replayingStoredCardsDoesNotReportThem() {
        tracker.replayCards(payload("m1", """{"widget_id":"w1","kind":"week_ahead","data":{}}"""), "-again")
        assertTrue(ignored.isEmpty())
    }

    @Test fun aKindIsMadeSafeAndANamelessOneStillCounts() {
        message("m1", """{"widget_id":"w1","kind":"odd kind/with <stuff>","data":{}}""")
        message("m2", """{"widget_id":"w2","kind":"","data":{}}""")
        assertEquals(listOf("w1:oddkindwithstuff", "w2:unnamed"), ignored)
    }
}
