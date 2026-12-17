package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceListTest {
    @Test fun addsNewSpacesToTheFrontAndReplacesRenames() {
        val merged = SpaceList.merge(
            before = listOf("old" to "Old", "dice" to "Dice"),
            hidden = emptySet(),
            found = listOf("dice" to "Dice Roller", "notes" to "Notes", "notes" to "Duplicate"),
            front = true,
        )

        assertTrue(merged.changed)
        assertEquals(listOf("dice" to "Dice Roller", "notes" to "Notes", "old" to "Old"), merged.list)
    }

    @Test fun preservesRemovedSpacesUnlessRestoring() {
        val before = listOf("notes" to "Notes")
        val hidden = setOf("dice")
        val keepHidden = SpaceList.merge(before, hidden, listOf("dice" to "Dice", "notes" to "Notes"), front = true)

        assertFalse(keepHidden.changed)
        assertEquals(before, keepHidden.list)
        assertEquals(hidden, keepHidden.hidden)

        val restored = SpaceList.merge(before, hidden, listOf("dice" to "Dice"), front = true, restoreHidden = true)

        assertTrue(restored.changed)
        assertEquals(listOf("dice" to "Dice", "notes" to "Notes"), restored.list)
        assertEquals(emptySet<String>(), restored.hidden)
    }

    @Test fun libraryRefreshAppendsAndFrontInsertKeepsTheCap() {
        val room = (0 until SpaceList.LIMIT - 1).map { "space-$it" to "Space $it" }

        val appended = SpaceList.merge(room, emptySet(), listOf("new" to "New", "space-0" to "Space 0"), front = false)
        assertEquals(SpaceList.LIMIT, appended.list.size)
        assertEquals("space-0" to "Space 0", appended.list.first())
        assertEquals("new" to "New", appended.list.last())

        val before = (0 until SpaceList.LIMIT).map { "space-$it" to "Space $it" }
        val front = SpaceList.merge(before, emptySet(), listOf("new" to "New"), front = true)
        assertEquals(SpaceList.LIMIT, front.list.size)
        assertEquals("new" to "New", front.list.first())
        assertEquals("space-${SpaceList.LIMIT - 2}" to "Space ${SpaceList.LIMIT - 2}", front.list.last())
        assertFalse(front.list.any { it.first == "space-${SpaceList.LIMIT - 1}" })
    }

    @Test fun encodeAndParseSkipMalformedRows() {
        val spaces = listOf("dice" to "Dice Roller", "notes" to "Notes")
        assertEquals(spaces, SpaceList.parse(SpaceList.encode(spaces)))
        assertEquals(
            listOf("dice" to "Dice Roller"),
            SpaceList.parse("""[{"slug":"dice","name":"Dice Roller"},{"slug":"../bad","name":"Bad"},{"slug":"x","name":""},null]"""),
        )
        assertEquals(emptyList<Pair<String, String>>(), SpaceList.parse("not json"))
    }
}
