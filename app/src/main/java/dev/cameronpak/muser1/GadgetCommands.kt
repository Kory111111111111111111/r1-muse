package dev.cameronpak.muser1

/**
 * Which handler answers a command Muse invokes.
 *
 * Cards, the status line and the clock are drawn by the activity itself. Everything else is a
 * gadget app or a file command. Both used to go through the app handler, so `display.show_briefing`
 * was answered "unknown command" and Muse reported a failure instead of filling the page.
 */
internal object GadgetCommands {
    private val deviceUi = setOf(
        "display.show_briefing",
        "display.show_weather",
        "display.show_score",
        "display.show_card",
        "display.draw_url",
        "display.show_animation",
        "device.health",
        "camera.capture",
    )

    fun isDeviceUi(command: String): Boolean =
        command == "device.status" || command.startsWith("clock.") || command in deviceUi
}
