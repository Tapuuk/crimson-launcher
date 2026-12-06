#!/bin/bash
# Device half of run.sh; run it under the emulator lock. Usage: device.sh <serial> <package> <apk> <test apk> [old-runtime-dir...]
set -euo pipefail
SERIAL=$1 PKG=$2 APK=$3 TEST_APK=$4; shift 4
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
adb -s "$SERIAL" install -r -t "$APK" >/dev/null
adb -s "$SERIAL" install -r -t "$TEST_APK" >/dev/null
push_dir() { # <local dir> <path under files/>
  COPYFILE_DISABLE=1 tar -C "$1" -cf - . | adb -s "$SERIAL" shell "run-as $PKG sh -c 'rm -rf files/$2 && mkdir -p files/$2 && tar -xf - -C files/$2'"
}
CXX=$(ls "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/ndk/27.3.13750724/toolchains/llvm/prebuilt/*/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so | head -1)
add_cxx() { # Java 25 needs the NDK C++ runtime beside its libraries, which the engine copies from the APK the same way.
  local lib=$1/lib; [[ -d $1/lib/aarch64 ]] && lib=$1/lib/aarch64
  [[ -e $lib/libc++_shared.so ]] || cp "$CXX" "$lib/"
}
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
for f in $(ls "$ROOT"/natives/out/jre*-android-arm64.tar.xz 2>/dev/null); do
  n=$(basename "$f" .tar.xz); mkdir -p "$T/$n"; tar xJf "$f" -C "$T/$n"; add_cxx "$T/$n"; push_dir "$T/$n" "rt/$n"
done
for d in "$@"; do
  n=$(basename "$d")-old; cp -R "$d" "$T/$n"; add_cxx "$T/$n"; push_dir "$T/$n" "rt/$n"
done
if [[ -n ${OLD_LIBS:-} ]]; then push_dir "$OLD_LIBS" oldlibs; fi
adb -s "$SERIAL" shell am instrument -w -r "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tail -40
