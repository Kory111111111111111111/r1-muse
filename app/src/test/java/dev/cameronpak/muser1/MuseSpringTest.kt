package dev.cameronpak.muser1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseSpringTest {
    private val all = listOf(
        "fast spatial" to MuseSpring.SPATIAL_FAST,
        "default spatial" to MuseSpring.SPATIAL_DEFAULT,
        "slow spatial" to MuseSpring.SPATIAL_SLOW,
        "fast effects" to MuseSpring.EFFECTS_FAST,
        "default effects" to MuseSpring.EFFECTS_DEFAULT,
        "slow effects" to MuseSpring.EFFECTS_SLOW,
    )

    @Test fun settleTimesMatchPublishedMaterialValues() {
        val published = mapOf(
            "fast spatial" to 420,
            "default spatial" to 475,
            "slow spatial" to 655,
            "fast effects" to 149,
            "default effects" to 230,
            "slow effects" to 326,
        )
        for ((name, spec) in all) {
            val expected = published.getValue(name)
            assertEquals("$name settle time", expected.toFloat(), spec.settleMs().toFloat(), 8f)
        }
    }

    @Test fun everySpringStartsAtRestAndReachesTheTarget() {
        for ((name, spec) in all) {
            assertEquals("$name at 0", 0f, spec.at(0f), .0001f)
            assertEquals("$name at settle", 1f, spec.at(spec.settleSeconds()), .002f)
            assertEquals("$name settles inside its tolerance", 1f, spec.at(spec.settleSeconds() * 2f), .0001f)
        }
    }

    @Test fun effectsSpringsNeverOvershoot() {
        for (spec in listOf(MuseSpring.EFFECTS_FAST, MuseSpring.EFFECTS_DEFAULT, MuseSpring.EFFECTS_SLOW)) {
            var peak = 0f
            for (step in 0..1000) peak = maxOf(peak, spec.at(spec.settleSeconds() * step / 1000f))
            assertTrue("effects peak was $peak", peak <= 1.0001f)
        }
    }

    @Test fun expressiveSpatialSpringsBounceAndFastBouncesMost() {
        fun peak(spec: MuseSpring.Spec): Float {
            var top = 0f
            for (step in 0..1000) top = maxOf(top, spec.at(spec.settleSeconds() * step / 1000f))
            return top
        }
        val fast = peak(MuseSpring.SPATIAL_FAST)
        val normal = peak(MuseSpring.SPATIAL_DEFAULT)
        val slow = peak(MuseSpring.SPATIAL_SLOW)
        assertTrue("fast peak $fast", fast in 1.02f..1.10f)
        assertTrue("default peak $normal", normal in 1.01f..1.06f)
        assertTrue("slow peak $slow", slow in 1.01f..1.06f)
        assertTrue("fast must bounce most", fast > normal)
    }

    @Test fun springsRejectImpossibleValues() {
        assertTrue("zero damping must be rejected", runCatching { MuseSpring.Spec(0f, 100f) }.isFailure)
        assertTrue("overdamping must be rejected", runCatching { MuseSpring.Spec(1.2f, 100f) }.isFailure)
        assertTrue("zero stiffness must be rejected", runCatching { MuseSpring.Spec(.8f, 0f) }.isFailure)
    }
}
