package dev.cameronpak.muser1

import org.junit.Assert.*
import org.junit.Test

class ClipTimingTest {
    private val frame = 1000f / 24
    /** Two new pictures, then a repeat: how Muse's clips are stored. */
    private val stored = (0 until 120).filter { it % 3 != 1 }
    private fun changes(timing: ClipTiming): List<Int> {
        var last = -1
        return (0 until timing.durationMs.toInt()).filter { ms -> timing.shot(ms.toFloat()).picture.let { p -> (p != last).also { last = p } } }
    }
    @Test fun unevenPicturesAreSpacedEvenly() {
        val gaps = changes(ClipTiming(stored, 120, frame)).zipWithNext { a, b -> b - a }.drop(2).dropLast(2)
        assertTrue(gaps.size > 60)
        for (gap in gaps) assertEquals(62.5, gap.toDouble(), 1.01)
    }
    @Test fun aLongHoldStaysAHoldAndOnlyItsEndFades() {
        val timing = ClipTiming(listOf(0, 40, 41), 60, frame)
        val early = timing.shot(20 * frame)
        assertEquals(0, early.picture); assertEquals(0f, early.mix, 0f); assertEquals(18 * frame, early.stillMs, .5f)
        assertTrue(timing.shot(39 * frame).mix > .4f)
    }
    @Test fun theEndLeadsIntoTheStart() {
        val end = ClipTiming(stored, 120, frame).shot(120 * frame - 1)
        assertEquals(stored.lastIndex, end.picture); assertEquals(0, end.next); assertTrue(end.mix > .9f)
    }
    @Test fun everyMomentHasAPicture() {
        for (kept in listOf(listOf(0), listOf(0, 1), stored)) { val timing = ClipTiming(kept, 120, frame)
            for (ms in 0..timing.durationMs.toInt()) timing.shot(ms.toFloat()).let { assertTrue(it.picture in kept.indices && it.next in kept.indices && it.mix in 0f..1f) } }
    }
    @Test fun slowMovementAddsUp() {
        val start = IntArray(1000) { 100 }
        assertFalse(AvatarClip.differs(start, IntArray(1000) { if (it < 50) 101 else 100 }))
        assertTrue(AvatarClip.differs(start, IntArray(1000) { if (it < 100) 101 else 100 }))
    }
}
