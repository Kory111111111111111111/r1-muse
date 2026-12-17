package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

/** How a call's two halves are laid out in the conversation: what the owner said, and under it what Muse answered. */
class CallRecordTest {
    private val history = mutableListOf<ConversationTurn>()
    private val record = CallRecord()
    private var now = 0L

    private fun said(id: String, text: String, before: ConversationTurn? = null) = record.said(id, text, now, history, before)
    private fun answered(id: String, text: String) { (record.turnForAnswer(now) ?: ConversationTurn().also { history.add(it) }).replies[id] = text }
    private fun shown() = history.map { (it.user ?: "-") + " > " + it.replies.values.joinToString(" | ").ifEmpty { "-" } }

    @Test fun eachThingSaidGetsMusesAnswerUnderIt() {
        record.begin()
        said("u1", "What time is it"); answered("m1", "Ten past four")
        said("u2", "And the weather"); answered("m2", "Sunny")
        assertEquals(listOf("What time is it > Ten past four", "And the weather > Sunny"), shown())
    }

    @Test fun twoThingsSaidBeforeAnAnswerShareOneTurn() {
        record.begin()
        said("u1", "Wait"); said("u2", "What time is it"); answered("m1", "Ten past four")
        assertEquals(listOf("Wait\nWhat time is it > Ten past four"), shown())
    }

    @Test fun twoAnswersToOneThingSaidStayTogether() {
        record.begin()
        said("u1", "Tell me a joke"); answered("m1", "One sec"); answered("m2", "Here it is")
        assertEquals(listOf("Tell me a joke > One sec | Here it is"), shown())
    }

    @Test fun aCorrectedTranscriptReplacesItsLineOnly() {
        record.begin()
        said("u1", "Wate"); said("u2", "What time is it"); said("u1", "Wait")
        assertEquals(listOf("Wait\nWhat time is it > -"), shown())
    }

    @Test fun musesGreetingBeforeAnythingIsSaidIsATurnOfItsOwn() {
        record.begin()
        answered("m1", "Hi there"); said("u1", "Hello"); answered("m2", "How can I help")
        assertEquals(listOf("- > Hi there", "Hello > How can I help"), shown())
    }

    // The last thing said on a call often gets no answer. It must not swallow what comes later.
    @Test fun aNewCallDoesNotAnswerTheLastOnesUnansweredLine() {
        record.begin(); said("u1", "Ok bye")
        record.begin(); answered("m1", "Hi again")
        assertEquals(listOf("Ok bye > -", "- > Hi again"), shown())
    }

    @Test fun anAnswerLongAfterTheLastWordIsNotPutUnderIt() {
        record.begin(); said("u1", "Ok bye")
        now = CallRecord.FRESH_MS; answered("m1", "A message about something else")
        assertEquals(listOf("Ok bye > -", "- > A message about something else"), shown())
    }

    @Test fun aCardOnTheTurnDoesNotCountAsMusesAnswer() {
        record.begin(); said("u1", "Find me a hotel")
        history.last().replies["card-1"] = "Hotels in Rome"
        answered("m1", "Here are three")
        assertEquals(listOf("Find me a hotel > Hotels in Rome | Here are three"), shown())
    }

    @Test fun aLineThatArrivesWhileTheOwnerHasStartedANewTurnGoesBeforeIt() {
        record.begin(); said("u1", "First"); answered("m1", "Yes")
        val own = ConversationTurn(user = "Asked with the side button").also { history.add(it) }
        said("u2", "Bye", before = own)
        assertEquals(listOf("First > Yes", "Bye > -", "Asked with the side button > -"), shown())
    }
}
