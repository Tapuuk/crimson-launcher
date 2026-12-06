<p align="center">
  <img src="assets/banner.svg" alt="Crimson Launcher" width="100%">
</p>

<p align="center">
  <a href="../../releases"><img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat" alt="Android 8.0+"></a>
  <img src="https://img.shields.io/badge/mods-Modrinth-1bd96a?style=flat" alt="Modrinth">
  <a href="COPYING.LESSER"><img src="https://img.shields.io/badge/license-LGPL--3.0-007ec6?style=flat" alt="LGPL-3.0"></a>
</p>

Crimson Launcher installs and runs Minecraft: Java Edition on a phone. It picks settings for each device, checks mods before they install, explains crashes in plain words, and keeps detailed performance logs on the phone.

<table>
  <tr>
    <td><img src="assets/screenshots/home.jpg" alt="Home screen with customized instances"></td>
    <td><img src="assets/screenshots/customize.jpg" alt="Instance icon and frame picker"></td>
    <td><img src="assets/screenshots/review.jpg" alt="Modpack compatibility review"></td>
    <td><img src="assets/screenshots/mods.jpg" alt="Installed mods list with icons and warnings"></td>
  </tr>
</table>

<p align="center">
  <img src="assets/screenshots/ingame.jpg" alt="In-game touch controls" width="100%">
</p>

## Features

- Instances with groups, custom icons and frames, copy, export to `.mrpack` and Prism zip
- Fabric, Forge, NeoForge and Quilt, with the loader version you pick
- Mods, resource packs, shader packs and modpacks from Modrinth, ATLauncher and Technic
- Compatibility checks for phone problems: graphics, natives and desktop-only APIs
- Phone-safe mode: after a failed launch it reads the log, turns off the mod that broke it and tries again
- Touch controls modelled on Bedrock's crosshair mode, plus built-in controller support
- Microsoft sign-in, with offline players once an account that owns the game is signed in
- 17 languages

## Install

Download the latest APK from [Releases](../../releases) and open it. The launcher updates itself after that.

## Build

Needs JDK 17+, git and the Android SDK (`sdk.dir` in `local.properties`, or `ANDROID_HOME`) with NDK 27.3.13750724 and CMake 3.22.1.

```sh
git clone https://github.com/Tapuuk/crimson-launcher
cd crimson-launcher
./gradlew assembleDebug
```

Gradle runs `git submodule update --init --recursive` itself when `third_party/amethyst` or its nested submodules are missing. If that fails (no git, no network), it stops with that command in the error so you can run it by hand.

Optional keys in `local.properties`:

```properties
msa.clientId=<Azure app client ID for Microsoft sign-in>
```

## License

LGPLv3. Built on PojavLauncher and Amethyst; see [NOTICE](NOTICE) for the full list.
