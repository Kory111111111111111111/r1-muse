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
| Tap side button | Turns the screen off and locks. Tap again to wake. In another app: back. |
| Hold side button and turn the wheel | Volume. |
| Tap or stroke the avatar | The avatar reacts. |
| Swipe up from the bottom edge | Opens the tray: camera, voice notes, conversation, games, settings. |
| Swipe left from the avatar | Opens the Today page: local weather and calendar cards, then the briefing Muse wrote. |
| Tap the calendar card | Opens today's agenda. Choose **Allow calendar access** the first time. |
| Share text from another app | Opens Muse with the text in the composer, ready to send. |
| Turn the R1 upside down | The avatar tumbles and the screen rotates. |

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
- No talking-mouth animation. Muse does not provide those clips to gadgets.
- The release build is debuggable, which the USB token import requires. A person with the unlocked device and an authorised cable can read app data.

## Troubleshooting

| Symptom | Cause and Fix |
|---|---|
| "Couldn't connect to Muse" or "Your Muse is asleep" | The Muse machine sleeps after idle minutes. The app retries. Opening the Muse phone app wakes it. |
| Avatar stays a grey disc | Same cause. The avatar downloads after the first connection. |
| Side button does nothing | Run `scripts/install.sh` again and read its checks. Force-stopping the app turns the service off. |
| No song shown | On the R1, open **Settings > Music controls** and allow access. |
| Install fails with a signature error | A build signed with another key is installed. Replacing it requires uninstalling, which removes the pairing. |
