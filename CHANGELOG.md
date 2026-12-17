# Release Log

## 1.7 (2026-12-14)

### Settings

- Settings are five pages (Voice and sound, Display, Muse, Device, About) with a search field. A value that is on or off is a switch. A setting with a few named values opens a list of them. Contributed by [Aleloca](https://github.com/Aleloca).
- New setting, **Settings > Display > Tray buttons**: which buttons the tray shows, and their order. Contributed by [Aleloca](https://github.com/Aleloca).
- Italian for the Rotation and Without Muse's voice settings. Contributed by [Aleloca](https://github.com/Aleloca).

### Conversation

- New setting, **Settings > Display > Conversation**. **Charm** (default) keeps centred bubbles with the avatar small at the bottom centre. **Sides** puts the owner's bubbles on the right and Muse's on the left, with the avatar small in the top right corner. The Sides layout was contributed by [Aleloca](https://github.com/Aleloca).
- A reply to a message typed on the phone or the web is no longer spoken as if it answered the R1. Contributed by [stu-kawasaki](https://github.com/stu-kawasaki).
- New setting, **Settings > Device > Follow-up window**: 15 minutes (default) or 2. Contributed by [stu-kawasaki](https://github.com/stu-kawasaki).
- Cards the app cannot show are counted by kind under **Settings > Muse > Ignored from Muse**. Contributed by [Aleloca](https://github.com/Aleloca).

### Live Calls

- The avatar fills the screen during a call. One chip holds the timer and the hang-up button. Contributed by [Aleloca](https://github.com/Aleloca).
- What the owner says on a call appears in the conversation, with Muse's answers under it. Contributed by [Aleloca](https://github.com/Aleloca).
- The screen stays on during a call. Contributed by [stu-kawasaki](https://github.com/stu-kawasaki).

### Side Button

- New setting, **Settings > Device > Buzz on hold**: a short buzz when a hold starts recording. Off by default. Contributed by [stu-kawasaki](https://github.com/stu-kawasaki).

## 1.6.1 (2026-12-14)

### Browser Installer

- [r1-muse.pages.dev](https://r1-muse.pages.dev/) installs CipherOS 6 and the app on an R1 from the Chrome browser over USB. Its source is in `installer/`.
- The page finds an R1 in fastboot or running Android. It installs to the slot the R1 is on.
- After the system, the page installs the app, applies its settings, joins Wi-Fi and sends the SDK token to the R1. The archive and the token are not uploaded.
- An R1 with a locked bootloader is not changed. The page links rabbit's unlock procedure.

### CipherOS 6

- The default system is CipherOS 6 (Android 15): [Install CipherOS](docs/install-cipheros.md). The bootloader unlock is rabbit's official procedure.
- The side-button key map is written with the system. No root access is needed.
- [Install LineageOS](docs/install-android.md) stays as the older route.

### App

- When a new SDK token arrives, the R1 opens pairing by itself, also after the gadget was removed on the phone, and also when the screen was locked or dark at that moment.
- Locked view: the avatar sits on the bottom edge instead of being cut off.
- `scripts/install.sh` sets the display density to 200 and turns the swipe lock screen off.

## 1.6 (2026-12-12)

- Sound modes: **All**, **Own only** and **Silent**. Contributed by [stu-kawasaki](https://github.com/stu-kawasaki).
- Settings for the upside-down tumble and for messages Muse sends without a voice. Sleep keeps the link to Muse. Contributed by [Aleloca](https://github.com/Aleloca).
- Italian as a display and spoken language. Avatar clips play from memory. [Linux guide](docs/install-android-linux.md). Contributed by [dotwizzy](https://github.com/dotwizzy).
- Muse's filler activity labels are no longer shown.

## 1.5 (2026-12-10)

### Spaces

A Space is a small app that Muse builds on request: a game, a toy, a quiz.

- When Muse finishes building a Space, the conversation shows its card: preview picture, name and an **Open** link.
- **Open** runs the Space full screen on the R1, with touch and sound. The round button closes it.
- New tray button, **Spaces**: the list of Spaces the R1 knows. Tap a row to open it. Hold a row, then tap it, to remove it from the list.
- The list fills from new Space cards and from the recent conversation, so a Space built in the Muse app or on the web appears too.
- The R1 keeps a copy of each Space it has opened. A kept Space opens without a connection to Muse.
- Each Space has its own storage on the R1 for what it saves, such as a best score.
- A Space runs from the R1's copy of its files, outside the Muse app. Parts of a Space that call Muse's servers do not work.
- Removing a Space from the list does not delete it from Muse.

## 1.3.5 (2026-12-10)

### Phone Link (Experimental)

- iPhone support, contributed by [northstar-labs-ui](https://github.com/northstar-labs-ui). The R1 needs a fixed Bluetooth address: see [Persistent Public BLE Address](docs/ble-public-address.md). On such an R1 the phone link skips the Bluetooth pairing, which an iPhone cannot keep.
- The guide comes with a script that patches the R1's system image and a Magisk module. Either one sets the fixed address.
- New setting, **Settings > Agent > Android RPA bonding**. On by default. It is the Bluetooth pairing an Android phone needs on an R1 whose address changes. On an R1 with a fixed address it is not used.
- An Android phone on an unchanged R1 sets up and reconnects as in 1.3.

| Platform | Status |
|---|---|
| Muse app on Android | Experimental. Tested on one device, a Samsung Galaxy Z Fold 8. |
| Muse app on iOS | Experimental. Tested on an iPhone 16 Pro, with a fixed Bluetooth address on the R1. |
| Muse app on iPadOS | Setup does not complete yet: it stops at the confirmation on the R1. |

## 1.3 (2026-12-09)

### Phone Link (Experimental)

- The R1 can reach Muse through the Muse phone app over Bluetooth when it has no Wi-Fi or mobile data. The phone carries the R1's whole Muse session: side-button turns, typed messages, reply text, pictures, cards and photo questions work as they do on Wi-Fi.
- A side-button turn sends compressed speech to the phone, and the reply is spoken on the R1.
- Off by default. Turn it on at **Settings > Agent > Phone link**, then add the R1 as a gadget in the Muse phone app and confirm on the R1.
- Wi-Fi comes first. The phone link is used only while the R1's own connection to Muse is down.
- One setup serves both links: the R1 keeps its own connection to Muse and the phone holds the Bluetooth link.
- Live calls need the R1's own connection. With only the phone link up, a double press says so.
- The link mark in the controls shows Wi-Fi, a phone, or no link.

| Platform | Status |
|---|---|
| Muse app on Android | Experimental. Tested on one device, a Samsung Galaxy Z Fold 8 with Muse 19.0.0. |
| Muse app on iOS and iPadOS | Being worked on. Setup does not complete yet: it stops after the confirmation on the R1. Tested on an iPad with Muse 19.1.0. |

### Fixes

- The app no longer stops responding when the avatar changes clips while the video decoder is slow. Old clips are released in the background.
- The app no longer stops responding while a long reply streams in to a conversation with many pictures. Reply pieces are gathered into one redraw.
- No "Working" label. Plain work is shown by the avatar's working animation. A named task still shows its pill.
- An avatar that has no call clips now gets its animations. Before, the sync stopped after the picture and **Refresh avatar** read "Picture only".

### Settings

| Setting | Use |
|---|---|
| **Appearance > Avatar size** | How much of the avatar shows: from filling the screen's height, where a wide avatar loses its sides, down to the whole avatar. |

### Changes Since the First 1.3 Build

1.3 was republished several times on 2026-12-09. Install it again if an earlier 1.3 build is on the device and **Phone link** is on.

- Turns no longer fail with "The phone could not reach Muse" while the phone shows the R1 as connected. The R1 and the phone each hold a copy of the same token pair, and when one of them renewed it the other was left with a dead copy. The phone can now hand a renewed pair back to the R1, and when the R1 renews the pair it ends the Bluetooth link for a moment so the phone takes the new one.
- The phone link carried voice only. It now carries the whole session.

- The first build advertised once a second, and a phone could take minutes to find the R1 again. This build advertises ten times a second.

The hand-back of a renewed token pair was not observed directly: turns failed before the change and completed after it.

Not tested: the phone link on any phone other than the one above, or on a second R1. The avatar does not refresh over the phone link, and live calls do not run over it.

## 1.2.1 (2026-12-07)

- After an avatar change, the old avatar's clips no longer play beside the new picture. The app deletes them when the avatar changes and fetches the new ones again 10 minutes, one hour and six hours later.

Not tested: the avatar change fix has not run against a real avatar change.

## 1.2 (2026-12-07)

### Live Call (Experimental)

- A spoken conversation with Muse. Double press the side button to start. Press once, or tap **End**, to stop.
- Muse's live picture of the avatar is shown, and its mouth moves as it speaks.
- On a network that blocks the picture, the call continues as voice only.
- The avatar swells with Muse's voice, and the listening bars follow the microphone.

### New Things Muse Can Do on the R1

| Request | What happens |
|---|---|
| "Take a photo and tell me what you see" | Muse takes one photo. The camera opens on screen while it does. Refused while the device is locked. |
| "How much battery do you have?" | Muse reads the battery level and charging state. |
| "Show me a picture of ..." | Muse can show a picture from the web as well as one it made. |
| "Clear the screen" | Muse takes its picture away and the avatar returns. |

### Settings

| Setting | Use |
|---|---|
| **Agent > Live call** | Starts or ends a call. |
| **Agent > Ignored from Muse** | Lists what Muse sent that the app does not handle yet. |
| **More > Version** | Shows the version and whether a newer one is out. |

### Other Changes

- The app checks for a newer release once a day and says so. It does not install anything.
- The app connects only to the two servers the Muse gadget SDK lists.
- When the device is removed in the Muse app, the app deletes the pairing, history, avatar, pictures and unsent notes.
- A single press of the side button now waits 0.4 seconds before it turns the screen off, to tell it from a double press.
- Hotel pictures and web pictures are refused from addresses on the device or the home network.

### Not Tested

The four new requests in the table above have run on no device. The voice-only fallback has not run. Live calls
were tested on one R1 with one avatar. See [Known Limitations](docs/setup.md#known-limitations).

## 1.1 (2026-12-07)

- An avatar that Muse provides only with a light animation backdrop is shown in a cutout on black. It showed as a pale box in 1.0.
- **Settings > Appearance > Avatar shape** sets the cutout shape and how much of the backdrop is cut.
- `scripts/install.sh` installs the newest release first, so running it again is an update. It no longer needs a GitHub login.

## 1.0 (2026-12-05)

First public version.
