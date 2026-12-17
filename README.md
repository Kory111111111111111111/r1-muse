# Muse on the Rabbit R1

An unofficial Android app that runs Muse on a Rabbit R1. It replaces the home screen with the Muse avatar of the signed-in account and uses the side button for voice.

Not affiliated with Meta or Rabbit.

## Features

| Feature | Description |
|---|---|
| Avatar | The account's own avatar, animations and theme colour, fetched from Muse. Reacts to touch. Tumbles when the device is turned over. |
| Voice | Hold the side button to talk. Replies are spoken in the Muse voice. |
| Conversation | Scrollable speech bubbles with pictures and tappable links. |
| Cards | Hotel results, weather, sports scores and briefings. |
| Gadget apps | Runs small WebAssembly apps that Muse writes for the device. A supported subset, not full compatibility. See [compatibility](docs/gadget-apps-compatibility.md). |
| Task Activity | Shows the site and step Muse is working on during a task. |
| Camera | One tap sends a photo to Muse. |
| Voice Notes | Recordings of up to 60 seconds, sent to Muse. |
| Timers and Alarms | Set by voice through Muse, or on the device. |
| Music | Now-playing pill and controls for any media app on the R1. |
| Other | Bluetooth pairing, app launcher, eight games, theme picker. |
| Sleep | The screen turns off on battery. The connection to Muse stays open. |

## Requirements

- Rabbit R1.
- Mac or Linux computer with a USB data cable.
- `adb` and `fastboot` from [Android platform-tools](https://developer.android.com/tools/releases/platform-tools).
- Muse account with access to SDK tokens at `gadgets.muse.ai`.
- Muse phone app, for pairing.

**Warning:** Installing Android erases the R1 and can leave it unable to boot. See [Risks](docs/install-android.md#risks).

## Installation

### With a Coding Agent

1. Clone this repository.
2. Open it in [Claude Code](https://claude.com/claude-code) or a similar agent.
3. Connect the R1 by USB.
4. Enter: `Set up my Rabbit R1 with this repository.`

The agent follows [AGENTS.md](AGENTS.md). It asks before any step that erases data. Three steps stay manual: accepting the USB debugging prompt on the R1, entering the SDK token, and pairing from the phone.

### Manual

| R1 State | Guide |
|---|---|
| rabbitOS | [Install Android](docs/install-android.md), then [Setup](docs/setup.md) |
| Android | [Setup](docs/setup.md) |

## Features added from upstream

- **Spaces**: small web apps Muse builds open full screen from a card or the tray list.
- **Live calls**: double press the side button in simple mode for a spoken call; video uses Meta's media server.
- **Phone link** (experimental): reach Muse through the Muse phone app over Bluetooth when the R1 has no network. See [Setup](docs/setup.md#phone-link) and [Persistent Public BLE Address](docs/ble-public-address.md).
- **Device commands**: `display.draw_url`, `display.show_animation`, `device.health` and `camera.capture` (the camera opens on screen, never while locked).
- **Settings**: paged settings with search, tray button choice, conversation style (Charm or Sides), avatar shape, sound modes, follow-up window, buzz on hold, ignored-card counter and update check.
- **Install guides**: [CipherOS](docs/install-cipheros.md) and [Unlock on Linux](docs/install-android-linux.md), plus older [LineageOS](docs/install-android.md).
- Full list in [CHANGELOG.md](CHANGELOG.md).

## Status

Tested on one R1 with one Muse account. Report problems as issues. See [Known Limitations](docs/setup.md#known-limitations).

## Credits

| Project | Contribution |
|---|---|
| [muse-r1](https://github.com/cameronapak/muse-r1) by Cameron Pak | The original app: pairing, transport, side button. |
| [MUSE Gadget for Rabbit r1](https://github.com/youlim-bot/MUSE-Gadget-for-Rabbit-r1) by youlim-bot | The version this repository starts from. Android install research, camera, interpreting, library. |

Interpreting, language practice, the library and the desk clock from the youlim-bot version are available under **Settings > Show all features**.

Full list in [CREDITS.md](CREDITS.md). MIT licence.

## Developer Documentation

- [Architecture](docs/architecture.md)
- [Development](docs/development.md)
- [Muse Charm parity](docs/charm-parity.md)
- [Muse gadget app compatibility](docs/gadget-apps-compatibility.md)
- [Privacy and Security](SECURITY.md)
