# Install LineageOS

The older route. The other route is [Install CipherOS](install-cipheros.md).

Replaces rabbitOS on a Rabbit R1 with LineageOS 21 (Android 14). The procedure is recorded from two installs on two units. It is not verified on other units or firmware versions.

## Risks

| Risk | Detail |
|---|---|
| Data loss | The procedure erases the R1, including rabbitOS. |
| No official restore | Rabbit's published firmware ends at v0.8.293 (May 2025). A unit on rabbitOS 2.x cannot be restored from it. Mixing older boot images with a newer chain has caused boot loops. |
| Backup required | A full dump of the unit's own partitions is the only way back. Take it before any write, store it outside this repository, and never write another unit's dump. |
| Reduced protection | The bootloader stays unlocked and boot verification stays off. |
| Failure | A wrong step can leave the device unable to boot. Stop at every stop condition. Do not substitute other partitions, slots or older images. |

## Requirements

- USB data cable.
- `adb` and `fastboot`.
- About 15 GB of free disk space.

## 1. Unlock the Bootloader and Back Up

Use [r1_escape](https://github.com/RabbitHoleEscapeR1/r1_escape) and
[mtkclient](https://github.com/bkerler/mtkclient). Read both projects' current instructions; the procedure
has changed between firmware versions.

On Linux, follow [Unlock and Back Up on Linux](install-android-linux.md), then continue with step 2.

Observed on a unit running rabbitOS v2.3.1, from macOS, December 2026:

- `r1.sh` in r1_escape is for Linux. On macOS the steps were run by hand with mtkclient.
- mtkclient on macOS: run it from a Python virtual environment as `python mtk.py`, without sudo. It wants a
  FUSE module; a stub `mfusepy` module in the environment was enough, macFUSE was not needed.
- Booted into rabbitOS, the R1 shows on USB as vendor `0x0E8D`, product `0x2304`, and offers no adb.
- **Back up first:** read every partition with mtkclient (47 partitions, about 9 GB without userdata) and
  record checksums. Check the dump before going on.
- On v2.3.1 the plain r1_escape route ended in a dm-verity screen for others. What worked here: unlock
  `seccfg` with mtkclient (`da seccfg unlock`), and set the flags byte (offset 123) of `vbmeta`,
  `vbmeta_system` and `vbmeta_vendor` to 3, reading each back to confirm.
- After an mtkclient session the R1 can stay in download mode on battery. Replugging does not reset it;
  hold the side button for 15 seconds.
- `fastboot reboot fastboot` reset the slot data on this unit and it moved from slot B to slot A. Check the
  slot again after every reboot.

## 2. Download the System Image

The tested system is LineageOS 21 (Android 14), build `lineage-21.0-20250621-UNOFFICIAL-arm64_bgN`. It is the
tested build, not the newest.

```sh
curl -fL --retry 2 -o lineage.img.gz \
 'https://downloads.sourceforge.net/project/andyyan-gsi/lineage-21-td/lineage-21.0-20250621-UNOFFICIAL-arm64_bgN-signed.img.gz'
echo '2ad81102b6902737c182d791f0f88c0c1e31aa11e7f7d0c3e3864c49b04a4aa6  lineage.img.gz' | shasum -a 256 -c -
gzip -t lineage.img.gz
gzip -dc lineage.img.gz > lineage.img
curl -fL -o google-gsi-vbmeta.img 'https://dl.google.com/developers/android/qt/images/gsi/vbmeta.img'
echo 'f6da5489fd877cb69cf61fa721cfd6d77e530084aefe9b96664f818947ff61f6  google-gsi-vbmeta.img' | shasum -a 256 -c -
```

Stop if any check fails. The hashes were recorded during one install. They are not publisher signatures.

## 3. Verify Mode and Slot, Then Flash

```sh
fastboot devices
fastboot getvar unlocked
fastboot getvar current-slot
fastboot reboot fastboot
fastboot getvar is-userspace
fastboot getvar current-slot
fastboot getvar is-logical:system_a
```

**Go on only if:** one device, bootloader unlocked, `is-userspace: yes`, `system_a` is logical, and the slot is
`a` every time you ask. If anything differs, stop. This guide does not cover slot B.

From bootloader fastboot (`fastboot reboot bootloader`):

```sh
fastboot flash vbmeta_a google-gsi-vbmeta.img
fastboot reboot fastboot
fastboot getvar is-userspace      # must be yes
fastboot getvar current-slot      # must be a
fastboot -S 100M flash system_a lineage.img
```

Every write must end in `OKAY`. A `FAILED` is a stop condition. Do not delete other partitions to make room.

**The next command erases all user data for good.** Confirm the slot once more:

```sh
fastboot reboot bootloader
fastboot getvar current-slot      # must be a
fastboot -w
fastboot reboot
```

## 4. First Boot

Wait for Android's setup. Join Wi-Fi. Then switch on Developer options (Settings > About > tap Build number
seven times) and USB debugging, plug in, and accept the prompt on the R1.

```sh
adb devices                                   # shows the R1 as "device"
adb shell getprop ro.build.version.release    # 14
adb shell wm size                             # 480x640
```

Continue with [Setup](setup.md).

## Recovery

- **dm-verity screen or power-off loop:** stop flashing. Re-read the unlock project's notes for your firmware.
  Flashing older boot or vbmeta images again is not a fix.
- **Cannot reach fastbootd:** a bootloader screen that says FASTBOOT is not fastbootd. `is-userspace` must say yes.
- **Nothing on USB:** try another cable and port, and close any browser tab that uses WebUSB.
- **Back to stock:** write your own backup back with mtkclient.
