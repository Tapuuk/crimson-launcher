#!/bin/bash
# Runs inside the natives/openjdk Docker image. Usage: build-in-container.sh <8|17|21|25> <aarch64|aarch32>
set -euo pipefail
V=$1
ARCH=${2:-aarch64}
OUT=/out
BUILDREPO=https://github.com/AngelAuraMC/angelauramc-openjdk-build

case $V in
  8) REPO_SHA=f03a5a05d76394bc3e91317e9ff4b8c21e5cb802; JDK_URL=https://github.com/openjdk/jdk8u; JDK_TAG=jdk8u482-ga; JDK_SHA=; NDK=/work/android-ndk-r10e; BOOT=/usr/lib/jvm/java-8-openjdk-amd64 ;;
  17) REPO_SHA=4527b5a73dcf3f890b45eab4c6a91651ea28a5ea; JDK_URL=https://github.com/openjdk/jdk17u; JDK_TAG=jdk-17.0.19-ga; JDK_SHA=982d53c227943a511e8d61694feced764b71a6c1; NDK=/opt/android-ndk-r27b; BOOT=/usr/lib/jvm/java-17-openjdk-amd64 ;;
  21) REPO_SHA=4527b5a73dcf3f890b45eab4c6a91651ea28a5ea; JDK_URL=https://github.com/openjdk/jdk21u; JDK_TAG=jdk-21.0.1-ga; JDK_SHA=060c4f7589e7f13febd402f4dac3320f4c032b08; NDK=/opt/android-ndk-r27b; BOOT=/usr/lib/jvm/java-21-openjdk-amd64 ;;
  25) REPO_SHA=7a0266e745d9b4acf400afa189b58e672900f710; JDK_URL=https://github.com/openjdk/jdk25u; JDK_TAG=jdk-25.0.5-ga; JDK_SHA=fda231468e56663992785ec199a6efb8eca3cc7a; NDK=/opt/android-ndk-r28; BOOT=/opt/jdk25 ;;
  *) echo "unsupported version $V" >&2; exit 2 ;;
esac
case $ARCH in
  aarch64) export TARGET=aarch64-linux-android TARGET_JDK=aarch64; SHORT=arm64 ;;
  aarch32) export TARGET=armv7a-linux-androideabi TARGET_JDK=arm; SHORT=arm ;;
  *) echo "unsupported arch $ARCH" >&2; exit 2 ;;
esac

B=/work/jre$V-$ARCH
# PL_RESUME=1 keeps a finished JDK build in $B and redoes only the steps after it.
RESUME=${PL_RESUME:-0}
if [[ $RESUME != 1 ]]; then
  rm -rf "$B"
  git clone -q "$BUILDREPO" "$B"
  git -C "$B" checkout -q "$REPO_SHA"
  # Java 8 builds with NDK r10e gcc, whose wrappers are made below; the others go through these clang wrappers.
  if [[ $V != 8 ]]; then
    sed -i 's|exec \$thecc |exec /opt/pl/openjdk/link16k $thecc |; s|exec \$thecxx |exec /opt/pl/openjdk/link16k $thecxx |' "$B"/android-wrapped-clang "$B"/android-wrapped-clang++
    chmod +x "$B"/android-wrapped-clang "$B"/android-wrapped-clang++
  fi
fi
cd "$B"
[[ $(git rev-parse HEAD) == "$REPO_SHA" ]]
[[ $V == 8 ]] || { grep -q link16k android-wrapped-clang && grep -q link16k android-wrapped-clang++; }

# The tar step clones termux-elf-cleaner's default branch unless a checkout is already there.
ELF_CLEANER_SHA=f9273bcb37bf4c187123438566657fa5ac40cd51
elf_cleaner_at_pin() {
  rm -rf termux-elf-cleaner && mkdir termux-elf-cleaner
  git -C termux-elf-cleaner init -q
  git -C termux-elf-cleaner fetch -q --depth 1 https://github.com/termux/termux-elf-cleaner "$ELF_CLEANER_SHA"
  git -C termux-elf-cleaner checkout -q FETCH_HEAD
}

export JAVA_HOME=$BOOT PATH=$BOOT/bin:$PATH CI=1 TARGET_VERSION=$V
export JDK_DEBUG_LEVEL=release

