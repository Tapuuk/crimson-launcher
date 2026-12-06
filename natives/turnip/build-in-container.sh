#!/bin/bash
# Runs in the pl-natives-build image. Builds Mesa's Turnip Vulkan driver (libvulkan_freedreno.so) for arm64 with
# 16 KB pages from the mesa-25.2.1 tag, KGSL kernel interface only, as Amethyst's prebuilt (Mesa 25.2.1, kgsl) is.
set -euo pipefail
MESA_URL=https://gitlab.freedesktop.org/mesa/mesa.git
MESA_COMMIT=d6e3b017b2e38131a4918624c9c3c2792f477a96
SDK=28
NDKBIN=/opt/android-ndk-r27b/toolchains/llvm/prebuilt/linux-x86_64/bin
LINK16K="'-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384'"

S=/work/turnip/mesa
B=/work/turnip/build-arm64
# PL_RESUME=1 continues an interrupted build of the same commit.
if [[ ${PL_RESUME:-0} == 1 && -f $B/build.ninja && $(git -C "$S" rev-parse HEAD 2>/dev/null) == "$MESA_COMMIT" ]]; then
  RESUME=1
else
  RESUME=0
  rm -rf "$S"; mkdir -p "$S"; git -C "$S" init -q; git -C "$S" remote add origin $MESA_URL
  git -C "$S" fetch -q --depth 1 origin $MESA_COMMIT; git -C "$S" checkout -q FETCH_HEAD
  [[ $(git -C "$S" rev-parse HEAD) == "$MESA_COMMIT" ]]
fi

X=/work/turnip/cross-aarch64-android
cat > $X <<CROSS
[binaries]
ar = '$NDKBIN/llvm-ar'
c = ['$NDKBIN/aarch64-linux-android$SDK-clang']
cpp = ['$NDKBIN/aarch64-linux-android$SDK-clang++', '-fno-exceptions', '-fno-unwind-tables', '-fno-asynchronous-unwind-tables', '-static-libstdc++']
c_ld = 'lld'
cpp_ld = 'lld'
strip = '$NDKBIN/llvm-strip'
pkg-config = '/bin/false'

[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'armv8'
endian = 'little'

[built-in options]
c_link_args = [$LINK16K]
cpp_link_args = [$LINK16K]
CROSS

[[ $RESUME == 1 ]] || { rm -rf $B; meson setup "$S" $B --cross-file $X -Dbuildtype=release \
  -Dplatforms=android -Dplatform-sdk-version=$SDK -Dandroid-stub=true -Dandroid-libbacktrace=disabled \
  -Dgallium-drivers= -Dvulkan-drivers=freedreno -Dfreedreno-kmds=kgsl \
  -Degl=disabled -Dgles1=disabled -Dgles2=disabled -Dopengl=false -Dglx=disabled -Dgbm=disabled \
  -Dllvm=disabled -Dzstd=disabled -Dexpat=disabled -Dvalgrind=disabled -Dlibunwind=disabled; }
# The KGSL backend has narrowing initializers that clang rejects by default; GCC-built Mesa only warns.
meson configure $B -Dcpp_args="['-Wno-c++11-narrowing']"
ninja -j"$(nproc)" -C $B src/freedreno/vulkan/libvulkan_freedreno.so

D=/out/turnip/arm64-v8a
rm -rf $D; mkdir -p $D
$NDKBIN/llvm-strip --strip-unneeded -o $D/libvulkan_freedreno.so $B/src/freedreno/vulkan/libvulkan_freedreno.so
(cd $D && sha512sum libvulkan_freedreno.so > libvulkan_freedreno.so.sha512)
mkdir -p /out/licenses/turnip
cp "$S/docs/license.rst" /out/licenses/turnip/mesa-license.rst
ls -l $D
