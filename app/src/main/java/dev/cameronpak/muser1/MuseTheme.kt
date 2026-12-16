package dev.cameronpak.muser1

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.Interpolator

/**
 * One theme for every page: colour, ink, type, motion and haptics. Pages ask here instead of
 * carrying their own palette, so the Muse's colour reaches all of them.
 */
internal object MuseTheme {
    /** The canvas behind every page. */
    val background: Int = Color.BLACK

    /** Default text. A warm off-white. */
    val ink: Int = Color.rgb(242, 233, 221)

    /** Muted text, small labels and quiet icons. */
    val inkMuted: Int = Color.rgb(162, 154, 142)

    /** Raised surfaces: settings rows, chips, pills. */
    val panel: Int = Color.rgb(23, 24, 23)
    /** One step up from [panel]. Unselected control wells and quiet chips. */
    val panelHigh: Int = Color.rgb(34, 35, 34)
    /** The highest tonal step. Status badges and small tracks. */
    val panelHighest: Int = Color.rgb(42, 43, 42)
    val panelStroke: Int = Color.rgb(55, 56, 54)

    /** The Muse's colour. The owner's choice if set, else the avatar's own. */
    fun accent(context: Context): Int = AvatarSync.themeColor(context)

    /** That colour at full strength. Buttons, badges, the listening mark. */
    fun accentBright(context: Context): Int = vivid(accent(context))

    fun vivid(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceIn(.68f, .85f)
        hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }

    /** Black or white, whichever reads on [color]. Accents stay bright, so usually black. */
    fun onAccent(color: Int): Int = if (relativeLuminance(color) > .18f) Color.BLACK else Color.WHITE

    /** A version of [accent] with its own saturation and brightness. */
    fun tone(accent: Int, saturation: Float, value: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        return Color.HSVToColor(floatArrayOf(hsv[0], saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f)))
    }

    /** A soft tint of [accent], for glows and pale surfaces. */
    fun pale(accent: Int, amount: Float = .38f): Int = mix(accent, Color.WHITE, amount)

    fun mix(from: Int, to: Int, amount: Float): Int {
        val f = amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * f).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * f).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f).toInt(),
        )
    }

    fun alpha(color: Int, alpha: Int): Int = Color.argb(
        alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color)
    )

    /** The two bubble inks, tinted from the Muse's colour. */
    data class Bubbles(val ownFill: Int, val ownInk: Int, val museFill: Int, val museInk: Int)

    fun bubbles(accent: Int): Bubbles {
        val base = vivid(accent)
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)
        val tinted = hsv[1] > .12f
        val mineInk = Color.HSVToColor(floatArrayOf(hsv[0], (hsv[1] + .1f).coerceAtMost(1f), .26f))
        return Bubbles(
            ownFill = if (tinted) Color.HSVToColor(floatArrayOf(hsv[0], .78f, .96f)) else base,
            ownInk = if (tinted) Color.HSVToColor(floatArrayOf(hsv[0], .12f, 1f)) else mineInk,
            museFill = if (tinted) Color.HSVToColor(floatArrayOf(hsv[0], .2f, 1f)) else Color.rgb(238, 238, 246),
            museInk = if (tinted) Color.HSVToColor(floatArrayOf(hsv[0], .7f, .36f)) else Color.rgb(74, 76, 90),
        )
    }

    /** The small capital label's ink and fill, as on the Charm. */
    fun labelInk(accent: Int): Int = Color.rgb(
        ((Color.red(accent) + 255) / 2 + 20).coerceAtMost(255),
        ((Color.green(accent) + 255) / 2 + 20).coerceAtMost(255),
        ((Color.blue(accent) + 255) / 2 + 20).coerceAtMost(255),
    )

    fun labelFill(accent: Int): Int = Color.rgb(
        Color.red(accent) * 6 / 10,
        Color.green(accent) * 6 / 10,
        Color.blue(accent) * 6 / 10,
    )

    /**
     * Shape tokens in dp. The widgets draw their own chrome, so the radii live here, not in a style.
     */
    object Shape {
        const val SMALL = 8
        const val MEDIUM = 12
        const val LARGE = 16
        const val LARGE_INCREASED = 20
        const val EXTRA_LARGE = 28
        /** Square button: 16dp corners at rest, 12dp pressed. */
        const val SQUARE_BUTTON = 16
        const val SQUARE_BUTTON_PRESSED = 12
        /** Larger than any button, so the corners stay round in a GradientDrawable. */
        const val FULL = 1000
    }

    /**
     * Type roles in sp. Emphasized styles use the same size in a heavier weight. Line heights are
     * multipliers because the pages draw with TextView or Paint, not a text style.
     */
    object Type {
        const val LABEL_SMALL = 11f
        const val LABEL_MEDIUM = 12f
        const val LABEL_LARGE = 14f
        const val BODY_MEDIUM = 14f
        const val BODY_LARGE = 16f
        const val TITLE_MEDIUM = 16f
        const val TITLE_LARGE = 22f
        const val LINE_TITLE = 1.27f
        const val LINE_BODY = 1.43f
    }

    /** State-layer opacities. One overlay token instead of a private grey per control. */
    object State {
        const val PRESSED = .10f
    }

    val mono: Typeface = Typeface.MONOSPACE
    val sans: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val sansLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)

    /** A spring as a View interpolator. Use spec.settleMs() as the duration; the curve is scaled to it. */
    fun spring(spec: MuseSpring.Spec): Interpolator {
        val settle = spec.settleSeconds()
        return Interpolator { input -> if (input >= 1f) 1f else spec.at(input * settle) }
    }

    /** Fixed durations for the page transitions that have not moved to springs yet. */
    object Motion {
        const val QUICK = 160
        const val BASE = 240
        const val SLOW = 320
        const val EXIT = 220
    }

    enum class Haptic { TAP, SELECT, CONFIRM, WARN }

    fun haptic(view: View, kind: Haptic) {
        view.performHapticFeedback(when (kind) {
            Haptic.TAP -> HapticFeedbackConstants.KEYBOARD_TAP
            Haptic.SELECT -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.CONFIRM -> HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.WARN -> HapticFeedbackConstants.LONG_PRESS
        })
    }

    private fun relativeLuminance(color: Int): Float {
        fun channel(value: Int): Float {
            val v = value / 255f
            return if (v <= .03928f) v / 12.92f
            else Math.pow(((v + .055) / 1.055).toDouble(), 2.4).toFloat()
        }
        return .2126f * channel(Color.red(color)) + .7152f * channel(Color.green(color)) + .0722f * channel(Color.blue(color))
    }
}
