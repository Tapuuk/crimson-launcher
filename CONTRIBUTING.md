# Contributing to Crimson Launcher

Thank you for helping improve Crimson Launcher.

## Prerequisites

Install these tools before you build the project:

- JDK 17 or newer
- `git`
- Android SDK with `platforms;android-37.2`, NDK `27.3.13750724`, and CMake `3.22.1`
- Standard Unix tools (`bash`, `patch`, `unzip`, `shasum`) for engine asset preparation

## Get the source

1. Clone the repository with submodules:

   ```sh
   git clone --recurse-submodules https://github.com/Tapuuk/crimson-launcher
   cd crimson-launcher
   ```

2. If you cloned without `--recurse-submodules`, Gradle runs `git submodule update --init --recursive` when `third_party/amethyst` or its nested submodules are missing. You can also run that command yourself.

## Local configuration

Set `ANDROID_HOME` in your environment, or create a `local.properties` file in the repository root:

```properties
sdk.dir=/path/to/Android/Sdk
msa.clientId=<optional Azure app client ID for Microsoft sign-in>
```

## Run checks

Run this command to match the CI checks locally:

```sh
./gradlew testDebugUnitTest :core:model:test assembleDebug :app:compileDebugAndroidTestKotlin lintDebug assembleRelease -PdebugSignedRelease=true
```

## Project guidelines

- **UI components:** Build screens only with shared components from `app/src/main/kotlin/com/phonelauncher/app/ui/components`. `BricksOnlyTest` enforces this rule. Take sizing tokens from `Scale.kt`. Use the system font and keep UI text minimal.
- **Mod sources:** Support Modrinth for mod and resource downloads, plus ATLauncher and Technic for modpack imports.
- **Compatibility checks:** Flag phone-specific problems such as graphics, native libraries, and desktop APIs.
- **Controller support:** Focus on built-in controller handling rather than external controller mods.
- **License:** All code is licensed under LGPL-3.0. See [COPYING.LESSER](COPYING.LESSER) and [NOTICE](NOTICE) for details.

## Pull requests

1. Keep each pull request focused on one change.
2. Run the local checks listed above before you open a pull request.
3. Add screenshots when your change updates the UI.
