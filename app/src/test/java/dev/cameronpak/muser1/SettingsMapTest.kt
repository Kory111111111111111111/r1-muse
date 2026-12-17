package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class SettingsMapTest {
    private fun row(group: String, title: String, value: String = "") = SettingsRow(group, title, { value }) {}
    private val rows = listOf(
        row("Device", "Sound", "All"), row("Device", "Wi-Fi and system"), row("Appearance", "Theme", "Muse's colour"),
        row("Appearance", "Rotation", "System"), row("Device", "Bluetooth"), row("Device", "Music controls", "On"),
        row("Agent", "Muse's own voice", "On"), row("Agent", "Without Muse's voice", "Text only"), row("Agent", "Live call", "Tap, or double press the side button"),
        row("Agent", "Ignored from Muse", "Nothing"), row("Security", "Pair with Muse again"), row("More", "Version", "1.6"))

    @Test fun thePagesComeInOneOrderAndEmptyOnesAreLeftOut() {
        assertEquals(listOf("Voice and sound", "Display", "Muse", "Device", "About"), SettingsMap.pages(rows))
        assertEquals(listOf("Device", "About"), SettingsMap.pages(listOf(row("More", "Version"), row("Device", "Bluetooth"))))
    }
    @Test fun theThreeVoiceRowsSitTogetherWhateverGroupTheyCameFrom() {
        assertEquals(listOf("Sound", "Muse's own voice", "Without Muse's voice"), SettingsMap.rows(rows, "Voice and sound").map { it.title })
    }
    @Test fun aPageKeepsItsRowsInAFixedOrderNotTheListsOrder() {
        assertEquals(listOf("Live call", "Pair with Muse again", "Ignored from Muse"), SettingsMap.rows(rows, "Muse").map { it.title })
        assertEquals(listOf("Wi-Fi and system", "Bluetooth", "Music controls"), SettingsMap.rows(rows, "Device").map { it.title })
    }
    @Test fun aRowNobodyPlacedGoesByItsOldGroupAndAnUnknownGroupBecomesAPage() {
        assertEquals("Display", SettingsMap.page(row("Appearance", "Something new")))
        assertEquals("Muse", SettingsMap.page(row("Agent", "Something new"))); assertEquals("Muse", SettingsMap.page(row("Security", "Something new")))
        assertEquals("About", SettingsMap.page(row("More", "Something new"))); assertEquals("Device", SettingsMap.page(row("Device", "Something new")))
        assertEquals(listOf("Device", "Plugins"), SettingsMap.pages(listOf(row("Plugins", "One"), row("Device", "Bluetooth"))))
        assertEquals(listOf("Theme", "Rotation", "Something new"), SettingsMap.rows(rows + row("Appearance", "Something new"), "Display").map { it.title })
    }
    @Test fun aPageIsSummedUpByItsFirstRows() {
        assertEquals("Sound, Muse's own voice, Without Muse's voice", SettingsMap.summary(listOf("Sound", "Muse's own voice", "Without Muse's voice", "More")))
        assertEquals("Version", SettingsMap.summary(listOf("Version")))
    }
    @Test fun searchLooksAtTitlesAndValuesWithoutCaseOrAccents() {
        val shown = listOf("Suono" to "Tutte", "Rotazione" to "Sistema", "Modalità" to "Attivo")
        assertEquals(listOf(1), SettingsMap.search(shown, "ROTA")); assertEquals(listOf(2), SettingsMap.search(shown, "modalita"))
        assertEquals(listOf(1), SettingsMap.search(shown, " sistema ")); assertEquals(emptyList<Int>(), SettingsMap.search(shown, "zzz"))
        assertEquals(emptyList<Int>(), SettingsMap.search(shown, "  "))
    }
    @Test fun onlyOnAndOffAreDrawnAsASwitch() {
        assertEquals(true, SettingsMap.switched("On")); assertEquals(false, SettingsMap.switched("Off")); assertNull(SettingsMap.switched("System")); assertNull(SettingsMap.switched(""))
    }
    @Test fun everyNewTextHasItalian() {
        val shown = SettingsMap.pages(rows) + listOf("Search settings", "No results") + listOf("Sound", "Muse's own voice", "Without Muse's voice").mapNotNull { SettingsMap.hint(it) }
        assertEquals(emptyList<String>(), shown.filterNot(ItalianText::has))
        assertEquals(3, listOf("Sound", "Muse's own voice", "Without Muse's voice").mapNotNull { SettingsMap.hint(it) }.size)
    }
}
