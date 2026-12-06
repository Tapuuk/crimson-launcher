#!/bin/sh
# Builds the uinput helper (arm64, x86_64; API 21+) and the InputDevice probe dex into tools/vpad/build/.
set -e
here=$(cd "$(dirname "$0")" && pwd)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
ndk=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -d "$ndk" ] || { echo "no NDK found (set ANDROID_NDK_HOME)" >&2; exit 1; }
bin=$(ls -d "$ndk"/toolchains/llvm/prebuilt/*/bin | head -1)
out=$here/build
mkdir -p "$out"
for abi in aarch64:arm64-v8a x86_64:x86_64; do
  "$bin/${abi%%:*}-linux-android21-clang" -O2 -Wall -s -o "$out/vpad_uinput-${abi#*:}" "$here/vpad_uinput.c"
done

javac=$(command -v javac 2>/dev/null || true)
"$javac" -version >/dev/null 2>&1 || javac=
for j in "${JAVA_HOME:-}" /opt/homebrew/opt/openjdk@17 /opt/homebrew/opt/openjdk; do
  [ -z "$javac" ] && [ -x "$j/bin/javac" ] && javac=$j/bin/javac
done
[ -n "$javac" ] || { echo "no javac found (set JAVA_HOME)" >&2; exit 1; }
PATH=$(dirname "$javac"):$PATH
export JAVA_HOME=$(cd "$(dirname "$javac")/.." && pwd)
jar=$(ls -d "$sdk"/platforms/android-*/android.jar | sort -V | tail -1)
d8=$(ls -d "$sdk"/build-tools/*/d8 | sort -V | tail -1)
tmp=$(mktemp -d)
"$javac" -source 8 -target 8 -Xlint:-options -cp "$jar" -d "$tmp" "$here/probe/Probe.java"
"$d8" --min-api 21 --lib "$jar" --output "$tmp" "$tmp"/Probe.class
mv "$tmp/classes.dex" "$out/vpad_probe.dex"
rm -rf "$tmp"
ls -l "$out"
