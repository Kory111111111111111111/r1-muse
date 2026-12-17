# Magisk Module: R1 Stable Public BLE Address

Alternative to patching `system_<slot>` for Rabbit R1 units that already run Magisk. Sets `bluetooth.core.gap.le.privacy.enabled=false` at boot via `system.prop` so the R1 advertises a non-rotating public BLE address without creating an OS Bluetooth bond.

## Build and Install

```sh
(cd scripts/magisk-ble-public-addr && zip -r /tmp/r1-ble-public-addr-magisk.zip module.prop system.prop)
adb push /tmp/r1-ble-public-addr-magisk.zip /sdcard/Download/
```

1. Open **Magisk** on the R1 → **Modules → Install from storage** → select `/sdcard/Download/r1-ble-public-addr-magisk.zip`.
2. Reboot the R1.
3. Verify `adb shell getprop bluetooth.core.gap.le.privacy.enabled` prints `false`.

See [docs/ble-public-address.md](../../docs/ble-public-address.md) for context and pairing hygiene.
