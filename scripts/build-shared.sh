#!/usr/bin/env bash
# Maintainer only: builds the APK that goes under Releases, signed with the project's key.
# The key file sits outside the repository and its password in the macOS Keychain.
set -euo pipefail
cd "$(dirname "$0")/.."
KEYSTORE=${R1_KEYSTORE:-$HOME/.r1-muse/shared.jks}
[ -f "$KEYSTORE" ] || { echo "No keystore at $KEYSTORE" >&2; exit 1; }
rm -rf app/build
# The password goes to Gradle as ORG_GRADLE_PROJECT_*, an environment variable: never a process argument.
ORG_GRADLE_PROJECT_r1.keystorePassword="$(security find-generic-password -s r1-muse-signing -w)" \
./gradlew :app:assembleShared :app:testDebugUnitTest --console=plain -q \
  -Pr1.keystore="$KEYSTORE"
ls -l app/build/outputs/apk/shared/
