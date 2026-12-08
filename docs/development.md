# Development

## Build and Test

Java 17, Android SDK platform 36.

    ./gradlew :app:assembleDebug :app:testDebugUnitTest
    scripts/install.sh app/build/outputs/apk/debug/app-debug.apk

Unit tests cover the transport, pairing and the pure logic. There are no instrumentation tests; the earlier
version's emulator fixtures were removed with the interface they tested.

If your checkout sits in a synced folder and the build fails on files named like `Name 2.class`, delete `app/build`.

Before publishing anything, run `python3 scripts/check-public-tree.py`.

## Test Hooks

A debug or shared build accepts hooks that show a state without a live conversation. To block unrelated apps on the
device from firing them, pass the per-install key readable only over `adb shell run-as`:

    KEY=$(adb shell run-as dev.cameronpak.muser1 cat no_backup/test-hook-key)
    adb shell "am start -n dev.cameronpak.muser1/.MainActivity --es r1_hook_key $KEY --es r1_test <name>"

Names: `tumble`, `celebrate`, `wake`, `work` (`--es text` for the task name), `tray`, `options`, `rest`, `lock`,
`pill`, `news`, `say` and `outside` (`--es text '...'`), `pics`, `cards`, `music`, `musiccard`, `bluetooth`, `apps`,
`alarm`, `theme`, `timer` (`--ei n` seconds), `weather` (`--es text 'Light rain'`, `--ei n 1` for night), `score`,
`briefing` (draws the small full-screen card; the Today's Briefing page is fed by the `display.show_briefing`
command, not a hook). `say` sends a real message to Muse.

Log tag: `MuseR1`.

## Verification Levels

Say which of these you mean: compiled, unit-tested, installed, seen on a device, seen with a live Muse answer.
A card drawn from test data is not proof that Muse sends that data.

## Releases

`scripts/build-shared.sh` builds the `shared` variant, signed with the project key. The key file is kept outside
the repository and its password in the maintainer's keychain. The variant stays debuggable because the SDK token
is handed over with `run-as`. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, build, and attach
`app-shared.apk` to a GitHub release. A release build and a debug build cannot replace each other on a device.
