package dev.cameronpak.muser1

/**
 * The call screen: Muse's picture over the whole screen, the hang-up button and a timer floating at the bottom.
 * Sizes in pixels; no Android here, so it can be tested.
 */
internal object CallLayout {
    class Picture(val width: Int, val height: Int, val left: Int, val top: Int)

    // Where the avatar sits in Muse's 448 by 768 picture, measured on a call: from its ears to its feet.
    private const val HEAD = .085f
    private const val FEET = .865f

    /**
     * Muse's picture comes on white with the avatar in the middle. It is sized so the whole avatar, ears to feet,
     * fills the screen's height with a thin margin, and centred. Where it is narrower than the screen the screen's
     * own white carries on at the sides.
     */
    fun picture(screenWidth: Int, screenHeight: Int): Picture {
        val margin = screenHeight * .0125f
        val tall = (screenHeight - 2 * margin) / (FEET - HEAD)
        val width = minOf(screenWidth, (tall * 448 / 768).toInt()); val height = width * 768 / 448
        return Picture(width, height, (screenWidth - width) / 2, (margin - HEAD * height).toInt())
    }

    /** How long the call has lasted, as 0:42 or 1:02:03. */
    fun timer(elapsedMs: Long): String {
        val seconds = (elapsedMs / 1000).coerceAtLeast(0)
        val tail = "%d:%02d".format(seconds / 60 % 60, seconds % 60)
        return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else tail
    }
}
