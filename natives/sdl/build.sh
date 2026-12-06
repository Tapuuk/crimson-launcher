#!/bin/bash
# Builds libSDL3.so and libSDL2.so (sdl2-compat) with 16 KB pages from amethyst-prebuilt-libraries 2cb49e85 (SDL 3.4.12 AAR).
set -euo pipefail
. "$(dirname "$0")/../tools/env.sh"
APL=https://github.com/AngelAuraMC/amethyst-prebuilt-libraries
APL_COMMIT=2cb49e85e66d425f5a5249d24330298032cdb4de
S=$WORK/sdl-apl
clone_at $APL "$S" $APL_COMMIT
submodule_at "$S" SDL/SDL3
submodule_at "$S" SDL/sdl2-compat
cd "$S/SDL"
rm -rf obj libs
"$ANDROID_NDK_HOME/ndk-build" NDK_PROJECT_PATH=. APP_BUILD_SCRIPT=Android.mk NDK_APPLICATION_MK=/dev/null \
  APP_ABI="${ABIS:-arm64-v8a armeabi-v7a}" APP_PLATFORM=android-21 APP_SUPPORT_FLEXIBLE_PAGE_SIZES=true \
  APP_LDFLAGS="-Wl,-z,common-page-size=16384" -j"$JOBS"
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  for l in libSDL3.so libSDL2.so; do publish "obj/local/$abi/$l" "sdl/$abi/$l"; done
done
mkdir -p "$OUT/licenses/sdl"
cp SDL3/LICENSE.txt "$OUT/licenses/sdl/SDL3-LICENSE.txt"
cp sdl2-compat/LICENSE.txt "$OUT/licenses/sdl/sdl2-compat-LICENSE.txt"
"$NATIVES/tools/check-align.py" "$OUT/sdl"
