# Agent Runbook

Runbook for a coding agent asked to set up a Rabbit R1 with this repository.
For code work, read [docs/architecture.md](docs/architecture.md) and [docs/development.md](docs/development.md).

## Rules

- **Ask before anything that erases or cannot be undone:** unlocking the bootloader, flashing, `fastboot -w`,
  uninstalling the app, clearing its data, rebooting, changing the key map, removing a screen lock.
  Say what will be lost and wait for a clear yes each time. A yes for one step is not a yes for the next.
- **Never see the SDK token.** The owner runs `scripts/import-token.sh` in their own terminal. Do not ask
  them to paste the token into the chat, and do not read it back from the device.
- **Never run `am force-stop` on the app.** Android then switches its side-button service off.
- **Update with `adb install -r` only.** Uninstalling or clearing data loses the pairing.
- **One device.** If more than one device is attached, set `ANDROID_SERIAL` and confirm with the owner which is the R1.
- Keep tokens, serial numbers and personal conversations out of files, logs, screenshots, commits and issues.
- Report honestly: say what you ran, what you saw and what you could not check.

## Step 1: Identify the Device State

Run `adb devices` and `fastboot devices`.

| What you see | State | Go to |
|---|---|---|
| `adb devices` lists it as `device`, `adb shell wm size` says 480x640 | Android is installed | Step 3 |
| Listed as `unauthorized` | Android, prompt not accepted | Ask the owner to accept the prompt on the R1 |
| Nothing in adb, R1 shows rabbitOS | Stock | Step 2 |
| Listed by `fastboot devices` | Bootloader | Step 2, part way through; ask the owner how it got there |

On stock rabbitOS the R1 does not offer adb at all. That is normal.

## Step 2: Install Android (Destructive, Owner Approves Each Step)

Follow [docs/install-android.md](docs/install-android.md) exactly. Before you start, tell the owner in plain words:

- Everything on the R1 is erased, and rabbitOS is gone unless they keep their own backup.
- Rabbit publishes no restore image for recent firmware, so the backup of their own unit is the only way back.
- A mistake can leave the device unable to boot.

Do not go on without a clear yes. Take the backup first and check it. Stop at every stop condition in the guide;
do not improvise with other partitions, other slots or older images.

## Step 3: Install and Configure the App

1. `scripts/install.sh` installs the newest release (or a local build) and applies every setting it can.
   Read its closing checks. Its `--disable-rabbit` option turns off leftover rabbitOS apps; ask first.
2. If it says credentials are missing: the owner creates an SDK token at `gadgets.muse.ai/settings/sdk-tokens`
   and runs `scripts/import-token.sh` themselves. Then they pair from the Muse phone app
   ([docs/setup.md](docs/setup.md), step 3).
3. If it says the side-button key map is missing: [docs/setup.md](docs/setup.md), step 4. It needs the owner
   to switch Rooted debugging on and off and it reboots the R1, so ask first.
4. Check it works: the avatar appears within a minute of pairing; holding the side button shows the listening
   mark; a spoken question gets an answer. Ask the owner to try it and tell you what happened.

## Build from Source

Java 17 and Android SDK platform 36:

    ./gradlew :app:assembleDebug :app:testDebugUnitTest
    scripts/install.sh app/build/outputs/apk/debug/app-debug.apk

A debug build is signed with that computer's own key, so it will not install over a release build or the other
way round. Pick one and stay with it.

Before publishing anything, run `python3 scripts/check-public-tree.py`.

## Documents

| Document | Read it for |
|---|---|
| [CONTEXT.md](CONTEXT.md) | The project's own words: Muse, avatar, simple mode, gadget command, card, gadget app. |
| [docs/architecture.md](docs/architecture.md) | Where each part of the app lives and what it may not do. |
| [docs/development.md](docs/development.md) | Build, test, test hooks, verification levels, releases. |
| [docs/setup.md](docs/setup.md) | Install, token, pairing, key map, controls, troubleshooting. |
| [docs/install-android.md](docs/install-android.md) | Replacing rabbitOS with LineageOS. Destructive; owner approves each step. |
| [docs/charm-parity.md](docs/charm-parity.md) | The Charm's features side by side with this app, and what cannot port. |
| [docs/gadget-apps-compatibility.md](docs/gadget-apps-compatibility.md) | What the `app.*` gadget commands do, and what is not verified. |
| [SECURITY.md](SECURITY.md) | What data leaves the device, and the limits of the published build. |
