# Install CipherOS

Replaces rabbitOS on a Rabbit R1 with CipherOS 6 (Android 15). This is the default route. The older route is [Install LineageOS](install-android.md).

| | CipherOS 6 | LineageOS 21 |
|---|---|---|
| Android version | 15 | 14 |
| Build | Made for the R1 by the CipherOS project | Generic system image |
| Bootloader unlock | rabbit's official procedure | mtkclient and r1_escape |
| Side-button key map | Written with the system | Separate step with root access and a reboot |
| USB debugging | On from the first boot, no prompt | Switched on by hand, with a prompt |
| Browser install | Yes | No |

## Risks

| Risk | Detail |
|---|---|
| Data loss | The procedure erases the R1, including rabbitOS. |
| Warranty | rabbit states that unlocking the bootloader voids the warranty. |
| Reduced protection | The bootloader stays unlocked. USB debugging is on and asks for no approval: a person with the R1 and a cable can read its data. To switch it off, open **Settings > System > Developer options** on the R1. |
| Failure | A wrong step can leave the device unable to boot. Stop at every stop condition. |

## Requirements

- Rabbit R1 with an unlocked bootloader. See step 1.
- USB-C data cable.
- About 7 GB of free disk space.
- For the browser route: the Chrome browser.
- For the manual route: `adb` and `fastboot` from [Android platform-tools](https://developer.android.com/tools/releases/platform-tools).

## 1. Unlock the Bootloader

Follow rabbit's guide: [Unlock bootloader rabbit r1](https://www.rabbit.tech/support/article/unlock-bootloader-rabbit-r1).

1. Turn on developer mode in the rabbithole.
2. Under device modification, choose **unlock**.
3. Put the R1 into fastboot with rabbit's [R1 Flash Tool](https://rabbit-hmi-oss.github.io/flashing/) and complete the unlock.

The same tool restores rabbitOS later.

An R1 that already runs Android needs no button sequence: both routes below restart it into fastboot over USB.

## 2. Download CipherOS 6

Download this file from the [CipherOS project](https://sourceforge.net/projects/cipheros/files/CipherOS-6/r1/):

| | |
|---|---|
| File | `CipherOS-6.0-ALTAIR-cipher_r1-20250316-1965-BETA-OFFICIAL-GAPPS-images.zip` |
| Size | 2,119,331,360 bytes |
| SHA-256 | `4a3adbb5202b43a6e64b26dfc6ff28761e8f185170b427eca25385a289b619ac` |

Use CipherOS 6. On CipherOS 7 (Android 16) the side button is reported not to work.

The hash was recorded from one download. It is not a publisher signature.

## 3. Install

### In the Browser

Open [r1-muse.pages.dev](https://r1-muse.pages.dev/) in Chrome and select **Get Started**.

| Stage | What the page does |
|---|---|
| Connect | Finds the R1 in fastboot, or running Android. An R1 on Android can be restarted into fastboot from the page. |
| Preflight | Checks the model, the unlock state and the archive's hash. Nothing is written before **Start Installation**. |
| Install | Writes CipherOS to the slot the R1 is on, with the side-button key map, and erases user data. |
| Muse | Installs the app, applies its settings, joins Wi-Fi and sends the SDK token to the R1. |
| Complete | The R1 opens pairing. Add it as a gadget in the Muse phone app. |

The archive and the SDK token go from the browser to the R1 over USB. Neither is uploaded.

| Computer | Before connecting |
|---|---|
| Mac | Run `adb kill-server` if Android platform-tools is installed. A running adb server holds the R1. |
| Windows | The R1 needs the WinUSB driver: install the [Google USB Driver](https://developer.android.com/studio/run/win-usb) or use [Zadig](https://zadig.akeo.ie/). |
| Linux | Add a udev rule for USB vendor `0e8d`, then replug. |

After this route, setup is complete. [Setup](setup.md) describes the controls and settings.

### Manual

Unpack the archive into an empty directory and run the commands from there.

1. Set the side-button key map in the system image. The first command must print `key 116   POWER`. If it prints anything else, stop: the file is not the one above.

```sh
dd if=system.img bs=1 skip=1306045236 count=16 2>/dev/null
printf 'key 116 PAIRING\n' | dd of=system.img bs=1 seek=1306045236 conv=notrunc
```

2. Put the R1 into fastboot (from Android: `adb reboot bootloader`) and check it.

```sh
fastboot devices
fastboot getvar product           # must be k65v1_64_bsp
fastboot getvar unlocked          # must be yes
```

3. Restart into fastbootd and read the slot. The R1 can change slot on this restart. Use the slot it reports now, `a` or `b`, in place of `X` in every later command.

```sh
fastboot reboot fastboot
fastboot getvar is-userspace      # must be yes
fastboot getvar current-slot
```

4. Write the system. **This removes rabbitOS or the installed system.**

```sh
fastboot wipe-super super_empty.img
fastboot flash system_X system.img
fastboot flash system_ext_X system_ext.img
fastboot flash product_X product.img
fastboot flash vendor_X vendor.img
```

5. Return to the bootloader, confirm the slot and write the boot images.

```sh
fastboot reboot bootloader
fastboot getvar current-slot      # must be the same slot
fastboot flash boot_X boot.img
fastboot flash md1img_X md1img.img
fastboot flash vbmeta_X vbmeta.img
fastboot flash vbmeta_system_X vbmeta_system.img
```

6. **The next commands erase all user data for good.**

```sh
fastboot erase userdata
fastboot erase metadata
fastboot reboot
```

Every write must end in `OKAY`. A `FAILED` is a stop condition.

7. Wait for Android to start, then check it.

```sh
adb devices                                   # shows the R1 as "device"
adb shell getprop ro.build.version.release    # 15
adb shell wm size                             # 480x640
```

Continue with [Setup](setup.md). Skip its step 4: the key map is already in the system.

## Recovery

| Symptom | Fix |
|---|---|
| **Can't load Android system** on the first boot | Choose **Factory data reset** with the wheel and the side button. |
| The slot differs after the return to the bootloader | Stop. Do not write the boot images to another slot than the system. Start again from step 3. |
| Chrome does not list the R1 | Close other tabs that use the R1, stop adb (`adb kill-server`), replug. On Windows and Linux, see the table in step 3. |
| A powered-off R1 does not appear on USB | Turn it on. A powered-off R1 only charges. |
| Back to rabbitOS | Use rabbit's [R1 Flash Tool](https://rabbit-hmi-oss.github.io/flashing/). |
