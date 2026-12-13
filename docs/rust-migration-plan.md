# Plan: rewriting the backend in Rust (the Compose UI stays)

Original request: *"¿qué tal ves reescribir todo el código en Rust? (excepto la interfaz, ahí sí conservar Compose)"*

Status today: the cut-down path described in section 5 won. Phases 3 to 6 landed
with the cuts noted there. The download catalogues, `Engines`, `JvmLocator`,
`ConsoleStore`, `RuntimeInstaller`, `TerrariaInstaller` and most of the tunnel
manager stayed in Kotlin. What follows is the plan as written, with the shipped
status marked per phase.

## 1. Verdict

**Feasible, but the real benefit is narrower than it looks.** When this plan was
written, the project had about 13,600 lines of Kotlin (12,055 in main plus 1,538 in
tests). The migratable non-UI logic was roughly 4,100 lines across 6 packages (data,
download, engine, model, runtime, tunnel), plus 12 pure-JVM test suites (about 1,550
lines). What stays in Kotlin (Compose UI + AppViewModel + screens, ServerService,
ModrinthIcons, MainActivity and ServerBoxApp) was about 7,900 lines.

Rust clearly wins in one place: **process control**. At the time, `ProcessHost`
needed a shell wrapper (`echo $$ > pidfile; exec …`) plus a walk over `/proc` to kill
the tree, because Android does not expose `Process.pid()`. In Rust, a
`pre_exec(setsid)` gives a process group and `killpg(SIGTERM/SIGKILL)` kills the
whole tree with no `/proc`, no pidfiles and no `<filesDir>/run` directory. That was
80% of the benefit for 15% of the cost, and section 5 shows it is what actually
shipped.

The rest (HTTP, downloads, .deb unpacking, zip, JSON, the console ring buffer)
already worked well in Kotlin, so rewriting it was parity work rather than an
improvement. The plan weighed two options:

- **Option A, full rewrite** (this plan, phases 0-8): about 6-10 work sessions.
- **Option B, `engine/` only in Rust** (ProcessHost + Engines + JvmLocator): 1-2
  sessions, same process-control win, no parity risk in downloads or runtime.

## 2. What cannot move to Rust (stays in Kotlin/Android)

| Code | Reason |
|---|---|
| `ui/**` + `MainActivity` + `ui/theme/**` | Compose, kept whole (explicit request) |
| `service/ServerService.kt` | Foreground service, notification, wake lock: Android APIs |
| `ui/AppViewModel.kt` (SAF) | `ContentResolver.openFileDescriptor(uri)` / `OpenableColumns`; the copy itself moved to Rust (`importFromFd`) |
| `download/ModrinthIcons.kt` | `BitmapFactory` + `LruCache` + Compose `ImageBitmap` |
| `MainActivity` (permissions) | `ActivityResultContracts` |
| `setup` prefs | `SharedPreferences` (or a Rust-managed JSON, optional) |

Rust receives **paths** (`filesDir/servers`, `filesDir/prefix`, `filesDir/cache`, …)
passed from Kotlin at startup. Android still owns storage.

## 3. Proposed architecture

```
app/ (Kotlin, Compose, names unchanged)
 └── Kotlin facades with the SAME signatures as before:
     ServerRepository, ConsoleStore, ProcessHost, Engines, RuntimeInstaller,
     TerrariaInstaller, McDownloaders, Modrinth, ModpackInstaller, PlayitManager
            │  JNI (jni crate, hand-written bindings)
            ▼
core/ (Rust crate, cdylib "serverbox_core")
     model · repository · console · http · downloaders · modrinth · modpack
     runtime (termux-repo, deb, elf→compile-time, terraria) · engine · tunnel
```

Design points from the plan:

- **Facades with identical names**: the UI and `AppViewModel` do not change. A facade
  delegates to an `external fun`, so modules can migrate one by one while the app
  keeps compiling.
