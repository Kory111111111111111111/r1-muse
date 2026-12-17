# Unlock and Back Up on Linux

Covers step 1 of [Install Android](install-android.md) on Linux. Read the [risks](install-android.md#risks) first. Steps 2 to 4 are the same on every computer.

Recorded from one install on one unit: rabbitOS v2.3.1, from CachyOS (Arch), December 2026. Package names are for Arch. Other distributions and firmware versions are untested.

The mtkclient commands ran on the R1 with full file paths. They are shortened here, and the shortened form has not run on a device. Restoring a backup has not been tested either.

| Tool | Version Used |
|---|---|
| mtkclient | commit `f591dcf` (2026-11-25), Python 3.14 |
| r1_escape | commit `7d5b6c2` (2024-08-13), only `mtkbootcmd.py` |
| android-tools | 37.0.1 |

**Do not run `r1.sh`.** It takes no backup, erases user data and flashes a different system in one run.

## 1. Prepare the Computer

Use a new folder outside this repository. Run every command on this page from that folder, in bash.

```sh
sudo pacman -S --needed git python android-tools android-udev libusb fuse2
git clone https://github.com/bkerler/mtkclient
git clone https://github.com/RabbitHoleEscapeR1/r1_escape
python3 -m venv venv
grep -vE 'pyside6|shiboken6|flake8' mtkclient/requirements.txt > requirements-cli.txt
venv/bin/pip install -r requirements-cli.txt
sudo cp mtkclient/Setup/Linux/52-mtk.rules /etc/udev/rules.d/
sudo udevadm control -R && sudo udevadm trigger
venv/bin/python mtkclient/mtk.py --help
```

The filtered requirements leave out the graphical interface. With the udev rule in place, mtkclient runs without sudo.

## 2. Connect the R1

Each mtkclient command waits for the R1. Start the command, then:

1. Unplug the R1.
2. Hold the side button for 15 seconds. The screen stays black.
3. Plug it in without pressing anything.

mtkclient reports `Device detected` and `MT6765`. `Handshake failed, retrying` after an earlier session means the R1 is still in download mode: repeat the three steps.

## 3. Back Up

These commands only read. Do not unplug the R1 while one runs.

```sh
mkdir backup
venv/bin/python mtkclient/mtk.py rl backup --skip userdata
venv/bin/python mtkclient/mtk.py rf backup/boot1_area.bin --parttype boot1
venv/bin/python mtkclient/mtk.py rf backup/boot2_area.bin --parttype boot2
(cd backup && sha256sum * > ../SHA256SUMS && sha256sum -c --quiet ../SHA256SUMS) && mv SHA256SUMS backup/
```

`rl` does not save the preloader. It is in the `boot1` and `boot2` areas, outside the partition table.

**Go on only if:**

- `rl` ended with `All Dumped partitions success`.
- The folder holds 46 partitions, `gpt.bin` and `gpt_backup.bin`. `userdata` is left out on purpose.
- `super.bin` is about 8.8 GB.
- Both boot area files are 4 MB and start with `EMMC_BOOT`.

On this unit `vendor_boot`, `init_boot`, `metadata`, `sec1` and `otp` were all zeros.

Keep a second copy on another disk. The dump holds identifiers and calibration of your unit. Never share it or attach it to an issue.

## 4. Unlock

**This step writes to the R1.** rabbitOS may no longer start afterwards.

mtkclient's `da vbmeta 3` changes only `vbmeta` of the active slot. This step prepares all three vbmeta partitions from the backup instead.

```sh
mkdir unlock readback
for p in vbmeta vbmeta_system vbmeta_vendor; do
  for s in a b; do
    cp "backup/${p}_$s.bin" "unlock/${p}_$s.bin"
    printf '\003' | dd of="unlock/${p}_$s.bin" bs=1 seek=123 conv=notrunc status=none
    cmp -l "backup/${p}_$s.bin" "unlock/${p}_$s.bin"
  done
done
```

`cmp` must print six lines, each reading `124 0 3`. `cmp` counts from 1, so 124 is offset 123. Stop if a line differs.

Both slots are changed because this unit moved from slot B to slot A during the install.

```sh
parts=vbmeta_a,vbmeta_b,vbmeta_system_a,vbmeta_system_b,vbmeta_vendor_a,vbmeta_vendor_b
files() { echo "$parts" | sed "s#[^,]*#$1/&.bin#g"; }
venv/bin/python mtkclient/mtk.py multi "da seccfg unlock;w $parts $(files unlock);r seccfg,$parts readback/seccfg.bin,$(files readback)"
for f in unlock/*.bin; do cmp "$f" "readback/${f#unlock/}" && echo "$f OK"; done
```

**Go on only if** the log says `Successfully wrote seccfg` and all six files print `OK`.

## 5. Enter Fastboot

The R1 has no volume buttons. `mtkbootcmd.py` sends the fastboot command over the USB serial port. It needs sudo, because the udev rule does not cover serial ports.

```sh
sudo venv/bin/python r1_escape/mtkbootcmd.py FASTBOOT
```

At `Listening for ports!`, follow [Connect the R1](#2-connect-the-r1). `FASTBOOT cmd sent` means it worked.

```sh
fastboot devices
fastboot getvar unlocked          # must be yes
```

Continue with [Download the System Image](install-android.md#2-download-the-system-image). If `shasum` is missing, use `sha256sum -c -` in its place. The slot can read `b` here. It must read `a` after `fastboot reboot fastboot`.

## What the First Boot Looked Like

- The R1 showed a charging icon, then the `Orange State` notice, which stayed on screen until Android's boot animation started.
- The first boot took about nine minutes. Android's system process restarted twice on the way.
- `adb` worked without a prompt on the R1. Anyone with a cable has the same access.
- After `adb root`, the R1 once disappeared from `adb`. Restarting the R1 brought it back.
