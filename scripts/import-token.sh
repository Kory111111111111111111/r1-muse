#!/usr/bin/env bash
# Run this yourself in a terminal. It asks for your Muse SDK token without showing it,
# hands it to the app on the R1, and the app stores it encrypted and deletes the handover file.
# The token never appears on screen, in shell history or in a file on this computer.
set -euo pipefail
PKG=dev.cameronpak.muser1
ADB=${ADB:-adb}
[ -t 0 ] || { echo "Run this in an interactive terminal so the token can be typed privately." >&2; exit 1; }
read -r -s -p 'Muse SDK token (from gadgets.muse.ai/settings/sdk-tokens): ' TOKEN; printf '\n'
[ -n "$TOKEN" ] || { echo "Nothing entered." >&2; exit 1; }
printf '%s' "$TOKEN" | "$ADB" shell "run-as $PKG sh -c 'umask 077; mkdir -p files; cat > files/pending-sdk-token'"
unset TOKEN
# Going to the home screen and back makes the app read the token. The app is never force-stopped:
# that would switch its side-button service off.
"$ADB" shell input keyevent KEYCODE_HOME </dev/null; sleep 1
"$ADB" shell am start -n $PKG/.MainActivity </dev/null >/dev/null; sleep 3
if "$ADB" shell "run-as $PKG sh -c 'test ! -e files/pending-sdk-token && test -s no_backup/credentials.enc'" </dev/null; then
  echo "Token stored on the R1. Next: pair from the Muse phone app (docs/setup.md, step 3)."
else
  # The app has not consumed it. Discard the pending plaintext copy instead of leaving it on the device.
  "$ADB" shell "run-as $PKG sh -c 'rm -f files/pending-sdk-token'" </dev/null 2>/dev/null || true
  echo "The app has not picked the token up yet; the pending copy was discarded. Open Muse on the R1 and try again." >&2; exit 1
fi
