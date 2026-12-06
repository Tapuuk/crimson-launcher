#!/bin/bash
# Runs in the pl-natives-build image. Usage: build-in-container.sh <3.3.3|3.4.1|3.4.3> <arm64|arm32>
# Builds the AngelAuraMC LWJGL fork's Android natives with its own CI script, linked for 16 KB pages,
# plus libshaderc from source (the fork's CI downloads a prebuilt one).
set -euo pipefail
V=$1 ARCH=${2:-arm64}
case $V in
  3.3.3) COMMIT=32b88d11fecc940f79ff63eb9067777613a09696; export JAVA_HOME=/usr/lib/jvm/java-8-openjdk-amd64 ;;
  3.4.1) COMMIT=702c2102a2876cdf67d1d57f6819fa2d458217d9; export JAVA_HOME=/opt/jdk25 ;;
  # The fork has no 3.4.3 branch: its 3.4.1 Android work is merged with upstream's 3.4.3 tag below.
  3.4.3) COMMIT=702c2102a2876cdf67d1d57f6819fa2d458217d9; UPSTREAM_TAG=3.4.3; export JAVA_HOME=/opt/jdk25 ;;
  *) echo "unsupported $V" >&2; exit 2 ;;
esac
case $ARCH in arm64) ABI=arm64-v8a ;; arm32) ABI=armeabi-v7a ;; *) exit 2 ;; esac
SHADERC_COMMIT=7bcc56743fc0c50398dfe5cd1172defd3d2d4302
export JAVA8_HOME=/usr/lib/jvm/java-8-openjdk-amd64 PATH=$JAVA_HOME/bin:$PATH
export ANDROID_NDK_HOME=/opt/android-ndk-r27b LWJGL_BUILD_ARCH=$ARCH
LINK16K="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
NDKBIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin

fetch() { rm -rf "$2"; mkdir -p "$2"; git -C "$2" init -q; git -C "$2" remote add origin "$1"; git -C "$2" fetch -q --depth 1 origin "$3"; git -C "$2" checkout -q FETCH_HEAD; }

S=/work/shaderc-$ABI
if [[ ! -f $S/build/libshaderc/libshaderc_shared.so ]]; then
  fetch https://github.com/AngelAuraMC/shaderc "$S" $SHADERC_COMMIT
  (cd "$S" && python3 ./utils/git-sync-deps \
    && sed -i'' -e 's/android log/android -llog/g' third_party/spirv-tools/source/CMakeLists.txt \
    && cmake -B build -G Ninja -DCMAKE_BUILD_TYPE=RelWithDebInfo -DANDROID_PLATFORM=24 -DANDROID_ABI=$ABI \
         -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake -DSHADERC_SKIP_TESTS=1 \
         -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_SHARED_LINKER_FLAGS="$LINK16K" \
    && cmake --build build -j"$(nproc)" --target shaderc_shared)
fi

