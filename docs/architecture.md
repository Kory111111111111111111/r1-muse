# Architecture

One Android app, package `dev.cameronpak.muser1`, plain Kotlin views, no UI framework. Sources are under
`app/src/main/java/dev/cameronpak/muser1/`.

## Transport

| File | Job |
|---|---|
| `pairing/` | Bluetooth pairing with the Muse phone app. |
| `transport/NoiseSession.kt`, `WireCodec.kt` | Encrypted link and message framing. Derived from the Muse gadget SDK; see `transport/PROVENANCE.md`. |
| `transport/MuseConnection.kt` | Connects, registers the device and its commands, sends text, voice and photos, answers commands Muse invokes. Holds the device description Muse reads. |
| `transport/ReplyTracker.kt` | Turns the event stream into replies, follow-up answers, status text, browser activity, pictures and cards. |
| `CredentialStore.kt` | Token and pairing secrets, encrypted with an Android Keystore key. |
| `AvatarSync.kt` | Fetches the account's avatar still, clips and colour; rechecks every few minutes. |

Protocol notes:

- After a holding reply ("give me a second"), the real answer arrives later as a separate assistant message.
- Pictures and browser activity arrive as presentation events, not inside the reply text.
- Hotel lists, links and answer buttons arrive as widgets on the assistant message.
- Weather and scores arrive as plain text. The cards exist because the device registers commands
  (`display.show_weather`, `display.show_score`, `display.show_card`) and asks Muse to call them.
- The registered command set is `display.show_image`, `display.show_weather`, `display.show_score`,
  `display.show_card`, `display.show_briefing`, `clock.set_timer`, `clock.set_alarm`, `device.guide`, and the
  draft `app.*` and `files.*` group. Only implemented commands are registered; see
  [Muse gadget app compatibility](gadget-apps-compatibility.md) for the `app.*` subset.
- Use only routes documented in the public gadget SDK, or addresses Muse itself sends. Do not guess others.

## Interface

| File | Job |
|---|---|
| `MainActivity.kt` | Owns the connection, a turn's life cycle, speech, settings, sleep and wake, test hooks. Large; also holds the older interface. |
| `MuseScreen.kt` | The simple-mode screen: avatar, captions, conversation bubbles, cards in the chat, lock, tumble, music pill, overlays. |
| `SummaryPanel.kt`, `BriefingStore.kt`, `BriefingHeader.kt` | The Today page (swipe left from the avatar) hosts the two local tiles and the briefing Muse fills through `display.show_briefing`. The briefing refreshes on a pull and is kept on disk for the next launch. |
| `WeatherTile.kt`, `WeatherSettingsDialog.kt` | Local Open-Meteo weather and its place and temperature settings. |
| `CalendarTile.kt`, `CalendarToday.kt` | The device date and today's agenda, read from the Android calendar provider with permission. The agenda stays on the device. |
| `AvatarVideo.kt` | Loops the avatar clips. |
| `ControlTray.kt`, `Panels.kt` | The swipe-up tray, settings pages, voice notes. |
| `Polish.kt` | Alarm card, theme picker, weather, score and briefing cards. |
| `Toys.kt` | The eight games. |
| `gadgetapps/` | Runs the WebAssembly apps Muse writes: module validation, a bounded Chicory runtime, a widget host, an app store, staging files and the launcher. See [Muse gadget app compatibility](gadget-apps-compatibility.md). |
| `Music.kt` | Reads what is playing from Android's media sessions; pill and card. |
| `Bluetooth.kt`, `WebActivity.kt`, `CameraActivity.kt` | Bluetooth page, in-app page viewer, camera. |
| `SideButtonService.kt`, `SideButtonGesture.kt` | Accessibility service that reads the side button and wheel. |
| `LocalClock.kt`, `ClockPanel.kt`, `Clock*.kt` | Local alarms and timers, also set by Muse through `clock.*` commands. |

## Constraints

- Never force-stop the app in a script or a test: Android disables the accessibility service.
- The link stays up while the screen is dark (partial wake lock), so Muse can wake the device with a message.
- Everything avatar-specific must be measured from the avatar at run time (its outline, its colour). No
  constants tuned to one character.
- Gadget apps run bounded: a memory limit, an instruction budget per callback, capped storage and file sizes, and
  only the imports the validator allows. Advertise no `app.*` capability the host does not implement.
