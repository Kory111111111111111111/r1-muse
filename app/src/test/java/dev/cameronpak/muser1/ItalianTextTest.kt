package dev.cameronpak.muser1

import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ItalianTextTest {
    /** Every text written in three languages in the app needs an Italian entry, or that line shows in English. */
    @Test fun everyThreeLanguageTextHasItalian() {
        val literal = "\"((?:[^\"\\\\]|\\\\.)*)\""
        val call = Regex("\\b(?:t|funText|UiText\\.text)\\(\\s*(?:(?:this(?:@\\w+)?|context)\\s*,\\s*)?$literal\\s*,\\s*$literal\\s*,\\s*$literal")
        val english = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { file ->
            call.findAll(file.readText()).map { it.groupValues[3] } }
            .filterNot { '$' in it }.map { it.replace("\\n", "\n") }.toSet()
        assertTrue("found only ${english.size} texts", english.size > 200)
        assertEquals(emptyList<String>(), (english + UiText.rows.map { it[2] }).filterNot(ItalianText::has).sorted())
    }
    @Test fun linesWithAValueKeepIt() {
        assertEquals("Batteria scarica: 12%", ItalianText.of("Battery low: 12%"))
        assertEquals("Cerchio, taglio 10%", ItalianText.of("Circle, cut 10%"))
        assertEquals("1.3, è uscita la 1.4", ItalianText.of("1.3, 1.4 is out"))
        assertEquals("Trascrizione: Coreano", ItalianText.of("Transcribing Korean"))
        assertEquals("Segnale 3/4", ItalianText.of("Signal 3/4"))
        assertEquals("pioggia 40%", ItalianText.of("40% rain"))
        assertEquals("GIOCHI 2 - 1", ItalianText.of("GAMES 2 - 1"))
        assertTrue(ItalianText.of("This device runs 1.3. To update, connect it to the computer by USB.").startsWith("Questo dispositivo ha la 1.3."))
    }
    @Test fun otherLanguagesReachItalianAndUnknownTextPasses() {
        assertEquals("Annulla", UiText.translate(DisplayLanguage.IT, "취소"))
        assertEquals("Annulla", UiText.translate(DisplayLanguage.IT, "Cancel"))
        assertEquals("Il treno parte alle 9", UiText.translate(DisplayLanguage.IT, "Il treno parte alle 9"))
    }
    @Test fun weatherReadsNaturally() {
        assertEquals("Sereno", ClockWeather.description(DisplayLanguage.IT, 0))
        assertEquals("Temporale", ClockWeather.description(DisplayLanguage.IT, 99))
    }
    @Test fun timersInItalian() {
        assertEquals(ClockCommand("timer", seconds = 180), LocalClockCommand.parse("Metti un timer di 3 minuti"))
        assertEquals(ClockCommand("timer", seconds = 300), LocalClockCommand.parse("timer di cinque minuti"))
        assertEquals(ClockCommand("timer", seconds = 3600), LocalClockCommand.parse("timer di un'ora"))
        assertEquals(ClockCommand("timer", seconds = 5400), LocalClockCommand.parse("timer di 1 ora e 30 minuti"))
        assertEquals("help", LocalClockCommand.parse("timer di mezz'ora")!!.kind)
        assertEquals("manage", LocalClockCommand.parse("annulla il timer")!!.kind)
    }
    @Test fun alarmsInItalian() {
        assertEquals(ClockCommand("alarm", hour = 7, day = "tomorrow"), LocalClockCommand.parse("Svegliami domani alle 7"))
        assertEquals(ClockCommand("alarm", hour = 7, minute = 30), LocalClockCommand.parse("sveglia alle 7 e mezza"))
        assertEquals(ClockCommand("alarm", hour = 7, minute = 45), LocalClockCommand.parse("sveglia alle 7:45"))
        assertEquals(ClockCommand("alarm", hour = 20, day = "today"), LocalClockCommand.parse("sveglia stasera alle 8"))
        assertEquals(ClockCommand("alarm", hour = 8, weekdays = true), LocalClockCommand.parse("sveglia alle 8 nei giorni feriali"))
        assertEquals("help", LocalClockCommand.parse("non svegliarmi alle 7")!!.kind)
        assertEquals("help", LocalClockCommand.parse("sveglia dopodomani alle 7")!!.kind)
        assertNull(LocalClockCommand.parse("Che ore sono a Tokyo?"))
    }
    @Test fun remindersInItalian() {
        val now = ZonedDateTime.of(2026, 12, 10, 12, 0, 0, 0, ZoneId.of("Europe/Rome"))
        val soon = ReminderCommand.parse("Ricordami tra 10 minuti di chiamare Anna", now = now)!!
        assertEquals(now.toInstant().toEpochMilli() + 600_000, soon.at)
        val later = ReminderCommand.parse("Ricordami domani alle 9 di comprare il latte", now = now)!!
        assertEquals(9, later.hour); assertEquals("tomorrow", later.day)
        assertEquals("help", ReminderCommand.parse("Ricordami il 3 marzo alle 9 del dentista", now = now)!!.kind)
    }
    /** Rows added to Settings after the Italian list was written, with every value they can show. */
    @Test fun laterSettingsHaveItalian() {
        val shown = listOf("Rotation", "Without Muse's voice", VoiceFallback.label(true), VoiceFallback.label(false)) + Tumble.entries.map { it.label }
        assertEquals(emptyList<String>(), shown.filterNot(ItalianText::has))
        assertEquals("Rotazione", ItalianText.of("Rotation"))
        assertEquals("Solo testo", ItalianText.of(VoiceFallback.label(false)))
    }
    @Test fun waitingPhrasesInItalian() {
        assertEquals(WaitingTopic.WEATHER, ReplyWaiting.topic("Che tempo fa oggi?"))
        assertEquals("Ci penso…", ReplyWaiting.phrase(WaitingTopic.THINKING, "it", 0))
    }
}
