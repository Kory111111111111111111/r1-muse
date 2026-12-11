> Historical upstream design note, retained for attribution. Status: superseded. This note is not a current claim:
> installing LineageOS on the R1 is now covered by [Install Android](../install-android.md), which flashes a GSI, and
> the side-button key map writes to `/data/system`. The app itself is still what this repository builds. For current
> behavior see [README](../../README.md).

---
status: superseded
date: 2026-10-03
---

# Ship the app, not a custom ROM

Ship the Muse r1 Home app on the current LineageOS installation with userdata tweaks only. No GSI build, image signing, firmware flashing, or system writes. The WebUSB installer and OS-wide volume stay out of scope until a future firmware decision reopens them.
