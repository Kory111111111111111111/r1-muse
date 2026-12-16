package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSwipePhysicsTest {
    @Test fun rubberBandLeavesInteriorUntouchedAndResistsEdges() {
        assertEquals(-1f, PageSwipePhysics.rubberBand(-1f), .0001f)
        assertEquals(0f, PageSwipePhysics.rubberBand(0f), .0001f)
        assertEquals(0.45f, PageSwipePhysics.rubberBand(0.45f), .0001f)
        assertEquals(1f, PageSwipePhysics.rubberBand(1f), .0001f)

        val rightPull = PageSwipePhysics.rubberBand(1.5f)
        assertTrue("right overscroll should stay soft: $rightPull", rightPull > 1f && rightPull < 1.15f)
        val leftPull = PageSwipePhysics.rubberBand(-1.5f)
        assertTrue("left overscroll should mirror right: $leftPull", leftPull < -1f && leftPull > -1.15f)
        assertEquals(rightPull - 1f, -1f - leftPull, .0001f)
    }

    @Test fun resolveTargetRespectsFlingVelocityAndSlowDragDistance() {
        // Light flick from Muse toward Today commits even after short drag.
        assertEquals(1, PageSwipePhysics.resolveTarget(0, 0.12f, 1.5f))
        // Light flick from Muse toward Chat commits even after short drag.
        assertEquals(-1, PageSwipePhysics.resolveTarget(0, -0.12f, -1.5f))
        // Slow drag past threshold commits; short drag snaps back.
        assertEquals(1, PageSwipePhysics.resolveTarget(0, 0.35f, 0f))
        assertEquals(0, PageSwipePhysics.resolveTarget(0, 0.20f, 0f))
        // Outer edges never step past [-1, 1], and a single swipe advances at most one page.
        assertEquals(1, PageSwipePhysics.resolveTarget(1, 1.08f, 3.0f))
        assertEquals(-1, PageSwipePhysics.resolveTarget(-1, -1.08f, -3.0f))
        assertEquals(0, PageSwipePhysics.resolveTarget(-1, 0.4f, 4.0f))
    }

    @Test fun resolveCaughtTargetUsesVelocityOrNearestPage() {
        assertEquals(1, PageSwipePhysics.resolveCaughtTarget(0.3f, 1.5f))
        assertEquals(0, PageSwipePhysics.resolveCaughtTarget(0.7f, -1.5f))
        assertEquals(1, PageSwipePhysics.resolveCaughtTarget(0.6f, 0f))
        assertEquals(0, PageSwipePhysics.resolveCaughtTarget(0.4f, 0f))
    }

    @Test fun springPreservesPositionVelocityAndNeverOvershootsEdges() {
        val t0 = PageSwipePhysics.sampleSpring(0f, start = 0.25f, target = 1f, initialVelocity = 3.0f)
        assertFalse(t0.settled)
        assertEquals(0.25f, t0.position, .0001f)
        assertEquals(3.0f, t0.velocity, .0001f)

        // Even an extreme flick right next to Today must glide monotonically to 1.0 without exposing a gap.
        var previous = 0.90f
        var settledAt = -1f
        for (ms in 1..600) {
            val s = PageSwipePhysics.sampleSpring(ms / 1000f, start = 0.90f, target = 1f, initialVelocity = 7.5f)
            assertTrue("monotone at ${ms}ms: prev=$previous cur=${s.position}", s.position >= previous - .0001f)
            assertTrue("no overshoot at ${ms}ms: ${s.position}", s.position <= 1.0001f)
            previous = s.position
            if (s.settled && settledAt < 0f) settledAt = ms / 1000f
        }
        assertTrue("should settle promptly, settledAt=$settledAt", settledAt in 0.05f..0.45f)
    }

    @Test fun pageSlotMappingRoundTripsHorizontalPages() {
        assertEquals(-1, PageSwipePhysics.slotForPage(-1))
        assertEquals(0, PageSwipePhysics.slotForPage(0))
        assertEquals(1, PageSwipePhysics.slotForPage(4))
        assertEquals(null, PageSwipePhysics.slotForPage(2))
        assertEquals(-1, PageSwipePhysics.pageForSlot(-1))
        assertEquals(0, PageSwipePhysics.pageForSlot(0))
        assertEquals(4, PageSwipePhysics.pageForSlot(1))
    }
}
