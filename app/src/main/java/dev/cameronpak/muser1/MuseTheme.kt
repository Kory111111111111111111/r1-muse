package dev.cameronpak.muser1

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * The gadget's one surface language. Every page asks the theme for its colour, ink, type,
 * motion and haptics instead of carrying a private palette, so the Muse's colour reaches
 * every screen and the pages read as one device.
 */
internal object MuseTheme {
    /** The canvas behind every page. */
    val background: Int = Color.BLACK

    /** Primary copy: the gadget's warm off-white. */
    val ink: Int = Color.rgb(242, 233, 221)

    /** Secondary copy, small labels and quiet icons. */
    val inkMuted: Int = Color.rgb(162, 154, 142)

    /** Raised surfaces: settings rows, chips and pills. */
    val panel: Int = Color.rgb(23, 24, 23)
    val panelStroke: Int = Color.rgb(55, 56, 54)

    /** The Muse's colour: the owner's choice, else the avatar's own. */
    fun accent(context: Context): Int = AvatarSync.themeColor(context)

    /** That colour at full strength: buttons, badges and the listening mark. */
    fun accentBright(context: Context): Int = vivid(accent(context))

    fun vivid(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceIn(.68f, .85f)
        hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }

    /** Black or white, whichever reads on [color]; the accents are kept bright, so it is usually black. */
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

    /** The two bubble inks the conversation tints from the Muse's colour. */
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

    /** The small capital label's tinted ink and fill, as on the Charm. */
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

    val mono: Typeface = Typeface.MONOSPACE
    val sans: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val sansLight: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)

    /** Durations shared by every page: quick taps, page settles, layout moves. */
    object Motion {
        const val QUICK = 160
        const val BASE = 240
        const val SLOW = 320
        const val ENTER = 420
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
