package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class TrayItemsTest {
    @Test fun everythingShowsUntilTheOwnerHidesSomething() {
        assertEquals(listOf("camera", "notes", "chat", "spaces", "toys", "settings"), TrayItems.shown(emptySet()))
    }
    @Test fun hiddenButtonsLeaveTheTrayAndTheRestKeepTheirOrder() {
        assertEquals(listOf("camera", "chat", "settings"), TrayItems.shown(setOf("toys", "notes", "spaces")))
    }
    @Test fun settingsCanNeverBeHiddenSoThereIsAlwaysAWayBack() {
        assertEquals(listOf("settings"), TrayItems.shown(setOf("camera", "notes", "chat", "spaces", "toys", "settings")))
        assertFalse("settings" in TrayItems.choices)
    }
    @Test fun aNameThatIsNoButtonIsIgnored() {
        assertEquals(6, TrayItems.shown(setOf("nothing")).size)
        assertEquals("5 of 5", TrayItems.label(setOf("nothing")))
    }
    @Test fun theRowSaysHowManyShow() {
        assertEquals("5 of 5", TrayItems.label(emptySet())); assertEquals("4 of 5", TrayItems.label(setOf("toys")))
        assertEquals("0 of 5", TrayItems.label(TrayItems.choices.toSet()))
    }
    @Test fun tickingAButtonShowsItAndUntickingHidesIt() {
        assertEquals(setOf("toys"), TrayItems.set(emptySet(), "toys", shown = false))
        assertEquals(emptySet<String>(), TrayItems.set(setOf("toys"), "toys", shown = true))
    }
    @Test fun theOrderIsTheOwnersWithAnythingNewAtTheEnd() {
        assertEquals(listOf("camera", "notes", "chat", "spaces", "toys", "settings"), TrayItems.order(null))
        assertEquals(listOf("settings", "chat", "camera", "notes", "spaces", "toys"), TrayItems.order("settings,chat"))
        // A name that is no button, or one given twice, is dropped.
        assertEquals(listOf("toys", "camera", "notes", "chat", "spaces", "settings"), TrayItems.order("toys,nothing,toys"))
    }
    @Test fun aButtonMovesOnePlaceAndStopsAtTheEnds() {
        val start = TrayItems.order(null)
        assertEquals(listOf("notes", "camera", "chat", "spaces", "toys", "settings"), TrayItems.move(start, "notes", up = true))
        assertEquals(listOf("camera", "chat", "notes", "spaces", "toys", "settings"), TrayItems.move(start, "notes", up = false))
        assertEquals(start, TrayItems.move(start, "camera", up = true)); assertEquals(start, TrayItems.move(start, "settings", up = false))
        assertEquals(start, TrayItems.move(start, "nothing", up = true))
    }
    @Test fun theTrayFollowsTheOrderAndSettingsMayMoveToo() {
        assertEquals(listOf("settings", "chat", "camera"), TrayItems.shown(setOf("toys", "notes", "spaces"), TrayItems.order("settings,chat")))
        assertEquals("settings,chat,camera,notes,spaces,toys", TrayItems.stored(TrayItems.order("settings,chat")))
    }
    @Test fun everyNameAndTheRowHaveItalian() {
        val shown = TrayItems.choices.map { TrayItems.name(it) } + listOf("Tray buttons", TrayItems.label(setOf("toys")))
        assertEquals(emptyList<String>(), shown.filterNot(ItalianText::has))
        assertEquals("4 di 5", ItalianText.of("4 of 5"))
    }
}
