# Rust core

The migration is done. Rust owns the index, downloads, process supervision and
unpacking. Kotlin kept the UI, the download catalogues and everything that talks
to Android directly.

## What is in Rust

The crate lives in `native/serverbox-core` and builds `libserverbox_core.so` per ABI
(`cargoBuildCore`, see CONTRIBUTING). Kotlin reaches it through `engine/Core.kt`.

- **Server index** (`repo.rs`): the `servers.json` index with write-then-rename,
  `.bak`/`.corrupt` recovery and symlink-safe deletion. Handles are opaque per
  instance (`nativeRepoOpen` and friends); `ServerConfig` crosses as JSON.
- **HTTP and downloads** (`http.rs`): the `ureq` + rustls kernel behind `Http.kt`.
  Resumable downloads, hash and size verification, retries on 5xx/429.
- **Process supervision** (`lib.rs`): each server spawns as a process-group leader
  (`Command::process_group(0)`). Stopping sends SIGTERM to the group, waits 5 s and
  SIGKILLs it. Output lines and the exit report come back through the `Core.Listener`
  callbacks. Every JNI entry point is wrapped in `catch_unwind`, so a Rust panic
  becomes a logged error instead of a dead callback thread.
- **.deb extraction** (`deb.rs`): hand-written `ar` parsing plus `tar`/`xz2`/`flate2`,
  Termux prefix mapping, symlink repointing and traversal rejection.
- **playit URL parsing** (`playit.rs`): a hand-written scanner behind
  `nativePlayitAddress`, with the same rules as the old Kotlin regex.
- **SAF import** (`import.rs`): copies a detached file descriptor to disk, so picked
  files never pass through a Java byte buffer.
- **Model mirror** (`model.rs`): the serde form of `ServerConfig`, enums included,
  so the Rust index and the Kotlin config stay byte-compatible.

## What stayed in Kotlin, on purpose

- **UI, foreground service, `AppViewModel`:** Android APIs (Compose, notifications,
  wake lock, SAF opening). The AppViewModel still opens picked files; only the copy
  moved to Rust.
- **Engines and `JvmLocator`:** launch-spec building is plain Kotlin state
  manipulation with no IO bottleneck.
- **Console store:** already pull-based (`version()` + `snapshot()`) and cheap.
- **Download catalogues** (`McDownloaders`, `Modrinth`, `ModpackInstaller`,
  `ModrinthIcons`): JSON parsing and URL building over bytes the Rust kernel already
  returns. Moving them was parity risk with no measurable gain.
- **`RuntimeInstaller`, `TerrariaInstaller`, `TermuxRepo`:** orchestration and apt
  index parsing, each with no heavy IO of its own.
- **`PlayitManager` and `PollPolicy`:** a working state machine over an external
  service, kept out of the migration to avoid breaking the tunnel. Process
  supervision underneath it is Rust.
- **`Elf.kt`:** still validates downloaded binaries and the installed prefix at
  runtime (ABI and dynamic loader checks).

## Cost, as measured at migration time

Measured on the Redmi 9A (Android 10, armv7, 2 GB) on 29/11, same session, both
APKs: the APK grew from 2.12 MB to 9.17 MB (TLS `ring`, static liblzma and the rest
of the `ureq` tree, roughly 1.7-2.9 MB per ABI, partly offset by `strip` + `lto`).
Cold start (479 ms) and idle PSS (about 43 MB) did not move, and navigating costs
the same CPU per frame (about 41% of one core, around 60 fps) before and after.
The win was process control: one `killpg` stops a whole `run.sh` tree, with no
shell wrapper, pidfiles or `/proc` walks.
