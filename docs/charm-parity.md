# Muse Charm parity

What the Meta Muse Charm does, what this app does, and what cannot cross over.
Checked on 2026-12-11 against Meta's pages and owner reports. The Charm shipped on
2026-12-03, so its firmware moves; re-check before treating this page as final.

Sources:

- [Muse Charm product page](https://www.meta.com/muse-charm/)
- [Launch post, 2026-12-03](https://about.fb.com/news/2026/12/meet-muse-charm-the-on-the-go-device-made-just-for-your-muse/)
- [Unboxing, controls and hardware](https://www.meta.com/help/muse-charm/1841581116861280/)
- [Tasks, notifications, history and Spaces](https://www.meta.com/help/muse-charm/1166962762530025/)
- [Notes](https://www.meta.com/help/muse-charm/1170061678695896/)
- [Privacy cues and Notes in shared spaces](https://www.meta.com/help/muse-charm/1852049812809117/)
- [Settings and updates](https://www.meta.com/help/muse-charm/1344417131037633/)
- [Accessibility](https://www.meta.com/help/muse-charm/1756094486136581/)
- Owner reports: [setup](https://allaboutmuse.com/glasses-and-charm/muse-charm-unboxing-setup/),
  [first 24 hours](https://allaboutmuse.com/glasses-and-charm/muse-charm-first-24-hours/),
  [Impress Watch review](https://watch.impress.co.jp/docs/review/review/2162522.html)
- Gadget contract: [muse-gadget-sdk protocols](https://github.com/facebookincubator/muse-gadget-sdk/blob/main/protocols/README.md),
  [DEVICE.md](https://github.com/facebookincubator/muse-gadget-sdk/blob/main/protocols/DEVICE.md)

## Why "every feature" is not reachable

Three walls, in order of how hard they are:

1. **Hardware.** The Charm has a fingerprint reader, a 5MP front camera and a 9MP rear
   camera, a 2-inch OLED, 5G by Verizon, and a spring clip. The R1 has one rear camera,
   Wi-Fi, a 480x640 screen and a wheel. No port brings those parts over.
2. **Muse's services.** Tasks, approvals, suggestions, Spaces, Notes transcription and
   the avatar's outfits are produced by Muse's backend, not by the device. A gadget gets
   what Muse sends: reply text, presentation events, widgets and the answers to its own
   commands. The SDK states that the gadget protocol has no approval round-trip at the
   command boundary (`linux/examples/command_guard/README.md`), so an approval card can
   only arrive as an `option` widget.
3. **This app is not the OS.** The Charm's Settings, lock screen and updates belong to
   its firmware. This app runs on LineageOS and can only open Android's own pages or
   draw inside its window.

So the target is the Charm's *interface behavior* where the gadget protocol and the R1
allow it. It is not a byte-for-byte copy, and no amount of porting makes it one.

## Parity table

| Charm behavior | This app | State |
|---|---|---|
| Avatar home screen, tap reactions | `MuseScreen`, avatar clips from the account | Present |
| Outfits and animations that change with context | Avatar clips only; Muse does not send outfit clips to gadgets | Outside the protocol |
| Tumble when turned over | `MuseScreen.orient`, accelerometer | Present |
| Celebration on plugging in a charger | `celebrate()` on `ACTION_POWER_CONNECTED` | Present |
| Fidget spinner, pinball, puzzle and other games | Eight games in `Toys.kt` | Present |
| Round button: talk, back, lock | Side button: hold to talk, tap to lock, back in other apps | Present |
| Volume keys | Side button and wheel | Present |
| Fingerprint unlock and passcode | None; no fingerprint sensor | Not portable |
| Front and rear cameras | One rear camera | Partial |
| Camera-in-use and microphone indicators | Listening mark and status line; the camera page shows its own preview | Present |
| Lock screen with padlock | Tap to lock, padlock, then screen off | Present |
| Notes: start by voice or menu, chime, elapsed time, pause and resume, send or discard | Voice notes up to 60 s, queued and sent to Muse | Partial; Muse takes one minute per voice turn, so a 3-hour session has no route |
| Notes pauses when face down or locked | Shake and orientation sensors exist, but no note session to pause | Not applicable |
| Task cards: swipe up for a stack of what Muse is working on | Tray has camera, notes, chat, games, settings. Task text arrives through `display.show_card` and `display.show_briefing` | Partial; no task-list command in the protocol |
| Task activity while Muse works | `setWorking`, activity note, "Waiting for page" | Present |
| Approvals: Allow, Always allow, Don't send | `option` widgets, tapped or answered by voice | Present as far as the protocol allows |
| Notifications, suggestions and chimes | Proactive outside messages, cards, quiet mode | Partial; the Muse backend decides what is sent |
| History: swipe down from the top | Swipe down on the home screen opens the conversation | Ported here |
| Spaces dashboard | Today's Briefing page is the nearest shape | Outside the protocol |
| Settings: Device, Appearance, Sound, Security, Accessibility, About | Device, Appearance, Accessibility, Side button, Agent, System | Ported here where Android owns the page |
| Accessibility: text size, color correction, screen reader, mono audio | Text size in-app; the other three open Android's pages | Ported here |
| Silent mode and Do Not Disturb | Quiet mode for voice; Do Not Disturb opens Android's sound page | Ported here |
| Wi-Fi, cellular, Bluetooth, airplane mode | Wi-Fi and airplane through Android; Bluetooth page in-app; no cellular on the R1 | Partial |
| Pair glasses, earbuds or speakers | Bluetooth page | Present |
| Power off and restart from the device | Side button and volume open Android's power menu | Present |
| Software updates | `scripts/install.sh`; no in-app updater | Different by design |
| Controls walkthrough after setup | Three-step tour once, after pairing | Ported here |
| Charging, low-battery and cool-down notices | Battery status, low-battery pill, charging state | Present |
| 5G service, eSIM, Verizon activation | None; the R1 has no cellular radio | Not portable |

## What changed in this port

- **Swipe down** on the home screen now opens the conversation, as the Charm's history
  swipe does. A swipe down still closes the tray when the tray is open.
- **Controls walkthrough**: three short steps after the first successful connection, shown
  once per install (`gadget_ui/walkthrough_done`). Skip or step through.
- **Settings**: a new Accessibility group (text size, color correction, screen reader,
  mono audio), Do Not Disturb under Device, and About with the app and Android version.
  Android owns the pages this app does not draw itself.

## Verification

Compiled and unit-tested with `./gradlew :app:assembleDebug :app:testDebugUnitTest`.
The walkthrough, the new gesture and the new settings rows were not seen on a physical
R1. Check them on the device: swipe down from the avatar, open Settings and scroll to
Accessibility, and reinstall to see the tour once.
