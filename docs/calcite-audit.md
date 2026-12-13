# Ponytail audit, Super-Linter verdict and Calcite on Android

One-pass report over `master` as of 2026-12-13, written before any code changes on
this branch. The audit findings themselves were not applied here. They are numbered
so the owner can pick which ones to fix ("fix 2 and 5"). Two follow-up decisions
are recorded inline: the checksum stance (findings 2 and 3) and the deletion of
`scripts/` (finding 7), plus the contract tests added in this same branch.

**What this repo does:** a native Android app (Kotlin/Compose plus a Rust core over
JNI) that downloads Termux runtimes, installs Minecraft and Terraria servers on the
phone and runs them as supervised child processes. Assumed load throughout: one
person, one phone, a handful of servers.

## Findings

### Must fix

1. **The documented debug build does not produce a usable APK**
   (`app/build.gradle.kts`, `README.md`, `.github/CONTRIBUTING.md`).
   `jniLibs` is not in git and `assembleDebug` does not depend on `cargoBuildCore`,
   so a fresh clone builds an APK without `libserverbox_core.so` and the app crashes
   with `UnsatisfiedLinkError` when it opens the server index. CI works because
   `build.yml` runs `cargoBuildCore` before `assembleRelease`.
   Fix: document the CI order, or wire the dependency when the NDK is present.
   (The README and CONTRIBUTING now document the `cargoBuildCore` step.)

2. **The playit binaries are downloaded without a checksum** (`tunnel/PlayitManager.kt`, `download()`).
   The tunnel daemon binaries installed from GitHub releases are executed as a
   daemon, unlike Pumpkin or the Termux `.deb` files, which require a hash.
   A tampered asset or mirror would run as-is.
   Fix as originally proposed: download them through the existing verified
   `Http.downloadTo`, using the digest the GitHub API publishes for the asset.
   Owner decision below on why no hash may be pinned in code.

### Should fix

3. **The Terraria zip is installed without a checksum** (`runtime/TerrariaInstaller.kt`, `downloadZip()`).
   Only HTTPS, length and archive structure are checked, and executables come out
   of that zip to run under Mono.
   Owner decision on findings 2 and 3: do not hardcode hashes. A pinned hash breaks
   silently the day a source republishes the same file, and this project has been
   bitten by that before. Only a dynamic digest published by the source itself at
   download time is acceptable (the GitHub API digest Pumpkin already uses, the
   PaperMC API checksums). For playit the GitHub digest is viable without pinning
   anything. Where the source publishes no digest (Terraria), HTTPS plus structural
   validation stays, and the regression guard is contract tests that do not depend
   on any concrete version. Five such tests were added in this branch (version
   ordering and NeoForge prefix rules, the Terraria catalogue invariant and
   unknown-build fallback, a future-version modpack parse), and CI on this branch
   is green.

4. **`McDownloaders.cached()` runs network calls inside the lock** (`download/McDownloaders.kt`).
   The version lookup executes under `synchronized`, so one slow query (HTTP
   timeouts are 20 s/120 s) blocks every other metadata lookup and the setup wizard
   looks frozen. Compute outside the lock and re-check inside.

5. **The zip extractors do not validate canonical paths** (`download/ModpackInstaller.kt`,
   `runtime/TerrariaInstaller.kt`). Both reject `..` segments but write through
   `File(dir, relative)`, following symlinks that already exist inside the server
   directory. `AppViewModel.resolveInside` already does the canonical prefix check,
   and the Rust `.deb` extractor removes dangling symlinks instead of writing
   through them. Reuse that criterion before opening the output stream.

6. **CI actions are not pinned by SHA** (`.github/workflows/build.yml` uses mutable
   `@v4` tags) in the same job that restores the signing keystore from secrets.
   Pin each action to a full commit SHA.

7. **Lean: `scripts/` was dead code.** `scripts/mc.py` (3,604 lines) and
   `scripts/terraria_script_termux.sh` (1,952 lines) had no reference anywhere in
   the app, docs or build. They were the Termux prototypes the app replaced.
   **Deleted in this branch** (-5,556 lines), after confirming with a full-repo
   search that only this report mentioned them.