L=/work/lwjgl-$V-$ARCH
fetch https://github.com/AngelAuraMC/lwjgl3 "$L" $COMMIT
cd "$L"
if [[ -n ${UPSTREAM_TAG:-} ]]; then
  git fetch -q --unshallow --filter=blob:none origin
  git fetch -q --filter=blob:none https://github.com/LWJGL/lwjgl3 "refs/tags/$UPSTREAM_TAG:refs/tags/$UPSTREAM_TAG"
  git -c user.name=pl -c user.email=pl@localhost merge -q --no-edit "$UPSTREAM_TAG" || true
  # The fork's JDK 25 FFM/unsafe jar step stays switched off.
  perl -0pi -e 's/<<<<<<< HEAD\n.*?=======\n.*?>>>>>>> [^\n]*\n/            <sequential if:set="dontRunThisBecauseItsNotUsed">\n/s' build.xml
  # Upstream split miniz.c into miniz_{tdef,tinfl,zip}.c; the fork's one change there, ftell/fseek on 32-bit Android
  # before API 24 (no ftello), moves to miniz_zip.c.
  MZ=modules/lwjgl/core/src/main/c/dependencies/miniz
  git checkout --theirs $MZ/miniz.c
  perl -0pi -e 's|(#endif /\* #ifdef MINIZ_NO_STDIO \*/\n)|$1\n#if defined(__ANDROID__) \&\& __ANDROID_API__ < 24\n#undef MZ_FTELL64\n#undef MZ_FSEEK64\n#define MZ_FTELL64 ftell\n#define MZ_FSEEK64 fseek\n#endif\n|' $MZ/miniz_zip.c
  grep -q '__ANDROID_API__ < 24' $MZ/miniz_zip.c
  # Bionic already defines __kernel_timespec; upstream rewrote the rest of compat.h, so the fork's guard goes back on that struct only.
  CH=modules/lwjgl/core/src/main/c/linux/liburing/include/liburing/compat.h
  git show "$UPSTREAM_TAG:$CH" | perl -0pe 's/(struct __kernel_timespec \{.*?\};\n)/#ifndef __ANDROID__\n$1#endif\n/s' > $CH
  grep -q '__ANDROID__' $CH
  git add -A
  [[ -z $(git diff --cached --name-only --diff-filter=U) ]] && ! git grep -q '^<<<<<<< ' -- build.xml modules config
  git -c user.name=pl -c user.email=pl@localhost commit -q --no-edit
  grep -q 'VERSION_REVISION = 3' modules/lwjgl/core/src/main/java/org/lwjgl/Version.java
  sed -i "s|-Dbuild.type=release/3.4.1|-Dbuild.type=release/$V|" ci_build_android.bash
  # 3.4.3 calls libffi's call-plan API, new in libffi 3.8.0.
  sed -i "s|^export LIBFFI_VERSION=.*|export LIBFFI_VERSION=3.8.0|" ci_build_android.bash
  grep -q '^export LIBFFI_VERSION=3.8.0' ci_build_android.bash
fi
grep -q '<arg line="-z noexecstack"/>' config/linux/build.xml
sed -i "s|<arg line=\"-z noexecstack\"/>|<arg line=\"-z noexecstack\"/><arg line=\"$LINK16K\"/>|" config/linux/build.xml
# The CI script downloads a prebuilt libshaderc; this puts the source build in its place.
sed -i 's|^wget -nc "https://github.com/AngelAuraMC/shaderc.*$|mkdir -p $LWJGL_NATIVE/shaderc \&\& cp '"$S"'/build/libshaderc/libshaderc_shared.so $LWJGL_NATIVE/shaderc/libshaderc.so \&\& '"$NDKBIN"'/llvm-strip $LWJGL_NATIVE/shaderc/libshaderc.so|; s|^unzip -o libshaderc-.*$||' ci_build_android.bash
grep -q "libshaderc_shared.so" ci_build_android.bash
export LDFLAGS="$LINK16K"
bash ci_build_android.bash

D=/out/lwjgl-$V-natives/$ABI
rm -rf "$D"; mkdir -p "$D"
cp bin/out/*.so "$D/"
(cd "$D" && for f in *.so; do sha512sum "$f" > "$f.sha512"; done)
if [[ -n ${UPSTREAM_TAG:-} && $ARCH == arm64 ]]; then
  J=/out/lwjgl-$V-jars; rm -rf "$J"; mkdir -p "$J"
  find bin/RELEASE -name '*.jar' ! -name '*-natives-*' ! -name '*-sources.jar' ! -name '*-javadoc.jar' -exec cp {} "$J/" \;
  ls -l "$J"
fi
mkdir -p /out/licenses/lwjgl-$V && cp LICENSE.md /out/licenses/lwjgl-$V/ 2>/dev/null || cp LICENSE* /out/licenses/lwjgl-$V/
cp "$S/LICENSE" /out/licenses/lwjgl-$V/shaderc-LICENSE
ls -l "$D"
