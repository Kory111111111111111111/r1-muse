# Setup

Installs and configures the app on an R1 that runs Android. For an R1 on rabbitOS, see [Install Android](install-android.md) first.

## 1. Install the App

Connect the R1 by USB with USB debugging authorised, then run:

```sh
scripts/install.sh
```

| Action | Detail |
|---|---|
| Installs | The latest release APK, or a local build if one exists. |
| Grants | Microphone, camera, location, notifications, Bluetooth and exact alarms. |
| Enables | Side-button service, now-playing access, background connection. |
| Sets | The app as the home screen. |
| Does not | Uninstall, clear data, reboot, or change the lock screen. |

Run it again to update.

If the script reports leftover rabbitOS apps, it lists them and stops there. Add `--disable-rabbit` to turn them off:

```sh
scripts/install.sh --disable-rabbit
```

They can take the home screen back from this app. The change is reversible with `adb shell pm enable <package>`.
Ask the owner before you turn them off.

## 2. Import the SDK Token

1. Create a token at [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens). The [SDK terms](https://gadgets.muse.ai/sdk-terms) apply.
2. In a terminal, run:

```sh
scripts/import-token.sh
```

3. Type the token at the prompt. Input is hidden.

The app stores the token encrypted with an Android Keystore key and deletes the transfer file. Do not paste the token into a chat, an issue or a file.

## 3. Pair

1. On the R1, swipe up from the bottom edge and open **Settings**.
2. Select **Pair with Muse** and allow Bluetooth.
3. In the Muse phone app, open **Settings > Devices** and turn on **Developer mode**.
4. Add the gadget with the name shown on the R1. The pairing window is two minutes.

After pairing, the R1 connects over its own Wi-Fi or LTE. The avatar appears within about a minute.

## 4. Install the Side-Button Key Map

Android treats the side button as a power key by default. Hold-to-talk requires a key map. The installation needs temporary root access and one reboot.

1. On the R1, open **Settings > System > Developer options** and turn on **Rooted debugging**.
2. Run:

```sh
adb root && adb wait-for-device
adb shell 'mkdir -p /data/system/devices/keylayout; chown system:system /data/system/devices /data/system/devices/keylayout; chmod 755 /data/system/devices /data/system/devices/keylayout'
adb push hardware/mtk-kpd.kl /data/system/devices/keylayout/mtk-kpd.kl
adb shell 'chown system:system /data/system/devices/keylayout/mtk-kpd.kl; chmod 644 /data/system/devices/keylayout/mtk-kpd.kl; restorecon -RF /data/system/devices'
adb reboot && adb wait-for-device
adb shell dumpsys input | grep mtk-kpd.kl
```

3. Turn **Rooted debugging** off.

To remove the key map: turn on **Rooted debugging**, run `adb root`, delete `/data/system/devices/keylayout/mtk-kpd.kl`, and reboot.

## Controls

| Input | Result |
|---|---|
| Hold side button, speak, release | Sends the recording to Muse. |
| Tap side button | Turns the screen off and locks, after a wait of 0.4 seconds. Tap again to wake. In another app: back. |
| Double press side button | Starts a live call with Muse in simple mode (default; change under **Settings > Device > Side button**). |
| Tap side button during a call | Ends the call. |
| Hold side button and turn the wheel | Volume. |
| Tap or stroke the avatar | The avatar reacts. |
| Swipe up from the bottom edge | Opens the tray: camera, voice notes, conversation, Spaces, games, settings. **Settings > Display > Tray buttons** chooses which show and in what order. |
| Swipe left from the avatar | Opens the Today page: local weather and calendar cards, then the briefing Muse wrote. |
| Tap the calendar card | Opens today's agenda. Choose **Allow calendar access** the first time. |
| Share text from another app | Opens Muse with the text in the composer, ready to send. |
| Turn the R1 upside down | The avatar tumbles and the screen rotates. |

## Spaces

A Space is a small app that Muse builds on request. Ask by voice, for example "Build me a space: a dice roller with sound."

| Action | Result |
|---|---|
| Muse finishes a Space | Its card appears in the conversation: preview picture, name and **Open**. |
| Tap **Open** | The Space runs full screen. The round button closes it. |
| Tap **Spaces** in the tray | Lists the Spaces the R1 knows: those built while it was connected and those in the recent conversation. |
| Hold a row in the list, then tap it | Removes the Space from the list and deletes the R1's copy. The Space stays in Muse. |

The R1 keeps a copy of each Space it has opened, so a kept Space opens without a connection to Muse.

## Phone Link

The phone link lets the R1 reach Muse through the Muse phone app over Bluetooth when the R1 has no Wi-Fi or mobile data. It is experimental and off by default. Open **Settings > Muse > Phone link** to set it up. Setting it up replaces the R1's pairing: the R1 gets a new token and keeps its own connection to Muse.

- Android and iPhone are supported with the Muse phone app. iPhone needs a fixed Bluetooth address on the R1: see [Persistent Public BLE Address](ble-public-address.md).
- Live calls need the R1's own Wi-Fi or mobile connection; they do not run over the phone link.
- One phone holds the phone link at a time. A second phone ends the first one's link.
- While the phone link is on, the R1 holds a partial wake lock so the link stays up with the screen off.

## Optional Settings

| Setting | Command | Effect |
|---|---|---|
| No lock screen | `adb shell locksettings set-disabled true` | A tap wakes directly into the app. Removes lock-screen protection. |
| Default assistant | `adb shell cmd role add-role-holder android.app.role.ASSISTANT dev.cameronpak.muser1` | Invoking Android Assistant opens Muse. Hold the side button to speak. Undo with `adb shell cmd role remove-role-holder android.app.role.ASSISTANT dev.cameronpak.muser1`. |
| Wireless debugging | `adb tcpip 5555`, then `adb connect <R1 address>:5555` | adb without the cable. |

## Known Limitations

- Tested with one avatar. Other avatar shapes are untested in the tumble animation.
- Weather, score and briefing cards appear only when Muse calls the matching device command. If the reply is text only, ask Muse to "show it on my Rabbit".
- Score cards show team initials. Muse does not send logos.
- No talking-mouth animation outside a live call. Muse does not provide those clips to gadgets.
- Live calls are experimental, half duplex (the microphone sends silence while Muse speaks), end after 45 seconds of silence or five minutes, and need UDP to Meta's media server.
- Live calls do not run over the phone link.
- Phone link needs the Muse phone app running and connected to Muse. A photo question takes longer over the phone link.
- The release build is debuggable, which the USB token import requires. A person with the unlocked device and an authorised cable can read app data.

## Troubleshooting

| Symptom | Cause and Fix |
|---|---|
| "Couldn't connect to Muse" or "Your Muse is asleep" | The Muse machine sleeps after idle minutes. The app retries. Opening the Muse phone app wakes it. |
| Avatar stays a grey disc | Same cause. The avatar downloads after the first connection. |
| Side button does nothing | Run `scripts/install.sh` again and read its checks. Force-stopping the app turns the service off. |
| No song shown | On the R1, open **Settings > Music controls** and allow access. |
| Install fails with a signature error | A build signed with another key is installed. Replacing it requires uninstalling, which removes the pairing. |
