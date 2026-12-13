# AGENTS.md

Starting points for an agent working in this repo:

- NyxHost is a native Android app (Kotlin + Jetpack Compose) that hosts Minecraft and
  Terraria servers on the device. Public name: NyxHost; package: `com.serverbox`.
- Read `.github/CONTRIBUTING.md` before touching build, signing or release.
  `targetSdk = 28` is deliberate and must not be raised: the Termux runtimes need
  `exec()` from the app's data directory.
- The full architecture (package tree and startup flow) is in CONTRIBUTING. The
  engines are in `docs/engines.md`. Storage, performance, theme and permissions
  are in `docs/`.
- Tests in `app/src/test/` are pure JVM, no Robolectric:
  `./gradlew :app:testDebugUnitTest`.
- The Rust core migration is finished. The final Rust/Kotlin split is recorded in
  `docs/rust-core.md`. Read it before moving code between the two sides.
- Code style: Jetpack Compose UI, no DI framework and no navigation library.
  Navigation is state-driven in `ui/AppRoot.kt`.
