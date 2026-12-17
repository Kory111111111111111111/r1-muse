#!/usr/bin/env bash
# Installs the app on a Rabbit R1 that already runs Android (LineageOS GSI) and applies the settings it needs.
# Safe to run again: it never uninstalls, never clears data, never reboots and never touches the lock screen.
#
#   scripts/install.sh [path/to/app.apk]
#
# With no path it downloads the newest APK from this repository's Releases (needs the gh tool),
# or uses a local build if one exists. Set ANDROID_SERIAL when more than one device is attached.
set -euo pipefail
PKG=dev.cameronpak.muser1
REPO=${REPO:-Kory111111111111111111/r1-muse}
ADB=${ADB:-adb}
say() { printf '\n== %s\n' "$*"; }
die() { printf '\nSTOP: %s\n' "$*" >&2; exit 1; }
sh() { "$ADB" shell "$@" </dev/null; }

command -v "$ADB" >/dev/null || die "adb not found. Install Android platform-tools (macOS: brew install android-platform-tools)."

# Local addition: --disable-rabbit anywhere on the line disables leftover stock rabbitOS apps after a check.
DISABLE_RABBIT=0; APK_ARGS=()
for arg in "$@"; do case "$arg" in --disable-rabbit) DISABLE_RABBIT=1;; *) APK_ARGS+=("$arg");; esac; done

say "Checking the device"
count=$("$ADB" devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
if [ -z "${ANDROID_SERIAL:-}" ] && [ "$count" != "1" ]; then
  "$ADB" devices
  die "Expected exactly one authorised device, found $count. Unplug the others or set ANDROID_SERIAL. 'unauthorized' means: accept the prompt on the R1."
fi
size=$(sh wm size | tr -d '\r' | awk '/Physical/{print $3}')
sdk=$(sh getprop ro.build.version.sdk | tr -d '\r')
echo "screen $size, Android SDK $sdk, model $(sh getprop ro.product.model | tr -d '\r')"
[ "$size" = "480x640" ] || die "This screen is $size, not the R1's 480x640. Refusing to continue on what may be another device."
[ "${sdk:-0}" -ge 29 ] || die "Android 10 or newer is needed."

say "Stock rabbitOS apps"
RABBIT_APPS="tech.rabbit.r1launcher.r1 tech.rabbit.r1systemupdater tech.rabbit.customapps tech.rabbit.arcade tech.rabbit.r1browser tech.rabbit.dextest tech.rabbit.dextest2"
found=""
for p in $RABBIT_APPS; do "$ADB" shell pm path "$p" >/dev/null 2>&1 && found="$found $p"; done
if [ -z "$found" ]; then echo "  none installed"
else
  echo "  leftovers:$found"
  echo "  They can grab the screen and fight this app for the home slot."
  if [ "$DISABLE_RABBIT" = "1" ]; then
    for p in $found; do sh pm disable-user --user 0 "$p" || echo "  (could not disable $p)"; done
  else
    echo "  Re-run with --disable-rabbit to disable them (reversible: adb shell pm enable <package>)."
  fi
fi

APK=${APK_ARGS[0]:-}
if [ -z "$APK" ]; then
  # The newest release first, so a second run is an update. A local build is used only when no release can be fetched.
  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT INT TERM
  fetch_release() {
    if command -v gh >/dev/null && gh release download --repo "$REPO" --pattern '*.apk' --dir "$tmp" 2>/dev/null; then return 0; fi
    # Without gh, or without a gh login: the public release list.
    local url
    url=$(curl -fsSL "https://api.github.com/repos/$REPO/releases/latest" 2>/dev/null | grep -o '"browser_download_url": *"[^"]*\.apk"' | head -1 | sed 's/.*"\(https[^"]*\)"/\1/')
    [ -n "$url" ] && curl -fsSL -o "$tmp/release.apk" "$url"
  }
  if fetch_release; then
    APK=$(ls "$tmp"/*.apk | head -1)
  else
    APK=$(ls -t app/build/outputs/apk/shared/*.apk app/build/outputs/apk/debug/*.apk 2>/dev/null | head -1 || true)
    [ -n "$APK" ] || die "Could not download a release APK and found no local build. Check the network, or pass a path."
    echo "Could not download a release. Using the local build $APK."
  fi
fi
[ -f "$APK" ] || die "APK not found: $APK"

say "Installing $APK (keeps pairing and history)"
if ! out=$("$ADB" install -r "$APK" 2>&1); then
  echo "$out"
  case "$out" in *INSTALL_FAILED_UPDATE_INCOMPATIBLE*|*signatures*)
    die "An app with the same name but another signing key is installed. Replacing it means uninstalling, which erases its pairing. That is the owner's call: ask first, then run '$ADB uninstall $PKG' and run this again.";;
  esac
  die "Install failed."
fi

say "Granting permissions"
for p in RECORD_AUDIO CAMERA ACCESS_COARSE_LOCATION ACCESS_FINE_LOCATION POST_NOTIFICATIONS BLUETOOTH_CONNECT BLUETOOTH_SCAN BLUETOOTH_ADVERTISE READ_BASIC_PHONE_STATE; do
  sh pm grant $PKG android.permission.$p 2>/dev/null || echo "  (skipped $p)"
done
sh cmd appops set $PKG SCHEDULE_EXACT_ALARM allow || true
sh dumpsys deviceidle whitelist +$PKG >/dev/null || true

say "Side button service"
svc=$PKG/$PKG.SideButtonService
cur=$(sh settings get secure enabled_accessibility_services | tr -d '\r')
case "$cur" in
  *"$svc"*) ;;
  null|"") sh settings put secure enabled_accessibility_services "$svc" ;;
  *) sh settings put secure enabled_accessibility_services "$cur:$svc" ;;
esac
sh settings put secure accessibility_enabled 1

say "Now-playing access (shows the song that is playing)"
sh cmd notification allow_listener $PKG/$PKG.MusicListener || echo "  (could not grant; switch it on under Settings > Music controls)"

say "Home screen"
sh cmd package set-home-activity $PKG/.MainActivity || true
sh am start -n $PKG/.MainActivity >/dev/null

say "Checks"
sh settings get secure enabled_accessibility_services | grep -q SideButtonService && echo "side button service: on" || echo "side button service: OFF"
if sh dumpsys input | grep -q '/data/system/devices/keylayout/mtk-kpd.kl' || sh grep -q '^key 116 *PAIRING' /system/usr/keylayout/Generic.kl 2>/dev/null; then echo "side button key map: installed"
else echo "side button key map: NOT installed. Hold-to-talk on the side button needs it; see docs/setup.md, step 4."; fi
if sh "run-as $PKG sh -c 'test -s no_backup/credentials.enc'" 2>/dev/null; then echo "Muse credentials: present"
else echo "Muse credentials: none yet. The owner runs scripts/import-token.sh, then pairs from the phone."; fi
echo
echo "Done."
