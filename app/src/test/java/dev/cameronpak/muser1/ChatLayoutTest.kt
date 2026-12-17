package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class ChatLayoutTest {
    @Test fun avatarSitsSmallAtTheTopRight() {
        val box = ChatLayout.avatar(width = 480, margin = 8)
        assertEquals(96, box.side); assertEquals(480 - 96 - 8, box.left); assertEquals(8, box.top)
    }
    @Test fun ownBubbleIsPushedRightAsFarAsItsWidestLineAllows() {
        assertEquals(300, ChatLayout.ownIndent(avail = 400, widest = 100f))
        assertEquals(0, ChatLayout.ownIndent(avail = 400, widest = 400f))
        assertEquals(0, ChatLayout.ownIndent(avail = 400, widest = 460f))
    }
    @Test fun ownBubbleTextIsCappedBelowTheFullWidth() {
        assertEquals(336, ChatLayout.ownMost(avail = 400))
    }
    @Test fun eachMuseMessageIsItsOwnTextAndCardsAreLeftOut() {
        val replies = linkedMapOf("a" to "First", "card-1" to "A card", "b" to " ", "browser-2" to "A page", "c" to "Second\n\nwith two paragraphs")
        assertEquals(listOf("First", "Second\n\nwith two paragraphs"), ChatLayout.messages(replies))
        assertEquals(emptyList<String>(), ChatLayout.messages(linkedMapOf("card-1" to "A card")))
    }
    @Test fun theEmptyLineBetweenParagraphsIsFound() {
        assertEquals(listOf(4), ChatLayout.paragraphGaps("One\n\nTwo"))
        assertEquals(listOf(4, 9), ChatLayout.paragraphGaps("One\n\nTwo\n\nThree"))
        assertEquals(emptyList<Int>(), ChatLayout.paragraphGaps("One\nTwo"))
        // Three line breaks in a row are two empty lines; each is narrowed.
        assertEquals(listOf(2, 3), ChatLayout.paragraphGaps("A\n\n\nB"))
    }
}
