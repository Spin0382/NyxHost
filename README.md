# NyxHost

An open-source Minecraft Java and Terraria server manager that runs entirely on your phone. No telemetry, no ads.

<p align="center"><img src="docs/img/pantalla-principal.jpg" alt="NyxHost home screen with a Terraria server and the playit tunnel panel" width="300"></p>

## Features

- 8 Minecraft server flavors: Paper, Purpur, Folia, Vanilla, Fabric, Forge, NeoForge and Pumpkin (native, no JVM needed)
- Terraria servers from the official terraria.org builds, running over Mono
- One-tap setup: OpenJDK and Mono are pulled from the Termux apt repo and the server jar from its official source, no Termux app required
- Live console with command input, 2,000 lines and 1.5M characters kept per server
- Mods, plugins and modpacks from Modrinth, or manual .jar/.zip import through SAF
- Per-server file manager: create, rename, upload, download
- Live settings: MOTD, seed, difficulty, gamemode, player slots, port, memory, online-mode
- playit.gg tunnel built in, so friends can join from outside your LAN without port forwarding
- Foreground service with notification and wake lock keeps servers alive in the background

## Install

Grab the APK from [Releases](https://github.com/Spin0382/NyxHost/releases/latest), open it and allow installs from unknown sources. There is no Play Store build.

Requires Android 8.0+ (arm64-v8a or armeabi-v7a).

## Build

```bash
./gradlew :app:assembleDebug        # debug APK
./gradlew :app:testDebugUnitTest    # JVM-only unit tests
./gradlew :app:assembleRelease      # release, R8 + baseline profile
```

You need JDK 17+ and the Android SDK (platform 34). The project uses AGP 8.6.1, Kotlin 2.0.21 and Gradle 8.7.

`targetSdk` stays at 28 on purpose: Android 10+ blocks `exec()` of files in the app's data directory from target 29 on, and the Termux runtimes need it, exactly like Termux itself does. Don't bump it.

More on the build, signing and the baseline profile in [CONTRIBUTING.md](.github/CONTRIBUTING.md).

## How it works

- Runtimes come from the Termux apt repository: the `Packages` index is parsed, dependencies resolved and each `.deb` extracted (ar + tar.xz) into the app's private storage.
- Each server runs as a child process. A shell wrapper writes the PID before exec, and the whole process tree is walked through `/proc` and signalled on stop, so a Forge `run.sh` can't leave orphaned Java children behind.
- The server index is written with write-then-rename and keeps a `.bak` copy; a truncated file is recovered from it instead of starting with an empty list.
- Details per engine, storage layout and UI decisions live in [docs/](docs/).

## Privacy

- No telemetry, no ads, no accounts
- No root required
- Worlds and configs never leave the device; the only external service is the optional playit.gg tunnel, and only when you turn it on

## Tests

Unit tests are pure JVM, no Robolectric: repository, console store, engines, process host, runtime installer, HTTP, downloaders, Modrinth, modpacks and tunnel parsing.

## Acknowledgements

- Inspired by [Anvil-MC](https://play.google.com/store/apps/details?id=com.armmc.app)
- Tunneling by [playit.gg](https://playit.gg)

## License

[MIT](LICENSE)
