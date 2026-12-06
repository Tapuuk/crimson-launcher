#!/bin/bash
# Builds libspirv-cross-c-shared.so with 16 KB pages, using the options of AngelAuraMC/SPIRV-Cross CI run 24189750259.
set -euo pipefail
. "$(dirname "$0")/../tools/env.sh"
REPO=https://github.com/AngelAuraMC/SPIRV-Cross
COMMIT=d553c080e76c92aef2f79862d876c360ab6fcea6
S=$WORK/spirv-cross
clone_at $REPO "$S" $COMMIT
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  ndk_cmake "$S" "$WORK/spirv-cross-build-$abi" "$abi" -DCMAKE_BUILD_TYPE=Release \
    -DSPIRV_CROSS_WERROR=OFF -DSPIRV_CROSS_MISC_WARNINGS=OFF -DSPIRV_CROSS_SHARED=ON -DSPIRV_CROSS_STATIC=OFF \
    -DSPIRV_CROSS_CLI=OFF -DSPIRV_CROSS_ENABLE_TESTS=OFF -DSPIRV_CROSS_SKIP_INSTALL_EXAMPLES=ON -DSPIRV_CROSS_SKIP_INSTALL_DOCS=ON
  publish "$WORK/spirv-cross-build-$abi/libspirv-cross-c-shared.so" "spirv-cross/$abi/libspirv-cross-c-shared.so"
done
mkdir -p "$OUT/licenses/spirv-cross" && cp "$S/LICENSE" "$OUT/licenses/spirv-cross/"
"$NATIVES/tools/check-align.py" "$OUT/spirv-cross"