- **Hand-written JNI, not UniFFI**: UniFFI-Kotlin requires JNA (about 1.5 MB per
  ABI, reflection per call), which fights the project's size obsession (R8 full
  mode). UniFFI's JNI-only Kotlin backend was still experimental at the time
  ("use at your own risk", mozilla/uniffi-rs #2911), and its Java 9 functions
  require minSdk 28 while the project uses minSdk 26. Narrow contract instead:
  JSON (`serde`, `rename_all = "camelCase"`) for `ServerConfig` (rare calls),
  direct byte/string arrays for the console (hot path).
- **Flows**: Rust does not emit `StateFlow`. The console was already pull-based
  (`version()` + `snapshot()`), which suits FFI well: Rust reports coalesced line
  batches through a listener callback, and Kotlin mirrors them into its own maps
  and state flows. That is how `ProcessHost` works today.
- **Panics do not cross the boundary**: `catch_unwind` at every
  `#[no_mangle] pub extern "C"` entry point, returning a typed error to the facade.
- **`targetSdk = 28` stays**: the reason (exec of runtimes from the data dir) does
  not change. Rust also execs java/mono/pumpkin from there.
- **ABI**: `arm64-v8a` + `armeabi-v7a` (plus `x86_64` for the emulator only). At
  plan time the project had no `abiFilters` and no native libs, so this was a new
  decision, not an existing fact. `Elf.aptArch` would disappear in favour of
  `std::env::consts::ARCH` at compile time, with one `.so` per ABI (note: `Elf.kt`
  was not deleted whole, see phase 4).

## 4. FFI contract (draft as proposed)

```kotlin
// Kotlin (facade, same com.serverbox.* packages)
object Core {
    @JvmStatic private external fun nativeInit(serversDir: String, prefixDir: String,
        cacheDir: String, runDir: String, playitDir: String)
    external fun listServers(): String            // JSON List<ServerConfig>
    external fun stageSave(json: String); external fun flush()
    external fun deleteServer(id: String)
    external fun startServer(json: String, javaPath: String?): Boolean
    external fun stopServer(id: String); external fun stopAll()
    external fun runningIds(): Array<String>
    external fun sendCommand(id: String, cmd: String)
    external fun consoleVersion(id: String): Long
    external fun consoleSnapshot(id: String): Array<ConsoleLineDto>  // flat primitives
    external fun clearConsole(id: String)
    external fun installRuntime(kind: String, mcVersion: String, cb: ProgressListener)
    external fun installServerFlavor(flavor: String, mcVersion: String, dir: String, cb: ProgressListener)
    external fun importFromFd(id: String, relDir: String, fd: Int)   // SAF: Kotlin opens the fd
    external fun searchModrinth(query: String, type: String): String
    external fun tunnelStart(id: String, port: Int); external fun tunnelStop()
    external fun tunnelState(): String
    fun setListeners(running: RunningListener, console: ConsoleListener)  // JNI callbacks
}
```

The shipped `Core` (`engine/Core.kt`) differs from this draft in shape, though not
in spirit: opaque per-instance repo handles (`nativeRepoOpen`/`List`/`StageSave`/
`Flush`/`Delete`), `nativeStart(argv, workDir, env)` returning a pid with a
`Listener` for output lines and exit, `nativeWriteStdin`, `nativeStop`,
`nativeHttpGet`/`GetBytes`/`Download` with a progress callback,
`nativeDebExtract`, `nativePlayitAddress` and `nativeImportFd`. There is no global
`nativeInit`, no console snapshot API (the Kotlin `ConsoleStore` stayed) and no
process or tunnel management in Rust beyond the pieces listed in section 5.

Rust side as planned: the `jni` crate, a global `Core` object behind `nativeInit`
(`once_cell`), a multi-thread `tokio` runtime for process/HTTP, and JNI callbacks
keeping `JavaVM` + `GlobalRef`. In the shipped core, the process spawn and HTTP
work run on plain Rust threads instead.

## 5. Phases

**Phase 0, toolchain (1 session, done)**
NDK r26+, `cargo-ndk` was considered but the build ended up driving `cargo` directly
from Gradle tasks (`buildCoreHostLib` for the host lib used by JVM tests,
`cargoBuildCore` for the per-ABI `.so` files in `jniLibs`), with
`-Wl,-z,max-page-size=16384` (16 KB pages). CI installs the pinned NDK and the three
Rust Android targets, then runs tests, `cargoBuildCore` and both assemble tasks.
R8 keep rules for the JNI class and listeners live in `app/proguard-rules.pro`.

**Phase 1, freeze the contract + facades (1 session, done)**
`Core.kt` and the Rust skeleton landed with the shipped API described above. Facades
kept their signatures, so the UI did not change.

**Phase 2, pure data (done, except the console)**
`model/ServerConfig.kt` gained its serde mirror in `native/serverbox-core/src/model.rs`
(same enum names, `ignoreUnknownKeys` on the Kotlin side).
`data/ServerRepository.kt` became a facade over the Rust JSON index: byte-identical
format, write-then-rename, `.bak`/`.corrupt` recovery, symlink-safe directory
deletion. `data/ConsoleStore.kt` did **not** move: it stayed a Kotlin ring buffer
(same limits: 2000 lines / 16 KB per line / 1.5M chars, pull-based `version()` +
`snapshot()`). `data/AddonFiles.kt` and the non-Compose part of `ui/Formatting.kt`
also stayed Kotlin. Tests: `ServerRepositoryTest` and `ConsoleStoreTest` still run
on the JVM against the facades.

**Phase 3, network and downloads (done, with a cut)**
`Http.kt` became a facade over a Rust kernel (`native/serverbox-core/src/http.rs`,
`ureq` + rustls + webpki roots, no OpenSSL): same timeouts (20 s connect / 120 s
read), User-Agent `NyxHost/0.1`, retry of `get`/`getBytes` (2 attempts, 250 ms, only
5xx/429), `Range` resume, `Content-Range` validation, `expectedSize` and hash checks
(SHA-256/SHA-1/SHA-512/MD5), and integer-percent progress. The current `Http.kt`
facade is 34 lines.
**The catalogues did not move** (`McDownloaders`, `Modrinth`, `ModpackInstaller`,
`ModrinthIcons`). They parse JSON and build URLs over the bytes Rust already
returns, with no IO of their own. Moving them would be parity work carrying the
plan's top risk, for no gain. Their tests stayed green unchanged.
Tests: the Rust kernel has its own suite (resume with 206, hash, truncation,
network-skip cases in `http.rs`), `HttpTest` covers the facade, and the catalogue
tests stayed on the JVM.

**Phase 4, runtimes (cut: .deb extraction only)**
`DebExtractor.kt` became a shim over `native/serverbox-core/src/deb.rs`: hand-written
`ar` parsing, the `tar` crate, `xz2` (static liblzma) and `flate2`. It maps
`data/data/com.termux/files/` onto the prefix, repoints absolute Termux symlinks,
replaces dangling symlinks instead of failing, and drops any entry that escapes the
prefix. `DebExtractor.kt` is 11 lines today. `org.tukaani:xz` moved to
`testImplementation`, because only the tests still build synthetic `.deb` files.
**Stayed in Kotlin**: `TermuxRepo` (apt index parsing, no IO of its own),
`TerrariaInstaller` (`java.util.zip` from the standard library, once per install),
`RuntimeInstaller` (progress orchestration, `.incomplete` marker, chmod) and
`Elf.kt` (still needed by `PlayitManager` and by ELF validation of downloaded
binaries).
Tests: three new Rust tests (extraction, dangling symlink, path traversal). The
`resolve` path test moved from Kotlin to Rust with the code.

**Phase 5, engine (done: processes; Engines/JvmLocator stayed in Kotlin)**
`Engines.kt` (idempotent eula/properties/toml writes, `LaunchSpec`) and
`JvmLocator.kt` stayed Kotlin. `ProcessHost` was redesigned around the Rust core:
`setsid` process group at spawn, stop is `killpg(SIGTERM)`, 5 s grace, then
`killpg(SIGKILL)`. The shell wrapper, pidfiles and `<filesDir>/run` are gone, and
`ProcessTree.kt` was deleted. It is replaced by `OrphanTracker` (pid + kernel start
time in `<filesDir>/run.pids`, reaped once at startup). Stdin keeps a bounded queue
(64 commands); stdout/stderr arrive batched through the listener callback.
Tests: `EnginesTest`, `ProcessHostTest` and `OrphanTrackerTest`. There is no
`ProcessTreeTest` anymore because there is no `ProcessTree`.

**Phase 6, tunnel (cut: parsing only)**
`PlayitStatus.kt` became a facade over `native/serverbox-core/src/playit.rs`: a
hand-written scanner (the `regex` crate would cost about 300 KB per ABI) with the
same rules as the old Kotlin regex, occurrence order included, excluded hosts and
optional port. Verified with a real account on the device: the public address
still comes out (`*.tun.ply.gg:6047`).
**`PlayitManager` stayed in Kotlin** (672 lines). It is the state machine that feeds
Compose, keeps its secret in prefs and chains claim/provisioning over an external
service. Nothing in it is sped up by Rust, and moving it would put a working tunnel
at risk. Process supervision has been Rust since phase 5.
`PollPolicy` also stayed: 15 lines of arithmetic, and moving it would duplicate its
constants on both sides.
Tests: four new Rust cases; `PlayitStatusTest` exercises them through JNI unchanged.

**Phase 7, Service/UI glue (partially done)**
`ServerService` still observes the Kotlin `ProcessHost` running state, not Rust
directly. `AppViewModel` changed at the SAF point only: it opens the descriptor,
detaches the fd and hands it to `nativeImportFd`, so the copy runs in the Rust core
(`native/serverbox-core/src/import.rs`) and bytes never touch a Java buffer. Download
progress already arrives through the Rust progress callback (`Core.Progress`).
The rest of the ViewModel is unchanged.

**Phase 8, cut and cleanup (partially done; measurements below)**
Migrated Kotlin code was deleted module by module as each phase landed, `xz` is
test-only, and `ProcessTree` is gone. Regenerating the baseline profile and measuring
APK size, cold start (Macrobenchmark) and RSS with a Paper server running remains
worth doing whenever the native core changes size. Acceptance criteria from the
plan: byte-identical `servers.json`, same console messages, same stop times, and
`assembleRelease` + `testDebugUnitTest` green.

**Measured on 29/11 on the Redmi 9A (Android 10, armv7, 2 GB), CI-signed release,
same idle device, same compile mode (`speed-profile`), both APKs run in the same
session:**

| Metric | v0.1.0 (before) | now |
|---|---|---|
| APK | 2.12 MB | 9.17 MB |
| Cold start (`am start -W`) | 479 ms (470-480) | 479 ms (476-480) |
| Idle PSS | 42.6-43.8 MB | 42.7-43.9 MB |

What held up: the only real, measurable cost is the APK, which grows because of
`ring` (TLS), `liblzma` (xz) and the rest of the `ureq` tree, roughly 1.7-2.9 MB per
ABI. `strip` + `lto` + `codegen-units = 1` already cut 617 KB. Startup and memory
stayed the same as before the migration.

Also measured: the baseline profile is neutral on this device (`verify` 478 ms vs
`speed-profile` 483 ms, five runs each), and a full AOT compile is worse (557 ms).
Regenerating it is maintenance, not an improvement.

Earlier figures in this document (935-986 ms and 57 MB PSS) were measured with the
phone busy installing runtimes and servers, so they were not comparable.

**CPU and frames while navigating** (`CpuBenchmark`: opens the app once and scrolls
for 12 s without pause, UiAutomator inside the test; CPU from `/proc/<pid>/stat`,
frames and jank from `gfxinfo`):

| Build | CPU of one core | Frames (12.5 s) | Jank |
|---|---|---|---|
| v0.1.0 | 41.6% and 41.4% | 744 and 738 | 572 and 462 |
| current | 41.2% and 57.4% | 767 and 758 | 198 and 0 |

What held up: CPU per frame while navigating is the same (about 41% of one core) and
both versions hold about 60 fps. The jank counter is useless for comparison: the
same build read 198 and 0 on two passes, so it depends on whatever the list happens
to be loading at the time.

## 6. Risks

1. **Download parity** (8 flavours x versions): the biggest risk. Mitigation in the
   plan was the dual phase, with facades able to pick an implementation per module.
2. **JNA/UniFFI** avoided on purpose. Hand-written JNI is more code, with no extra
   dependencies.
3. **Debugging** gets harder: `tracing` + `liblog`/logcat from Rust from day one.
4. The **baseline profile** does not cover Rust code. Cold start depends on the
   `dlopen`, which is cheap (mmap). Measure, do not assume.
5. **CI** needs the NDK and cargo, which adds build minutes.
6. **Maintenance cost**: every future feature that touches the backend touches two
   languages.

## 7. Estimated effort (as written, before the cuts)

| Piece | Kotlin at the time | Estimated Rust |
|---|---|---|
| Non-UI logic | ~4,100 LOC (measured: 4,177) | ~5,000-6,000 LOC |
| FFI + facades | | ~600-900 LOC |
| Tests | ~1,550 LOC (12 suites) | ~1,800 LOC (11 suites; ProcessTree disappears) |

Total: about 6-10 work sessions (Option A) or 1-2 (Option B).

## 8. Recommendation

If the goal is process control, memory and startup: **Option B first** (phase 5
isolated, behind facades), measure, and scale to Option A only if the numbers justify
the rest. Rewriting downloads and runtime in Rust buys nothing measurable today, and
that is where the regression risk lives.

That is, in effect, what happened: phases 3 to 6 landed with cuts, `engine/`
processes moved first, and the catalogues stayed put.
