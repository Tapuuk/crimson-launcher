#!/bin/bash
# Runs in the pl-natives-build image. Builds Mesa zink + kopper EGL (libEGL_mesa, libglapi, libzink_dri)
# with 16 KB pages, from the pins and meson options of AngelAuraMC/amethyst-prebuilt-libraries bbe72131.
set -euo pipefail
APL_COMMIT=bbe72131b4bae1cbe113728454b3e23eff17cc4c
MESA_URL=https://gitlab.freedesktop.org/Swung0x48/mesa.git
DRM_URL=https://gitlab.freedesktop.org/mesa/libdrm.git
export ANDROID_NDK_ROOT=/opt/android-ndk-r27b
NDKBIN=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin
LINK16K="'-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384'"

fetch() { rm -rf "$2"; mkdir -p "$2"; git -C "$2" init -q; git -C "$2" remote add origin "$1"; git -C "$2" fetch -q --depth 1 origin "$3"; git -C "$2" checkout -q FETCH_HEAD; [[ $(git -C "$2" rev-parse HEAD) == "$3" ]]; }

A=/work/apl
fetch https://github.com/AngelAuraMC/amethyst-prebuilt-libraries $A $APL_COMMIT
K=$A/renderers/mesa-libs/libs/kopper_zink
pin() { git -C $A ls-tree HEAD "$1" | awk '{print $3}'; }
fetch $MESA_URL $A/renderers/mesa-libs/mesa "$(pin renderers/mesa-libs/mesa)"
fetch $DRM_URL $K/drm "$(pin renderers/mesa-libs/libs/kopper_zink/drm)"

sed -i "s/'ccache', //" $K/crossfiles/*.sh
cd $K/builddirs
./build_libdrm-static_builddirs.sh $ANDROID_NDK_ROOT
../crossfiles/generate_zink_crossfiles.sh $ANDROID_NDK_ROOT

for spec in aarch64:arm64-v8a:30 armv7a:armeabi-v7a:26; do
  IFS=: read -r cross abi sdk <<<"$spec"
  # The cross file's [built-in options] carries the 16 KB link flags into every shared library and module.
  printf "\n[built-in options]\nc_link_args = [%s]\ncpp_link_args = [%s]\n" "$LINK16K" "$LINK16K" >> ../crossfiles/mesa-crossfile-$cross-android
  rm -rf build-kopper_zink-$cross-android
  meson setup ../../../mesa/ build-kopper_zink-$cross-android \
    --prefix=$PWD/../kopper_zink_install_dir/kopper_zink-$abi-android \
    --cross-file ../crossfiles/mesa-crossfile-$cross-android \
    -Dplatforms=android -Dplatform-sdk-version=$sdk -Dandroid-stub=true -Dxlib-lease=disabled -Degl=enabled \
    -Dgbm=disabled -Dglx=disabled -Dllvm=disabled -Dopengl=true -Dvulkan-drivers= -Dgallium-drivers=zink \
    -Dzstd=disabled -Dglvnd=false -Degl-lib-suffix=_mesa -Dbuildtype=release
  ninja -j"$(nproc)" -C build-kopper_zink-$cross-android install

  D=/out/kopper-zink/$abi
  rm -rf $D; mkdir -p $D
  I=$K/kopper_zink_install_dir/kopper_zink-$abi-android/lib
  $NDKBIN/llvm-strip --strip-unneeded -o $D/libEGL_mesa.so $I/libEGL_mesa.so
  $NDKBIN/llvm-strip --strip-unneeded -o $D/libglapi.so $I/libglapi.so
  $NDKBIN/llvm-strip --strip-unneeded -o $D/libzink_dri.so $I/dri/zink_dri.so
  (cd $D && for f in *.so; do sha512sum $f > $f.sha512; done)
done
mkdir -p /out/licenses/kopper-zink
cp $A/renderers/mesa-libs/mesa/docs/license.rst /out/licenses/kopper-zink/mesa-license.rst
# libdrm has no LICENSE file; its MIT terms are in the source headers.
awk '/Copyright 1999 Precision Insight/{on=1} on&&/\*\//{exit} on{sub(/^ \* ?/,""); print}' $K/drm/xf86drm.c > /out/licenses/kopper-zink/libdrm-LICENSE
grep -q "Permission is hereby granted" /out/licenses/kopper-zink/libdrm-LICENSE
ls -l /out/kopper-zink/*
