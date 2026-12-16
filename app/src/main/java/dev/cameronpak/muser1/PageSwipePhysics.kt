package dev.cameronpak.muser1

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Physics for horizontal paging across Chat (-1), Muse (0), and Today (+1).
 *
 * Pure math so the pager's rubber-banding, release targeting, and velocity-preserving
 * critically damped spring can be pinned with unit tests.
 */
internal object PageSwipePhysics {
    const val MIN_POS = -1f
    const val MAX_POS = 1f

    /** Critically damped spring matching Material / Compose horizontal pager settle feel. */
    const val STIFFNESS = 380f
    const val MAX_INITIAL_VELOCITY = 7.5f // pages/s
    const val FLING_VELOCITY = 0.80f      // pages/s
    const val DISTANCE_THRESHOLD = 0.28f  // fraction of screen width to commit on a slow drag
    const val MIN_FLING_TRAVEL = 0.035f   // avoids accidental flicks on micro-jitter
    const val SETTLE_POS_EPS = 0.0012f    // ~0.6px on 480px display
    const val SETTLE_VEL_EPS = 0.025f     // pages/s

    data class State(val position: Float, val velocity: Float, val settled: Boolean)

    fun slotForPage(page: Int): Int? = when (page) {
        -1 -> -1
        0 -> 0
        4 -> 1
        else -> null
    }

    fun pageForSlot(slot: Int): Int = when (slot.coerceIn(-1, 1)) {
        -1 -> -1
        1 -> 4
        else -> 0
    }

    /** Soft hyperbolic rubber-band past the outer edges (-1 and +1). */
    fun rubberBand(raw: Float): Float {
        if (raw in MIN_POS..MAX_POS) return raw
        val edge = if (raw < MIN_POS) MIN_POS else MAX_POS
        val over = abs(raw - edge)
        val damped = (over * 0.22f) / (1f + over * 1.4f)
        return if (raw < MIN_POS) edge - damped else edge + damped
    }

    /** Decide which slot (-1, 0, or 1) to settle onto at finger release, stepping at most one page. */
    fun resolveTarget(startSlot: Int, position: Float, velocityPagesPerSec: Float): Int {
        val start = startSlot.coerceIn(-1, 1)
        val travel = position - start
        return when {
            velocityPagesPerSec > FLING_VELOCITY && travel > MIN_FLING_TRAVEL ->
                (start + 1).coerceAtMost(1)
            velocityPagesPerSec < -FLING_VELOCITY && travel < -MIN_FLING_TRAVEL ->
                (start - 1).coerceAtLeast(-1)
            travel > DISTANCE_THRESHOLD ->
                (start + 1).coerceAtMost(1)
            travel < -DISTANCE_THRESHOLD ->
                (start - 1).coerceAtLeast(-1)
            else -> start
        }
    }

    /** Target slot when releasing a page that was caught mid-flight. */
    fun resolveCaughtTarget(position: Float, velocityPagesPerSec: Float): Int = when {
        velocityPagesPerSec > FLING_VELOCITY -> ceil(position).toInt().coerceIn(-1, 1)
        velocityPagesPerSec < -FLING_VELOCITY -> floor(position).toInt().coerceIn(-1, 1)
        else -> position.roundToInt().coerceIn(-1, 1)
    }

    /**
     * Exact closed-form critically damped spring from ([start], [initialVelocity]) to [target].
     *
     * Preserves finger velocity at t = 0 while capping inward velocity at w * |x0| so a fast flick
     * near an outer edge glides monotonically to rest without exposing a black edge gap.
     */
    fun sampleSpring(
        elapsedSeconds: Float,
        start: Float,
        target: Float,
        initialVelocity: Float,
    ): State {
        val x0 = start - target
        val w = sqrt(STIFFNESS)
        var v0 = initialVelocity.coerceIn(-MAX_INITIAL_VELOCITY, MAX_INITIAL_VELOCITY)
        // Moving toward target: cap inward speed at critical no-overshoot limit w * |x0|.
        if (x0 < 0f && v0 > 0f) v0 = minOf(v0, w * -x0)
        else if (x0 > 0f && v0 < 0f) v0 = maxOf(v0, -w * x0)

        if (elapsedSeconds <= 0f) {
            val settled = abs(x0) <= SETTLE_POS_EPS && abs(v0) <= SETTLE_VEL_EPS
            return if (settled) State(target, 0f, true) else State(start, v0, false)
        }
        val b = v0 + w * x0
        val decay = exp(-w * elapsedSeconds)
        val x = (x0 + b * elapsedSeconds) * decay
        val v = (v0 - w * b * elapsedSeconds) * decay
        if (abs(x) <= SETTLE_POS_EPS && abs(v) <= SETTLE_VEL_EPS) {
            return State(target, 0f, true)
        }
        return State(target + x, v, false)
    }
}