8. **Lean: `CONTRIBUTING.md` had drifted from the code.** Its package tree listed
   `engine/ProcessTree.kt`, which no longer exists, and described `DebExtractor`
   and `Http` as Kotlin implementations when both are shims over the Rust core.
   The tree, the startup flow and the test list were rewritten in this branch.

### Nice to have

9. `ServerRepository.get(id)` decodes the full JSON index on every call. Fine at
   this scale, but it is repeated work per lookup.
10. The whole `material-icons-extended` set ships for roughly 26 icons actually
    used. R8 strips the unused ones in release; debug APKs carry everything.
11. `get_bytes` in the Rust core reads the whole response into memory with no cap.
    A compromised endpoint returning gigabytes would exhaust the phone's memory.
    Cap the read.
12. `Elf.interpreter()` returns `null` for a corrupt ELF, and that reads as
    "Android-native compatible", so the failure only surfaces later as an exec error.

Left out as smaller (3): `SetupWizard.kt` and `AppViewModel.kt` are large files
with no concrete bug attached; `versionCode = 1` is hardcoded; the flavour PNG
icons ship in a single density. Ruled out on purpose: `targetSdk = 28` and the
Fabric jar without a published checksum are documented decisions in the code, not
findings.

**Verdict:** healthy where it matters most: checksums from the source in almost
every download path, safe deletion, console and editor size limits. Fix finding 1
first.
**Lean: -5,556 lines possible**, taken in this branch (finding 7). No dependency
can be removed outright; the icons set (finding 10) is a swap, not a deletion.

**Not checked:** no test or build was run locally for this report (the development
phone has no JDK, Android SDK or Rust; verification ran through GitHub Actions on
this branch instead, green). The large screens (`SetupWizard`, `AddonsScreen`,
`TunnelSheet`) were reviewed by targeted search, not line by line. `scripts/` was
only read at the header before deletion.

## Super-Linter: worth adding? Not yet

Judged against this repo, not the general case:

- Nothing lints the code today: no `.github/linters/`, no ktlint or detekt config,
  no project clippy/rustfmt config. The only automated check is `build.yml`:
  JVM tests plus Rust build plus APK assembly on every push to `master`.
- With its default (`VALIDATE_ALL_CODEBASE=true`), a first run would lint the whole
  tree: the legacy `scripts/` (now deleted), roughly 11,000 lines of Kotlin with no
  ktlint baseline, and Clippy duplicating compilation that CI already does. The
  predictable result is a long red list with no useful signal about new code.
- The real benefit (YAML/GitHub Actions, Markdown, shell) is small for a one-person
  project, and the cost is a heavy container image on every run plus version upkeep.
- Worth revisiting in a separate PR: changed files only
  (`VALIDATE_ALL_CODEBASE=false`), a bounded language set (YAML, GitHub Actions,
  Markdown, Shell), a pinned version, and only after findings 6 and 8 above are
  clean. Until then, no Super-Linter workflow ships in this branch.

## Calcite spike: what the tinuxongit binary actually is

- Upstream publishes `calcite-26.4-beta-4-linux-arm64` (41.4 MB). Its SHA-256
  (`ad66bc92…77e`) matches the digest on the GitHub release.
- The binary is a dynamically linked **glibc** ELF: interpreter
  `/lib/ld-linux-aarch64.so.1`, needing `libc.so.6`, `libm.so.6`,
  `libpthread.so.0` and `libdl.so.2`.
- Android has no such interpreter. By NyxHost's own test, `Elf.isAndroidNative()` in
  `runtime/Elf.kt`, a Linux build asking for `/lib/ld-linux*.so*` can never exec
  here. Pumpkin works because it publishes a dedicated `android-aarch64` binary.
- `--help` and the start of `--initSettings` run fine on a normal glibc Linux, which
  proves nothing about Android. First start downloads the official Minecraft 26.4
  server from Mojang (about 50 MB) and only then writes `server.properties` and
  `eula.txt`.
- Conclusion: adding Calcite today would put a loader in the list that cannot start.
  It was not implemented.

