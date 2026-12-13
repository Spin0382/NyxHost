# Roadmap

What is done and what is still missing.

## Done

- Installable runtimes: OpenJDK + Mono through the Termux apt repository.
- Downloadable Minecraft and Terraria servers (official Paper API, terraria.org).
- Full Minecraft flavour set: Purpur, Vanilla, Fabric, Folia, Forge, NeoForge and
  Pumpkin, with a version picker.
- Remote play outside the local network through the playit.gg tunnel.
- Rust core (`native/serverbox-core`) for the server index, downloads, process
  supervision, .deb extraction and tunnel parsing; the rest stayed in Kotlin by
  design. See [rust-core.md](rust-core.md).

## Not yet

- Management extras: automatic world backups, a RAM/CPU monitor, autostart with the
  phone, and exporting a server folder to visible storage.

## Bugs already fixed

- **Stale state after a crash.** The JNI threads carrying output lines and exit
  reports used to die on the first callback failure, after which the app never
  learned about any exit again. The Rust side now catches panics at the JNI boundary
  (`catch_unwind` in `native/serverbox-core/src/lib.rs`), and `ProcessHost` marks the
  server stopped when the stdin pipe rejects a write.
- **The keyboard covered the console.** While the IME is visible, the header and info
  card collapse with an animation and the console takes the freed height
  (`isImeVisible` in `ServerDetailScreen.kt`).
