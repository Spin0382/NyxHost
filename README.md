# NyxHost

An open-source Minecraft Java and Terraria server manager that runs entirely on your phone. No telemetry, no ads.

## Features

- Minecraft Java: Paper, Purpur, Folia, Vanilla, Fabric, Forge, NeoForge, Pumpkin
- Terraria
- One-tap setup of runtime and server jar
- Live console with command input
- Modrinth browser for mods, plugins and modpacks
- Per-server file manager
- Live server settings (MOTD, seed, difficulty, gamemode, port, memory)
- playit.gg tunnel
- Background service with wake lock

## Install

Grab the APK from [Releases](https://github.com/Spin0382/NyxHost/releases/latest), open it and allow installs from unknown sources. There is no Play Store build.

Requires Android 8.0+ (arm64-v8a or armeabi-v7a).

## Build

```bash
./gradlew :app:cargoBuildCore        # Rust core (.so per ABI) into jniLibs; run before assemble*
./gradlew :app:assembleDebug         # debug APK
./gradlew :app:testDebugUnitTest     # JVM-only unit tests
./gradlew :app:assembleRelease       # release, R8 + baseline profile
```

You need JDK 17+, the Android SDK (platform 34) and cargo on your PATH (the test task builds the host Rust core). The project uses AGP 8.6.1, Kotlin 2.0.21 and Gradle 8.7.

`targetSdk` stays at 28 on purpose: Android 10+ blocks `exec()` of files in the app's data directory from target 29 on, and the Termux runtimes need it, exactly like Termux itself does. Don't bump it.

More on the build, signing and the baseline profile in [CONTRIBUTING.md](.github/CONTRIBUTING.md).

## How it works

- Runtimes come from the Termux apt repository: the `Packages` index is parsed, dependencies resolved and each `.deb` extracted (ar + tar.xz/tar.gz, unpacked by the Rust core) into the app's private storage.
- Each server runs as a child process. The Rust core spawns it as a process-group leader, and stopping it signals the whole group (TERM, 5 s grace, KILL), so a Forge `run.sh` can't leave orphaned Java children behind. `OrphanTracker` also records each pid with its kernel start time, so groups left behind by a killed app are reaped on the next launch instead of holding their ports.
- The server index is written with write-then-rename and keeps a `.bak` copy; a truncated file is copied aside as `.corrupt` and recovered from the backup instead of starting with an empty list.
- Engine behaviour, storage layout, permissions and UI decisions live in [docs/](docs/), starting with [engines](docs/engines.md) and [storage](docs/storage.md).

## Privacy

- No telemetry, no ads, no accounts of its own
- No root required
- Worlds and configs stay on the device. Downloads (server jars, runtimes, Modrinth content) go to their official sources when you install something, and the playit.gg tunnel only runs when you turn it on

## Tests

Unit tests are pure JVM, no Robolectric. They cover the repository, console store, engines, process host, orphan tracking, package index and runtime installers, HTTP downloads, server downloaders, Modrinth, modpacks and playit tunnel parsing.

## Acknowledgements

- Inspired by [Anvil-MC](https://play.google.com/store/apps/details?id=com.armmc.app)
- Tunneling by [playit.gg](https://playit.gg)

## License

[MIT](LICENSE)