## How hard would an Android build of Calcite be?

**Medium-high complexity, and the work is the build, two dependency risks and the
upkeep. Not the server itself.** Evaluation only; none of this was built.

### What helps

- It is mostly pure Rust (tokio, rustls, serde). Cross-compiling for
  `aarch64-linux-android` with the NDK is the same pattern NyxHost already uses in
  CI for its own core (`cargoBuildCore`: NDK clang as linker/CC, plus
  `-z max-page-size=16384`).
- The GUI (eframe/winit) is an optional feature that is off by default, so a
  headless build never touches it. The server `build.rs` is a no-op outside Windows.
- `tools/vanilla.sh` (downloads the vanilla server, Vineflower and a JDK to prepare
  build data) runs on the CI host, not on the target.
- Console over stdin/stdout with `--nogui` fits `ProcessHost` as it stands, and the
  vanilla jar parsing is Rust (`calcite-java`), so no JVM is needed on device.

### Risks, in order

1. **TLS certificates.** Upstream uses ureq with `platform-verifier`, which on
   Android gets certificates through JNI/JVM. A native executable started by
   `ProcessBuilder` has no ART runtime initialised, so verification against Mojang
   and the session servers can fail. The likely fix is switching the roots to
   `webpki-roots` (Mozilla roots bundled in the binary). It is a small feature-flag
   change in the workspace, but it is the point most likely to resist a clean fix.
2. **C dependencies.** `mimalloc-sys` and `libdeflater` compile C and need the NDK
   clang as the target `CC`. Mimalloc also has to coexist with Bionic and 16 KB
   pages. There is a localised fallback: `calcite-allocator` is its own crate, so
   dropping mimalloc for the system allocator loses only the memory tuning.
3. **First start on the phone.** Downloading and parsing a roughly 50 MB vanilla
   jar inside the server directory is workable (the app already writes there), but
   the time and memory cost, and an interruption mid-download, need a real-device
   test.
4. **arm64 only.** `armeabi-v7a` stays out, the same as Pumpkin today.

### Where the binary would live, and what that obliges

Upstream publishes no Android build, so this needs a fork of `tinuxongit/calcite`
with a workflow that compiles each beta tag and uploads an `…-android-arm64` asset.
NyxHost would download from that fork, pinned by tag plus SHA-256, never from
upstream `latest`. Calcite is **AGPL-3.0**: publishing the built binary obliges
offering the corresponding source (the fork at the exact commit, plus our changes)
and keeping the license notices. That is distribution paperwork, not code, but it
is real work for every release.

### Effort by phase

- **A. Compile spike** (fork + cross-compile workflow + webpki roots + 16 KB page
  flags): a first linking binary could take half a day to two days. If anything
  breaks, it breaks in TLS or the C dependencies.
- **B. On-device smoke test** (install, first start with the Mojang download, world
  creation, a client joining, console, clean stop): hours if A is clean, days if
  runtime behaviour in TLS or mimalloc needs debugging without Java stack traces.
- **C. NyxHost integration:** small. The Pumpkin pattern already exists (a
  no-JVM flavour, a downloader with a digest, an icon, tests, docs). Hours.
- **D. Upkeep:** upstream is in beta and cuts releases every few days, each pinned
  to a Minecraft snapshot. Every bump is a rebuild and a new hash, or the app stays
  tied to an old beta.

### Alternatives, cheapest first for this repo

1. **Ask the author for an `android-arm64` build.** He already cross-compiles every
   release for three platforms, so this may be one more target in his script, if
   his dependencies allow it (the Android TLS issue would be his to solve, and it
   does not exist on his desktop builds). Cost here: one issue. Uncertainty: a
   one-person beta project that accepts no pull requests.
2. **Our own fork with CI** (phases A to D above). Full control, permanent upkeep.
3. **Run the glibc binary through a Termux loader** (ruled out by the spike):
   more fragile than compiling for Android, with the same underlying problem.

**Verdict:** not worth doing now. Leave the door open with an issue to upstream
asking for the Android target, and reevaluate when Calcite ships a stable release
or publishes Android builds.
