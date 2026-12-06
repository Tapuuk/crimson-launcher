#!/bin/bash
# Builds libng_gl4es.so (Krypton Wrapper, aka NG-GL4ES) with 16 KB pages from release R0.4.5.
# Plus the fixes in patches/.
# Licenses: NG-GL4ES MIT; it links glslang (BSD-3-Clause and others) and SPIRV-Cross (Apache-2.0) statically.
set -euo pipefail
. "$(dirname "$0")/../tools/env.sh"
REPO=https://github.com/BZLZHH/NG-GL4ES
COMMIT=6e153a1622a8d9ef903f7975aafbef2453571bab
S=$WORK/krypton
clone_at $REPO "$S" $COMMIT
for m in 3rdparty/glslang 3rdparty/SPIRV-Cross; do submodule_at "$S" $m; done
for p in "$NATIVES"/krypton/patches/*.patch; do git -C "$S" apply "$p"; done
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
  ndk_cmake "$S" "$WORK/krypton-build-$abi" "$abi" -DCMAKE_BUILD_TYPE=Release
  publish "$WORK/krypton-build-$abi/libng_gl4es.so" "krypton/$abi/libng_gl4es.so"
done
L=$OUT/licenses/krypton
mkdir -p "$L"
cp "$S/LICENSE" "$L/LICENSE"
cp "$S/3rdparty/glslang/LICENSE.txt" "$L/glslang-LICENSE.txt"
cp "$S/3rdparty/SPIRV-Cross/LICENSE" "$L/SPIRV-Cross-LICENSE"
# cJSON ships no LICENSE file in this tree; its MIT notice is the header comment.
awk 'NR==1,/\*\//' "$S/src/gl/cJSON.h" > "$L/cJSON-LICENSE"
"$NATIVES/tools/check-align.py" "$OUT/krypton"
