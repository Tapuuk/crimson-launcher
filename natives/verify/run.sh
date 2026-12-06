#!/bin/bash
# Builds the verify APKs, checks zip alignment, then installs, pushes runtimes and 4 KB controls, and runs the test on a 16 KB emulator under the shared emulator lock.
# Usage: natives/verify/run.sh [old-runtime-dir...]   (each old dir is an extracted original runtime, pushed as <name>-old)
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
SERIAL=${ANDROID_SERIAL:-emulator-5554}
SUFFIX=${APP_ID_SUFFIX:-.r}
LOCK=${PL_EMU_LOCK:-}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
"$ROOT/gradlew" -p "$HERE" assembleDebug assembleDebugAndroidTest -PappIdSuffix="$SUFFIX" --console=plain -q
APK=$(ls "$HERE"/build/outputs/apk/debug/*.apk | head -1)
TEST_APK=$(ls "$HERE"/build/outputs/apk/androidTest/debug/*.apk | head -1)
"$BT/zipalign" -c -P 16 -v 4 "$APK" | grep -E "lib/|Verification"
[[ $(adb -s "$SERIAL" shell getprop sys.boot_completed | tr -d '\r') == 1 ]] || { echo "$SERIAL not booted" >&2; exit 1; }
${LOCK:+"$LOCK" "$SERIAL" R --} "$HERE/device.sh" "$SERIAL" "com.phonelauncher.nativesverify$SUFFIX" "$APK" "$TEST_APK" "$@"
