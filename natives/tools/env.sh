# Sourced by the per-artifact build scripts that run on the macOS (or Linux) host with the Android NDK.
NATIVES=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
OUT=$NATIVES/out
WORK=${PL_NATIVES_WORK:-$NATIVES/.work}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
NDK_VERSION=${NDK_VERSION:-27.3.13750724}
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/$NDK_VERSION
CMAKE_DIR=$ANDROID_HOME/cmake/3.22.1/bin
case "$(uname -s)" in Darwin) HOSTTAG=darwin-x86_64 ;; *) HOSTTAG=linux-x86_64 ;; esac
TOOLBIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$HOSTTAG/bin
LINK16K="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
JOBS=${JOBS:-4}
renice -n 10 $$ >/dev/null
mkdir -p "$OUT" "$WORK"

# clone_at <url> <dir> <commit>: fetches exactly one commit.
clone_at() {
  rm -rf "$2"; mkdir -p "$2"
  git -C "$2" init -q
  git -C "$2" remote add origin "$1"
  git -C "$2" fetch -q --depth 1 origin "$3"
  git -C "$2" checkout -q FETCH_HEAD
  [[ $(git -C "$2" rev-parse HEAD) == "$3" ]]
}

# submodule_at <repo dir> <path>: checks out the submodule commit pinned by the parent tree.
submodule_at() {
  local sha url
  sha=$(git -C "$1" ls-tree HEAD "$2" | awk '{print $3}')
  url=$(git -C "$1" config -f .gitmodules --get-regexp "submodule\..*\.path" | awk -v p="$2" '$2==p{print $1}' | sed 's/\.path$/.url/')
  url=$(git -C "$1" config -f .gitmodules --get "$url")
  clone_at "$url" "$1/$2" "$sha"
}

# ndk_cmake <src> <build> <abi> [cmake args...]: configures and builds a CMake project the way AGP does for a release AAR.
ndk_cmake() {
  local src=$1 build=$2 abi=$3; shift 3
  rm -rf "$build"
  "$CMAKE_DIR/cmake" -S "$src" -B "$build" -G Ninja -DCMAKE_MAKE_PROGRAM="$CMAKE_DIR/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_NDK="$ANDROID_NDK_HOME" -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-21 \
    -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
    -DCMAKE_SHARED_LINKER_FLAGS="$LINK16K" -DCMAKE_MODULE_LINKER_FLAGS="$LINK16K" -DCMAKE_EXE_LINKER_FLAGS="$LINK16K" \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo "$@"
  "$CMAKE_DIR/cmake" --build "$build" -j "$JOBS"
}

# publish <so> <dest relative to out/>: strips like AGP and writes the sha512 next to it.
publish() {
  mkdir -p "$(dirname "$OUT/$2")"
  "$TOOLBIN/llvm-strip" --strip-unneeded -o "$OUT/$2" "$1"
  (cd "$(dirname "$OUT/$2")" && shasum -a 512 "$(basename "$2")" > "$(basename "$2").sha512")
}
