#!/bin/bash
# Builds libSimpleFPEWrapper.so with 16 KB pages from the commit amethyst-prebuilt-libraries bbe72131 pins.
set -euo pipefail
. "$(dirname "$0")/../tools/env.sh"
REPO=https://github.com/MobileGL-Dev/SimpleFPEWrapper
COMMIT=ca8c6af26ca2996c3d07be90cde0e72ebf815935
S=$WORK/simplefpewrapper
clone_at $REPO "$S" $COMMIT
for m in 3rdparty/glm 3rdparty/glslang 3rdparty/SPIRV-Cross 3rdparty/googletest; do submodule_at "$S" $m; done
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  ndk_cmake "$S" "$WORK/simplefpewrapper-build-$abi" "$abi"
  publish "$WORK/simplefpewrapper-build-$abi/libSimpleFPEWrapper.so" "simplefpewrapper/$abi/libSimpleFPEWrapper.so"
done
mkdir -p "$OUT/licenses/simplefpewrapper" && cp "$S/LICENSE" "$S/COPYING" "$S/COPYING.LESSER" "$OUT/licenses/simplefpewrapper/"
"$NATIVES/tools/check-align.py" "$OUT/simplefpewrapper"
