# Natives

Rebuilds every prebuilt native library the app and its Java runtimes ship, with 16 KB page alignment. Each script pins its upstream commit, copies the license texts to `out/licenses/`, and writes its output with `.sha512` files to `out/` (not in git).

## Requirements

- macOS or Linux with the Android SDK and NDK 27.3.13750724 and CMake 3.22.1 (`ANDROID_HOME`, default `~/Library/Android/sdk`) for the NDK builds.
- A Docker daemon that runs `linux/amd64` for the container builds. `DOCKER_CONTEXT` picks it; on Apple silicon use a colima VM started with `--vm-type vz --vz-rosetta`.
- `JOBS` caps parallel jobs (default 4).

## Build order

1. NDK builds, run on the host:
   - `mobileglues/build.sh`
   - `simplefpewrapper/build.sh`
   - `spirv-cross/build.sh`
   - `sdl/build.sh`
   - `krypton/build.sh` (Krypton Wrapper, libng_gl4es)
2. Container builds:
   - `kopper-zink/build.sh` (libEGL_mesa, libglapi, libzink_dri, libglxshim)
   - `lwjgl/build.sh 3.3.3`, `lwjgl/build.sh 3.4.1` and `lwjgl/build.sh 3.4.3` (arm64 and arm32 for 3.4.3, then `lwjgl/merge-jars.sh 3.4.3`), once per version
   - `turnip/build.sh` (Mesa Turnip, libvulkan_freedreno, arm64 only)
3. `aar/repack.py` swaps the rebuilt libraries into copies of the Amethyst AARs, writes new AARs for Krypton and Turnip, which Amethyst has no AAR for, and writes `aar/*.aar`, which the app and engine depend on.

Java runtimes are separate and are not packed into the APK: `openjdk/build.sh <8|17|21|25>` writes `out/jre<N>-android-arm64.tar.xz` with `.sha256` and `.sha512`. They use `xz -6e` (an 8 MiB dictionary, which the app has to hold on its Java heap; `RuntimePins.MAX_XZ_DICT_BYTES`). Upload a rebuilt runtime to R2 under a new object name and pin that; installed apps pin the old names, so never overwrite them. `PL_RESUME=1` reuses a finished JDK build and redoes only the packaging steps. The Java 8 build also writes `out/unpack200/arm64-v8a/libunpack200.so`; copy it to `jniLibs/arm64-v8a/`, which the engine packs in place of Amethyst's 4 KB build.

## Checks

- `tools/check-align.py <dir|.so>` and `tools/check-archive.sh <archive>` check every ELF's LOAD alignment and RELRO end against 16 KB. Each build script runs them on its output.
- `verify/run.sh [old-runtime-dir...]` builds a test app from `aar/*.aar` and `out/jre*.tar.xz` and loads every library on a 16 KB emulator (`ANDROID_SERIAL`, default `emulator-5554`). Original runtimes passed as arguments are pushed as 4 KB controls that must fail.
