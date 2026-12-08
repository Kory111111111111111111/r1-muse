package dev.cameronpak.muser1

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BriefingStoreTest {
    @Test fun parsesStructuredCommandParamsAndRoundTrips() {
        val params = JSONObject()
            .put("headline", "Light morning, two things on deck")
            .put("items", JSONArray()
                .put(JSONObject()
                    .put("tag", "schedule")
                    .put("title", "Design sync at 10:30")
                    .put("detail", "Review R1 summary swipe flow with the team.")
                    .put("follow_up", "What's on the agenda for the 10:30 design sync?"))
                .put(JSONObject()
                    .put("tag", "weather")
                    .put("title", "Clear, 68°")
                    .put("detail", "Light breeze all afternoon.")))

        val parsed = BriefingParser.fromCommandParams(params, nowMs = 1_700_000_000_000L)
        assertNotNull(parsed)
        parsed!!
        assertEquals("Light morning, two things on deck", parsed.headline)
        assertEquals(2, parsed.items.size)
        assertEquals("SCHEDULE", parsed.items[0].tag)
        assertEquals("What's on the agenda for the 10:30 design sync?", parsed.items[0].prompt())
        assertTrue(parsed.items[1].prompt().contains("Clear, 68°"))

        val decoded = decodeBriefing(encodeBriefing(parsed))
        assertEquals(parsed, decoded)
    }

    @Test fun parsesStringifiedItemsArrayAndCapsAtEight() {
        val arr = JSONArray()
        for (i in 1..10) {
            arr.put(JSONObject().put("title", "Item $i").put("detail", "Detail $i"))
        }
        val params = JSONObject()
            .put("headline", "Busy day")
            .put("items", arr.toString())

        val parsed = BriefingParser.fromCommandParams(params, nowMs = 42L)
        assertNotNull(parsed)
        assertEquals(8, parsed!!.items.size)
        assertEquals("BRIEF", parsed.items[0].tag)
    }

    @Test fun rejectsEmptyCommandParams() {
        assertNull(BriefingParser.fromCommandParams(JSONObject()))
        assertNull(decodeBriefing("not json"))
    }

    @Test fun fallsBackToPlainTextBriefing() {
        val text = """
            Quiet Tuesday ahead.
            - Weather: Sunny and 72° with zero rain expected.
            - Reminder: Call the dentist before 3 PM.
        """.trimIndent()

        val parsed = BriefingParser.fromPlainText(text, nowMs = 99L)
        assertNotNull(parsed)
        parsed!!
        assertEquals("Quiet Tuesday ahead.", parsed.headline)
        assertEquals(2, parsed.items.size)
        assertEquals("WEATHER", parsed.items[0].tag)
        assertEquals("Weather", parsed.items[0].title)
        assertEquals("Sunny and 72° with zero rain expected.", parsed.items[0].detail)
        assertEquals("REMINDER", parsed.items[1].tag)
    }

    @Test fun holdingReplyIsNotABriefingCandidate() {
        // Muse's documented two-message pattern: a short holding reply, then the real answer.
        val holding = listOf(
            "Give me a second while I look that up.",
            "One sec, checking your calendar.",
            "Let me pull that together for you.",
        )
        holding.forEach {
            assertFalse("should not end the briefing wait: \"$it\"", BriefingParser.isBriefingCandidate(it))
            assertNull("holding reply must not become a briefing", BriefingParser.fromPlainText(it))
        }
    }

    @Test fun substantiveRepliesRemainBriefingCandidates() {
        assertTrue(BriefingParser.isBriefingCandidate(
            "- Weather: Sunny and 72°.\n- Reminder: Dentist at 3 PM.\n- News: Flight prices dropped."))
        assertTrue(BriefingParser.isBriefingCandidate(
            "Here is your day: a morning design sync, an afternoon dentist visit, and clear skies all evening, so the walk should be pleasant."))
        assertFalse(BriefingParser.isBriefingCandidate("Sure, give me a moment."))
        assertFalse(BriefingParser.isBriefingCandidate(""))
    }

    @Test fun plainTextHandlesNoColonDashAndLongLines() {
        // No colon separator: falls back to the dash, then to title-only items.
        val dash = BriefingParser.fromPlainText("Busy day\n- Dentist at 3 PM - downtown clinic", nowMs = 1L)
        assertNotNull(dash)
        assertEquals(1, dash!!.items.size)
        assertEquals("Dentist at 3 PM", dash.items[0].title)
        assertEquals("downtown clinic", dash.items[0].detail)

        // A two-line answer with no separator: the first line becomes the headline, the second the item.
        val long = BriefingParser.fromPlainText(
            "Your afternoon is packed.\nA 2 PM design sync with the platform team, then the dentist across town at 4.", nowMs = 2L)
        assertNotNull(long)
        assertEquals(1, long!!.items.size)
        assertEquals("Your afternoon is packed.", long.headline)
        assertTrue(long.items[0].title.contains("2 PM design sync"))

        // A first line within the 120-character limit becomes the headline; the rest items.
        val capped = BriefingParser.fromPlainText("Rain is likely after four this afternoon with gusts up to twenty miles an hour inland\nSecond line here", nowMs = 3L)
        assertNotNull(capped)
        assertEquals(1, capped!!.items.size)
        assertEquals("Second line here", capped.items[0].title)
    }

    @Test fun promptUsesDetailOnlyWhenFollowUpMissing() {
        val withDetail = BriefingItem("TAG", "Title", "Some detail")
        assertTrue(withDetail.prompt().startsWith("Tell me more about"))
        assertTrue(withDetail.prompt().contains("Some detail"))
        val blank = BriefingItem("TAG", "Title", "")
        assertEquals("Tell me more about: Title", blank.prompt())
    }

    @Test fun buildsConversationalUpdatePromptWithCurrentContext() {
        val weather = BriefingItem("WEATHER", "Rainy, 58°", "Showers until noon")
        val dentist = BriefingItem("REMINDER", "Dentist at 3 PM", "Downtown clinic")
        val current = BriefingSnapshot("Rainy afternoon", listOf(weather, dentist), 100L)

        val prompt = BriefingPrompts.askToUpdateItem(current, dentist)
        assertTrue(prompt.contains("Dentist at 3 PM"))
        assertTrue(prompt.contains("Briefly ask me what I'd like to change"))
        assertTrue(prompt.contains("display.show_briefing"))
        assertTrue(prompt.contains("Rainy, 58°"))
    }
}
