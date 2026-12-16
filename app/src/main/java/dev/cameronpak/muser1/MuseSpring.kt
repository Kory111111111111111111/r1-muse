package dev.cameronpak.muser1

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Springs instead of fixed durations and easing curves.
 *
 * The specs are the Material 3 Expressive tokens from Compose 1.5 (damping ratio and stiffness,
 * mass 1). Spatial springs pass their target and settle back. Effects springs are critically
 * damped, so colour and alpha use those and never overshoot.
 *
 * settleSeconds matches the estimate Compose uses for a spring's duration. The unit tests pin the
 * published settle times (420, 475, 655, 149, 230 and 326 ms), so the curves cannot drift unseen.
 */
internal object MuseSpring {
    data class Spec(val damping: Float, val stiffness: Float) {
        init {
            require(damping > 0f && damping <= 1f) { "damping must be in (0, 1]: above 1 is overdamped" }
            require(stiffness > 0f) { "stiffness must be positive" }
        }

        /** Progress after [seconds]. Goes above 1 while a spatial spring overshoots. */
        fun at(seconds: Float): Float {
            if (seconds <= 0f) return 0f
            val w = sqrt(stiffness)
            val decay = damping * w
            if (damping < 1f) {
                val damped = w * sqrt(1f - damping * damping)
                return 1f - exp(-decay * seconds) *
                    (cos(damped * seconds) + decay / damped * sin(damped * seconds))
            }
            // Critical damping. The effects springs use exactly 1.0.
            return 1f - (1f + decay * seconds) * exp(-decay * seconds)
        }

        /** How long the curve takes to settle within [tolerance], the way Compose sizes a spring. */
        fun settleSeconds(tolerance: Float = .001f): Float {
            require(tolerance > 0f && tolerance < 1f) { "tolerance must be between 0 and 1" }
            val w = sqrt(stiffness)
            val decay = damping * w
            if (damping < 1f) {
                val damped = w * sqrt(1f - damping * damping)
                val envelope = sqrt(1f + (decay / damped).pow(2))
                return ln(envelope / tolerance) / decay
            }
            var low = 0f
            var high = 1f
            while ((1f + decay * high) * exp(-decay * high) > tolerance && high < 30f) high *= 2f
            repeat(40) {
                val mid = (low + high) / 2f
                if ((1f + decay * mid) * exp(-decay * mid) > tolerance) low = mid else high = mid
            }
            return high
        }

        fun settleMs(): Int = (settleSeconds() * 1000f).roundToInt()
    }

    /** Small moves: an icon, a pressed button, a chip. */
    val SPATIAL_FAST = Spec(.6f, 800f)

    /** Most position, size, corner and shape changes. */
    val SPATIAL_DEFAULT = Spec(.8f, 380f)

    /** Full-screen or large containers. */
    val SPATIAL_SLOW = Spec(.8f, 200f)

    /** Small colour and alpha changes, no overshoot. */
    val EFFECTS_FAST = Spec(1f, 3800f)

    /** Most colour and alpha changes, no overshoot. */
    val EFFECTS_DEFAULT = Spec(1f, 1600f)

    /** Large fades and scrims, no overshoot. */
    val EFFECTS_SLOW = Spec(1f, 800f)
}
