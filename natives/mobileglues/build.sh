#!/bin/bash
# Builds libmobileglues.so with 16 KB pages. Same source and CMake options as the AngelAuraMC/amethyst-prebuilt-libraries AAR,
# plus the fixes in patches/.
set -euo pipefail
. "$(dirname "$0")/../tools/env.sh"
REPO=https://github.com/MobileGL-Dev/MobileGlues
COMMIT=fbc4e412e353302607ba36489b2dd573b5becb25
S=$WORK/mobileglues
clone_at $REPO "$S" $COMMIT
for m in MobileGlues-cpp/3rdparty/SPIRV-Cross MobileGlues-cpp/3rdparty/glslang MobileGlues-cpp/3rdparty/xxhash MobileGlues-cpp/include/ska; do
  submodule_at "$S" $m
done
for p in "$NATIVES"/mobileglues/patches/*.patch; do git -C "$S" apply "$p"; done
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  ndk_cmake "$S/MobileGlues-cpp" "$WORK/mobileglues-build-$abi" "$abi"
  publish "$WORK/mobileglues-build-$abi/libmobileglues.so" "mobileglues/$abi/libmobileglues.so"
done
mkdir -p "$OUT/licenses/mobileglues" && cp "$S/LICENSE" "$OUT/licenses/mobileglues/"
"$NATIVES/tools/check-align.py" "$OUT/mobileglues"