if [[ $V == 8 ]]; then
  if [[ ! -d $NDK ]]; then
    wget -q -O /work/ndk-r10e.zip https://dl.google.com/android/repository/android-ndk-r10e-linux-x86_64.zip
    echo "f692681b007071103277f6edc6f91cb5c5494a32  /work/ndk-r10e.zip" | sha1sum -c -
    unzip -q /work/ndk-r10e.zip -d /work && rm /work/ndk-r10e.zip
  fi
  export NDK
  set +u; . setdevkitpath.sh; set -u
  bash maketoolchain.sh
  for t in gcc g++; do
    real=$TOOLCHAIN/bin/$TARGET-$t
    [[ -f $real.real ]] || mv "$real" "$real.real"
    printf '#!/bin/bash\nexec /opt/pl/openjdk/link16k %s "$@"\n' "$real.real" > "$real"
    chmod +x "$real"
  done
  bash getlibs.sh
  bash buildlibs.sh
  if [[ $ARCH == aarch32 ]]; then
    # jdk8u482-ga-aarch32-20260122, the aarch32 port of the same release as the aarch64 tag.
    mkdir openjdk && git -C openjdk init -q
    git -C openjdk fetch -q --depth 1 https://github.com/openjdk/aarch32-port-jdk8u b2165a2663ca0129244559744b5bf4b57c627091
    git -C openjdk checkout -q FETCH_HEAD
  else
    git clone -q --depth 1 --branch "$JDK_TAG" "$JDK_URL" openjdk
  fi
  JDK_SHA=$(git -C openjdk rev-parse HEAD)
  bash buildjdk.sh
  bash removejdkdebuginfo.sh
  rm -rf termux-elf-cleaner
  bash tarjdk.sh
  SRC=openjdk
elif [[ $V == 25 ]]; then
  export ANDROID_NDK_ROOT=$NDK
  ln -sfn "$BOOT" jdk-24.0.2
  sed -i 's/^jobs=4$/jobs=$(nproc)/' build_jdk.sh
  if [[ $RESUME != 1 ]]; then
    bash get_libs.sh
    bash build_libs.sh
    git clone -q --depth 1 --branch "$JDK_TAG" "$JDK_URL" openjdk
    bash build_jdk.sh
  fi
  [[ $(git -C openjdk rev-parse HEAD) == "$JDK_SHA" ]]
  bash remove_jdk_debug_info.sh
  elf_cleaner_at_pin
  bash tar_jdk.sh
  SRC=openjdk
else
  export ANDROID_NDK_HOME=$NDK
  cp devkit.info.$SHORT "$NDK/toolchains/llvm/prebuilt/linux-x86_64/"
  if [[ $RESUME != 1 ]]; then
    bash 3_getlibs.sh
    bash 4_buildlibs.sh
    git clone -q --depth 1 --branch "$JDK_TAG" "$JDK_URL" openjdk-$V
    bash 6_buildjdk.sh
  fi
  [[ $(git -C openjdk-$V rev-parse HEAD) == "$JDK_SHA" ]]
  bash 7_removejdkdebuginfo.sh
  elf_cleaner_at_pin
  bash 8_tarjdk.sh
  SRC=openjdk-$V
fi

T=$(ls jre$V-*.tar.xz | head -1)
rm -rf repack && mkdir repack && tar xJf "$T" -C repack
NAME=jre$V-android-$SHORT
tar --sort=name --mtime=@0 --owner=0 --group=0 --numeric-owner -C repack -cf - . | xz -6e -T1 > "$OUT/$NAME.tar.xz"
if [[ $V == 8 ]]; then
  U=$OUT/unpack200/$([[ $ARCH == aarch64 ]] && echo arm64-v8a || echo armeabi-v7a)
  mkdir -p "$U" && cp repack/bin/unpack200 "$U/libunpack200.so"
  (cd "$U" && sha512sum libunpack200.so > libunpack200.so.sha512)
fi
(cd "$OUT" && sha512sum "$NAME.tar.xz" > "$NAME.tar.xz.sha512" && sha256sum "$NAME.tar.xz" > "$NAME.tar.xz.sha256")
mkdir -p "$OUT/licenses/openjdk-$V"
cp "$SRC/LICENSE" "$SRC/ASSEMBLY_EXCEPTION" "$OUT/licenses/openjdk-$V/" 2>/dev/null || cp "$SRC/LICENSE" "$OUT/licenses/openjdk-$V/"
echo "built $NAME from $JDK_TAG ($JDK_SHA) with build repo $REPO_SHA"
