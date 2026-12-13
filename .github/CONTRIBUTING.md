# Contributing to NyxHost

This document collects what an agent or contributor needs to build, test and
understand the project. What players see is in the README. The technical detail
lives here and in `docs/`.

## Build

```bash
./gradlew :app:cargoBuildCore        # Rust core (.so per ABI) into app/src/main/jniLibs/
./gradlew :app:assembleDebug         # debug APK in app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest     # unit tests (pure JVM)
./gradlew :app:assembleRelease       # release with R8 and embedded baseline profile
```

Run `cargoBuildCore` before `assemble*`: the `.so` files it copies into `jniLibs`
are not committed to git, so an APK built without that step has no native core and
crashes on first use. CI runs the tasks in that order. `testDebugUnitTest` does not
need the manual step because it depends on `buildCoreHostLib`, which builds the host
Rust library, but it does need cargo on your PATH.

Requirements: JDK 17+, Android SDK (platform 34), cargo. AGP 8.6.1, Kotlin 2.0.21,
Gradle 8.7.

`targetSdk = 28` is deliberate and must not be raised. Android 10+ blocks `exec()` of
files in the app's writable data directory from target 29 on, and running the Termux
runtimes needs it, exactly like Termux itself, which also pins 28. The app is not
published to Play, so `ExpiredTargetSdkVersion` is the only lint check disabled.

Custom signing comes from `keystore.properties` (git-ignored). While that file is
absent or lacks a password or alias, debug and release use the debug keystore, so test
APKs share the signature of the installed dev build and nothing has to be uninstalled.

The `:baselineprofile` module generates the profile with Macrobenchmark against a
connected device (`./gradlew :baselineprofile:generateBaselineProfile`). The app
depends on it through `baselineProfile(project(":baselineprofile"))`, and
`profileinstaller` applies the profile after each update.

## Architecture

```
app/src/main/java/com/serverbox/
├── ServerBoxApp.kt              # service locator: repository, console, ProcessHost, installers
├── MainActivity.kt              # the only Activity (Compose)
├── model/ServerConfig.kt        # GameType, ServerFlavor and the serializable config
├── data/
│   ├── ServerRepository.kt      # facade over the Rust server index: one folder per server
│   ├── ConsoleStore.kt          # ring-buffered console output per server
│   └── AddonFiles.kt            # mod/plugin paths per flavour
├── engine/
│   ├── Core.kt                  # JNI boundary with libserverbox_core (Rust)
│   ├── Engines.kt               # prepares eula/properties/toml and builds the launch command
│   ├── JvmLocator.kt            # locates the embedded JRE for Minecraft
│   ├── OrphanTracker.kt         # reaps process groups left behind by a killed app
│   └── ProcessHost.kt           # starts/stops servers and mirrors their state to the UI
├── runtime/
│   ├── TermuxRepo.kt            # the `Packages` index of the Termux apt repository
│   ├── DebExtractor.kt          # shim: .deb unpacking lives in the Rust core
│   ├── Elf.kt                   # ELF header checks: ABI and dynamic loader of a binary
│   ├── RuntimeInstaller.kt      # headless OpenJDK + Mono in <filesDir>/prefix
│   └── TerrariaInstaller.kt     # official terraria.org zip
├── download/
│   ├── Http.kt                  # facade over the Rust HTTP/download kernel
│   ├── McDownloaders.kt         # Paper, Purpur, Folia, Vanilla, Fabric, Forge, NeoForge, Pumpkin
│   ├── Modrinth.kt              # search and versions (api.modrinth.com/v2)
│   ├── ModrinthIcons.kt         # LRU + disk cache for icons
│   └── ModpackInstaller.kt      # .mrpack modpacks
├── tunnel/
│   ├── PlayitManager.kt         # playit binary, tunnel, restart and public address
│   ├── PlayitStatus.kt          # parses the URL playit prints
│   └── PollPolicy.kt            # address polling backoff
├── service/ServerService.kt     # foreground service + notification + wake lock
└── ui/
    ├── AppRoot.kt               # state-driven navigation
    ├── AppViewModel.kt          # the app's single AndroidViewModel
    ├── theme/{Theme,Motion,Glow}.kt
    ├── ServerListScreen.kt      # home: cards + wizard entry point
    ├── ServerDetailScreen.kt    # console + start/stop
    ├── ServerSettingsScreen.kt  # ServerConfig editing
    ├── SetupWizard.kt           # three-step setup wizard
    ├── AddonsScreen.kt          # mods/plugins for a server
    ├── ModrinthPicker.kt        # Modrinth search
    ├── FileManagerScreen.kt     # file manager
    ├── TunnelSheet.kt           # playit.gg
    ├── InstallProgress.kt       # download/install progress
    └── FlavorUi.kt / DropdownField.kt / Formatting.kt / Clipboard.kt
```

The Rust core lives in `native/serverbox-core` and is built with cargo. Kotlin keeps
the facades (`Core`, `ServerRepository`, `Http`, `DebExtractor`) and all UI-facing
logic. See `docs/rust-migration-plan.md` for what moved and what stayed, and why.

Startup flow:

```
UI ──startForegroundService──▶ ServerService
                                  ├─ Engines.prepare()   (eula.txt, server.properties, pumpkin.toml)
                                  ├─ Engines.build()     (command + working dir + env)
                                  ├─ ProcessHost.start() ──▶ Core.nativeStart()
                                  │     Rust spawns the child as a process-group leader,
                                  │     pumps stdout/stderr and reports the exit
                                  └─ startForeground()   (notification + wake lock)

ProcessHost ◀──output lines── Core ──▶ ConsoleStore ──StateFlow──▶ console on screen
ProcessHost ──stop──▶ Core.nativeStop()   (TERM to the group, 5 s grace, KILL)
```

## Tests

`app/src/test/` is pure JVM, no Robolectric or instrumentation. The test files are
`EnginesTest`, `ServerRepositoryTest`, `ConsoleStoreTest`, `HttpTest`,
`McDownloadersTest`, `ModrinthTest`, `ModpackInstallerTest`, `ProcessHostTest`,
`ImportFdTest`, `OrphanTrackerTest`, `RuntimeTest` (package index, ELF, deb
extraction, Terraria installer and Java runtime selection), `PlayitStatusTest` and
`PollPolicyTest`.

## Release

The APK is published in GitHub Releases, not committed to git. To install the latest
release on a connected device:

```bash
# Download the latest APK and install it over adb
curl -sL -o NyxHost.apk https://github.com/Spin0382/NyxHost/releases/latest/download/NyxHost.apk
adb install NyxHost.apk
```
