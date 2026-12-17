# Persistent Public BLE Address on Rabbit R1 (Fix iOS/Muse Reconnects)

Official Muse Gadgets use a **stable BLE address with no OS Bluetooth bond**: Link v5 pairing, Token Proof, and Sealed Device Session v1 handle security at the application layer. On an unmodified Android 14 GSI, Android enables BLE privacy (rotating Resolvable Private Addresses) by default, and enabling OS-level BLE bonding triggers two platform bugs with iOS:

1. **Classic/LE CTKD collision:** iOS cross-transport key derivation creates a Dual (Classic + BLE) bond, so tapping the device in iOS Settings brings up Classic BR/EDR while Muse's CoreBluetooth client expects BLE.
2. **SMP response timeout bond deletion:** On bonded LE reconnects, Android 14 automatically sends an SMP Security Request shortly after link encryption; when iOS finishes link encryption first and ignores the redundant request, Android hits `SMP_RSP_TIMEOUT` (~30 s) and deletes the peer's LTK, causing iOS's *"can no longer connect ... forget this device and pair it again"* dialog.

Setting the single property below tells Android's Bluetooth stack (`libbluetooth_jni.so`) to advertise a **non-rotating public BLE address**, matching official Muse Gadgets without any OS Bluetooth bond or runtime root:

```text
bluetooth.core.gap.le.privacy.enabled=false
```

Tradeoff: with LE privacy off, the R1's Bluetooth address no longer changes. A nearby scanner can recognise the same R1 over time. ESP32 and Zephyr Muse Gadgets behave the same way.

Flashing `system` replaces a partition on the R1. Keep the backup image the script writes: see [Rollback](#rollback).

Contributed by [northstar-labs-ui](https://github.com/northstar-labs-ui). Tested with an iPhone 16 Pro.

## Why `adb remount` Alone Does Not Persist

The Rabbit R1's stock boot ramdisk uses `user`-build `first_stage_init` (no automatic `/mnt/scratch` overlayfs mount at boot), and LineageOS/TrebleDroid GSIs format `system` with ext4 `shared_blocks` deduplication (so `mount -o rw,remount /` fails). To persist the property without runtime root or Magisk, patch the `system` image offline on your host and flash only your active `system_<slot>` in `fastbootd`.

## Prerequisites (Host)

- Linux (or WSL2 on Windows) with `adb`, `fastboot`, `e2fsprogs` (`debugfs`, `dumpe2fs`, `e2fsck`, `resize2fs`), `curl`, `gzip`/`xz`.
- No `sudo` and no loop mounts required (`debugfs` patches the ext4 image in userspace).
- R1 already running Android 14 GSI with unlocked bootloader (see [Install Android](install-android.md)).

## Option 1: Patch and Flash `system_<slot>` (Recommended, No Root Afterward)

Review [patch-r1-ble-public-addr.sh](../scripts/patch-r1-ble-public-addr.sh) first. By default it **only patches and verifies** the image on your computer; pass `--flash` when ready to flash.

### A. From a fresh GSI download (works without root on the R1)

```sh
# Downloads & SHA-256-verifies the LineageOS 21 GSI from docs/install-android.md,
# unshares ext4 blocks, appends bluetooth.core.gap.le.privacy.enabled=false
# (preserving 0600 root:root and security.selinux), and runs e2fsck -fn:
./scripts/patch-r1-ble-public-addr.sh --download --work-dir ~/r1-ble-backup
```

Or pass an already-downloaded `.img`, `.img.gz`, or `.img.xz`:

```sh
./scripts/patch-r1-ble-public-addr.sh --input ~/Downloads/lineage.img.gz --work-dir ~/r1-ble-backup
```

### B. From your already-configured R1 (requires temporary Rooted debugging)

Enable **Settings → System → Developer options → Rooted debugging**, plug in over USB, and run:

```sh
./scripts/patch-r1-ble-public-addr.sh --pull-from-device --work-dir ~/r1-ble-backup
```

This pulls your exact active `system_<slot>`, verifies its SHA-256 against the device, keeps the untouched original image in `~/r1-ble-backup/` for rollback, and writes the verified patched image alongside it.

### Flash ONLY the Active Slot (`system_a` or `system_b`)

Either re-run with `--flash`:

```sh
./scripts/patch-r1-ble-public-addr.sh --input ~/Downloads/lineage.img.gz --work-dir ~/r1-ble-backup --flash
```

Or flash manually in `fastbootd` (replacing `<slot>` with `a` or `b` from `fastboot getvar current-slot`; **never** flash the inactive slot or use bootloader fastboot):

```sh
adb reboot fastboot
fastboot getvar is-userspace      # must print yes
fastboot getvar current-slot      # note 'a' or 'b'
fastboot flash system_<slot> ~/r1-ble-backup/system-ble-public.img
fastboot reboot
```

Turn **Rooted debugging** back **OFF** once finished.

## Option 2: Magisk Module (If You Already Use Magisk)

If your R1 already has Magisk, package the 2-file module in [scripts/magisk-ble-public-addr](../scripts/magisk-ble-public-addr/README.md) instead of reflashing `system`.

## Option 3: Custom ROM / GSI Build

Add to your device or product makefile:

```makefile
PRODUCT_SYSTEM_PROPERTIES += \
    bluetooth.core.gap.le.privacy.enabled=false
```

## Pairing Hygiene & Verification

1. **Clear old OS bonds before pairing:** If you previously tested OS BLE pairing, tap **Forget** on the R1 in iPhone **Settings → Bluetooth**, and tap **Forget** on the iPhone in R1 **Settings → Connected devices**.
2. **Verify on R1 after reboot (no root needed):**
   ```sh
   adb shell getprop bluetooth.core.gap.le.privacy.enabled   # must print false
   ```
3. **Pair unbonded in Muse** (see [Setup](setup.md#phone-link)): you should get **no** iOS Bluetooth Pairing Request dialog, and Muse should reconnect automatically after app restarts, Bluetooth restarts, and R1 reboots.

## Rollback

Keep the original `*.img` backup and `.sha256` outside this repository. To revert `system_<slot>` back to stock:

```sh
adb reboot fastboot
fastboot getvar is-userspace      # must print yes
fastboot getvar current-slot      # must match the slot you backed up
fastboot flash system_<slot> ~/r1-ble-backup/r1-system-<slot>-orig.img
fastboot reboot
```
