# Plan: reescritura del backend en Rust (UI en Compose se conserva)

Petición: *"¿qué tal ves reescribir todo el código en Rust? (excepto la interfaz, ahí sí conservar Compose)"*

## 1. Veredicto

**Factible, pero el beneficio real es más estrecho de lo que parece.** El proyecto tiene
~13.600 LOC de Kotlin (12.055 en main + 1.538 de tests); la lógica no-UI migrable son ~4.100 LOC
en 6 paquetes (data, download, engine, model, runtime, tunnel), más 12 suites de test
JVM puro (~1.550 LOC). Lo que se queda en Kotlin (UI Compose + AppViewModel + screens,
ServerService, ModrinthIcons, MainActivity y ServerBoxApp) son ~7.900 LOC.

Rust gana claramente en un sitio: **control de procesos**. Hoy `ProcessHost` necesita un
wrapper de shell (`echo $$ > pidfile; exec …`) + caminar `/proc` para matar el árbol,
porque Android no expone `Process.pid()`. En Rust, un `pre_exec(setsid)` da un grupo de
procesos y `killpg(SIGTERM/SIGKILL)` mata el árbol completo sin `/proc`, sin pidfiles y sin
el directorio `<filesDir>/run`. Ese es el 80 % del beneficio por el 15 % del coste.

El resto (HTTP, descargas, .deb, zip, JSON, ring-buffer de consola) ya funciona bien en
Kotlin y su reescritura es trabajo de paridad, no de mejora. Se recomienda decidir entre:

- **Opción A — reescritura completa** (este plan, fases 0-8): ~6-10 sesiones de trabajo.
- **Opción B — solo `engine/` en Rust** (ProcessHost + Engines + JvmLocator): 1-2 sesiones,
  mismo win de control de procesos, cero riesgo de paridad en descargas/runtime.

## 2. Qué NO puede irse a Rust (se queda en Kotlin/Android)

| Código | Motivo |
|---|---|
| `ui/**` + `MainActivity` + `ui/theme/**` | Compose, se conserva íntegro (petición explícita) |
| `service/ServerService.kt` | Service foreground, notificación, wake lock: APIs de Android |
| `ui/AppViewModel.kt` (SAF) | `ContentResolver.openInputStream(uri)` / `OpenableColumns` |
| `download/ModrinthIcons.kt` | `BitmapFactory` + `LruCache` + `ImageBitmap` de Compose |
| `MainActivity` (permisos) | `ActivityResultContracts` |
| prefs de `setup` | `SharedPreferences` (o se mueve a un JSON gestionado por Rust, opcional) |

Rust recibe **rutas** (`filesDir/servers`, `filesDir/prefix`, `filesDir/cache`, …) pasadas
desde Kotlin en el arranque: Android sigue decidiendo el almacenamiento.

## 3. Arquitectura propuesta

```
app/ (Kotlin, Compose — sin cambios de nombres)
 └── facades Kotlin con las MISMAS firmas que hoy:
     ServerRepository, ConsoleStore, ProcessHost, Engines, RuntimeInstaller,
     TerrariaInstaller, McDownloaders, Modrinth, ModpackInstaller, PlayitManager
            │  JNI (jni crate, bindings escritos a mano)
            ▼
core/ (crate Rust, cdylib "serverbox_core")
     model · repository · console · http · downloaders · modrinth · modpack
     runtime (termux-repo, deb, elf→compile-time, terraria) · engine · tunnel
```

Claves de diseño:

- **Facades con nombres idénticos**: la UI y `AppViewModel` no cambian. El facade delega
  en `external fun`. Se puede migrar módulo a módulo manteniendo la app compilando.
- **JNI a mano, no UniFFI**: UniFFI-Kotlin exige JNA (~1,5 MB/ABI y reflexión por llamada),
  incompatible con la obsesión de tamaño del proyecto (R8 full mode). El backend JNI-only
  de UniFFI (`uniffi-bindgen-kotlin-jni`) sigue siendo experimental ("use at your own risk",
  mozilla/uniffi-rs #2911) y, además, sus funciones Java 9 exigen minSdk 28 mientras el
  proyecto usa minSdk 26. Contrato estrecho: JSON (serde,
  `rename_all = "camelCase"`) para `ServerConfig` (llamadas raras), arrays de bytes/strings
  directos para consola (camino caliente).
- **Flujos**: Rust no emite `StateFlow`. La consola ya es pull (`version()` + `snapshot()`),
  ideal para FFI: Rust hace callback *coalescido* de "cambió la versión N" y Kotlin bumpa su
  `MutableStateFlow<Long>` y lee el snapshot en el frame, igual que hoy. `running` y
  `busy` igual (callback → `MutableStateFlow<Map<String,Boolean>>`).
- **Pánico no cruza la frontera**: `catch_unwind` en todo `#[no_mangle] pub extern "C"`,
  devolviendo error tipado al facade.
- **`targetSdk = 28` se mantiene**: el motivo (exec de runtimes en el data dir) no cambia;
  Rust también hace `exec` de java/mono/pumpkin desde ahí.
- **ABI**: `arm64-v8a` + `armeabi-v7a` (+ `x86_64` solo para emulador). Hoy el proyecto no
  tiene `abiFilters` ni libs nativas, así que esto es una decisión nueva del plan, no un
  hecho actual. `Elf.aptArch` desaparece: `std::env::consts::ARCH` en tiempo de compilación,
  y cada `.so` ya es por-ABI (ojo: Elf.kt no se elimina entero, ver fase 4).

## 4. Contrato FFI (borrador)

```kotlin
// Kotlin (facade, mismo paquete com.serverbox.*)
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
    external fun consoleSnapshot(id: String): Array<ConsoleLineDto>  // primitivos planos
    external fun clearConsole(id: String)
    external fun installRuntime(kind: String, mcVersion: String, cb: ProgressListener)
    external fun installServerFlavor(flavor: String, mcVersion: String, dir: String, cb: ProgressListener)
    external fun importFromFd(id: String, relDir: String, fd: Int)   // SAF: Kotlin abre el fd
    external fun searchModrinth(query: String, type: String): String
    external fun tunnelStart(id: String, port: Int); external fun tunnelStop()
    external fun tunnelState(): String
    fun setListeners(running: RunningListener, console: ConsoleListener)  // callbacks JNI
}
```

Rust: `jni` crate, un objeto `Core` global tras `nativeInit` (`once_cell`), `tokio` runtime
multi-thread para proceso/HTTP, callbacks JNI guardando `JavaVM` + `GlobalRef`.

## 5. Fases

**Fase 0 — toolchain (1 sesión)**
NDK r26+, `cargo-ndk`, tarea Gradle `cargoBuild` → `app/src/main/jniLibs/<abi>/libserverbox_core.so`,
`ndk { abiFilters }`, `cargo test` en CI, `System.loadLibrary` en `ServerBoxApp`,
reglas R8 `-keep` para la clase JNI y los listeners, enlace con
`-Wl,-z,max-page-size=16384` (16 KB pages, a prueba de futuro).

**Fase 1 — congelar el contrato + facades (1 sesión)**
Escribir `Core.kt` y el esqueleto Rust con el contrato de arriba; los facades delegan aún en
el código Kotlin actual (modo dual). Nada visible cambia; ya hay `.so` cargando.

**Fase 2 — datos puros (1 sesión)**
`model/ServerConfig.kt` → serde (camelCase, enums idénticos, `ignoreUnknownKeys`).
`data/ServerRepository.kt` → índice JSON **byte-idéntico**, write-then-rename, `.bak`/
`.corrupt` recovery, walkdir para `dirSizeBytes`, no seguir symlinks al borrar.
`data/ConsoleStore.kt` → ring-buffer por servidor (mismos límites: 2000 líneas /
16 KB por línea / 1,5 M caracteres) con callback de versión.
`data/AddonFiles.kt`, `ui/Formatting.kt` (la parte no-Compose).
Tests: `ServerRepositoryTest`, `ConsoleStoreTest` → `#[cfg(test)]`.

**Fase 3 — red y descargas (hecha, con corte)**
`Http.kt` → kernel Rust (`native/serverbox-core/src/http.rs`, `ureq` + rustls +
webpki-roots, sin OpenSSL): mismos timeouts (20 s/120 s), User-Agent `NyxHost/0.1`,
reintento de `get`/`getBytes` (2 intentos, 250 ms, solo 5xx/429), `Range`/resume,
validación de `Content-Range`, `expectedSize` y hash (SHA-256/SHA-1/SHA-512/MD5), y
progreso por porcentaje entero. `Http.kt` queda en 40 líneas de fachada JNI.
**Los catálogos no se mueven** (`McDownloaders`, `Modrinth`, `ModpackInstaller`,
`ModrinthIcons`): son parseo de JSON y construcción de URLs sobre los bytes que ya
devuelve Rust, sin IO propio; moverlos es paridad con el riesgo nº1 del plan y sin
ganancia. Sus tests siguen verdes sin cambios.
Tests: kernel con servidor HTTP local (resume con 206, hash, truncado, skip de red),
`HttpTest` (2) contra la fachada, 19 Rust + 80 JVM.

**Fase 4 — runtimes (corte: solo la extracción de .deb)**
`DebExtractor.kt` → `native/serverbox-core/src/deb.rs`: `ar` a mano, `tar` crate,
`xz2` (liblzma estático) y `flate2`. Mapea `data/data/com.termux/files/` al prefix,
repunta los symlinks absolutos de Termux, reemplaza symlinks colgantes en vez de
fallar, y descarta cualquier entrada que escape del prefix. `DebExtractor.kt` queda
en 4 líneas; `org.tukaani:xz` pasa a `testImplementation` (los tests siguen
construyendo .deb reales).
**Se quedan en Kotlin**: `TermuxRepo` (parseo del índice apt, sin IO propio),
`TerrariaInstaller` (`java.util.zip` del stdlib, una vez por instalación, sin
dependencia que quitar), `RuntimeInstaller` (orquesta progreso, `.incomplete` y
chmod) y `Elf.kt` (lo necesitan `PlayitManager` y la validación de ELF descargados).
Tests: 3 nuevos en Rust (extracción, symlink colgante, traversal); el de `resolve`
se mudó de Kotlin a Rust.

**Fase 5 — motor (hecha: procesos; Engines/JvmLocator se quedan en Kotlin)**
`Engines.kt` (eula/properties/toml idempotentes, `LaunchSpec`),
`JvmLocator.kt`, y `ProcessHost`+`ProcessTree` **rediseñados**:
`Command::pre_exec(setsid)` → grupo de proceso; parada = `killpg(SIGTERM)`, espera 5 s,
`killpg(SIGKILL)`. Se elimina el wrapper de shell, los pidfiles y `<filesDir>/run`.
stdin con cola acotada (64) y stdout/stderr con batching (64 líneas) como hoy.
Tests: `EnginesTest` (18), `ProcessHostTest`, `ProcessTreeTest` (este desaparece).

**Fase 6 — túnel (corte: solo el parseo)**
`PlayitStatus.kt` → `native/serverbox-core/src/playit.rs`: escáner a mano (el crate
`regex` costaría ~300 KB por ABI) con las mismas reglas que la regex de Kotlin, orden
de aparición incluido, hosts excluidos y puerto opcional. Verificado con una cuenta
real en el dispositivo: la dirección pública sigue saliendo (`*.tun.ply.gg:6047`).
**`PlayitManager` se queda en Kotlin** (672 líneas): es la máquina de estados que
alimenta Compose, guarda el secreto en prefs y encadena claim/provisioning sobre un
servicio externo. No hace trabajo que Rust acelere y moverla pondría en riesgo un
túnel que funciona; la supervisión del proceso ya es Rust desde la fase 5.
`PollPolicy` también se queda: 15 líneas de aritmética, y moverla obligaría a
duplicar sus constantes en los dos lados.
Tests: 4 nuevos en Rust; `PlayitStatusTest` (4) los ejercita por JNI sin cambios.

**Fase 7 — pegamento Service/UI (1 sesión)**
`ServerService` observa el `running` de Rust; `AppViewModel` cambia solo los 3 puntos SAF
(`openFileDescriptor` → `detachFd()` → `importFromFd`); `InstallProgress` consume el
callback de progreso. El resto del ViewModel queda igual.

**Fase 8 — corte y limpieza (1 sesión)**
Borrar el código Kotlin migrado, `org.tukaani:xz` fuera, re-generar baseline profile,
medir: tamaño APK, arranque en frío (Macrobenchmark), RSS con servidor Paper arrancado.
Criterio de aceptación: paridad byte-idéntica de `servers.json`, mismos mensajes de consola,
mismos tiempos de parada, y `assembleRelease` + `testDebugUnitTest` (los que queden) en verde.

**Medido el 29/11 en el Redmi 9A (Android 10, armv7, 2 GB), release firmado por
CI, mismo equipo ocioso, mismo modo de compilación (`speed-profile`) y los dos APKs
corridos en la misma sesión:**

| Métrica | v0.1.0 (antes) | ahora |
|---|---|---|
| APK | 2,12 MB | 9,17 MB |
| Arranque en frío (`am start -W`) | 479 ms (470-480) | 479 ms (476-480) |
| PSS en reposo | 42,6-43,8 MB | 42,7-43,9 MB |

Conclusiones que se sostienen: el único coste real y medible es el APK, que crece por
`ring` (TLS), `liblzma` (xz) y el resto del árbol de `ureq`, unos 1,7-2,9 MB por ABI;
`strip` + `lto` + `codegen-units = 1` ya recortaron 617 KB. Arranque y memoria quedan
igual que antes de la migración.

Medido también: el baseline profile es neutro en este equipo (`verify` 478 ms contra
`speed-profile` 483 ms, cinco corridas cada uno) y la compilación AOT completa es
peor (557 ms). Regenerarlo sigue teniendo sentido como mantenimiento, no como mejora.

Cifras anteriores de este documento (935-986 ms y PSS 57 MB) se midieron con el
teléfono ocupado instalando runtimes y servidores, y no eran comparables.

**CPU y frames navegando** (`CpuBenchmark`: abre la app una vez y desliza 12 s sin pausa,
UiAutomator dentro del test; CPU de `/proc/<pid>/stat`, frames y jank de `gfxinfo`):

| Build | CPU de un núcleo | Frames (12,5 s) | Jank |
|---|---|---|---|
| v0.1.0 | 41,6 % y 41,4 % | 744 y 738 | 572 y 462 |
| actual | 41,2 % y 57,4 % | 767 y 758 | 198 y 0 |

Lo que se sostiene: el CPU por frame al navegar es el mismo (~41 % de un núcleo) y las dos
versiones mantienen unos 60 fps. El contador de jank no sirve para comparar: el mismo build
dio 198 y 0 en dos pasadas, así que depende de lo que la lista esté cargando en ese momento.


## 6. Riesgos

1. **Paridad de descargas** (8 sabores × versiones): el mayor riesgo. Mitigar con la fase
   dual: el facade puede elegir implementación por módulo hasta validar.
2. **JNA/UniFFI** evitado a propósito; el JNI a mano es más código pero sin dependencias.
3. **Debug** más duro: `tracing` + `liblog`/logcat desde Rust desde el día 1.
4. **Baseline profile** no cubre código Rust; el arranque en frío depende del `dlopen`,
   que es barato (mmap). Medir, no asumir.
5. **CI**: necesita NDK y cargo; añade minutos de build.
6. **Coste de mantenimiento**: cada feature futura toca dos lenguajes si toca el backend.

## 7. Esfuerzo estimado

| Pieza | Kotlin hoy | Rust estimado |
|---|---|---|
| Lógica no-UI | ~4.100 LOC (medido: 4.177) | ~5.000-6.000 LOC |
| FFI + facades | — | ~600-900 LOC |
| Tests | ~1.550 LOC (12 suites) | ~1.800 LOC (11 suites; ProcessTree desaparece) |

Total: ~6-10 sesiones de trabajo (Opción A) o ~1-2 (Opción B).

## 8. Recomendación

Si el objetivo es control de procesos, memoria y arranque: **Opción B primero**
(fase 5 aislada, detrás de facades), medir, y solo escalar a la Opción A si los números
justifican el resto. Reescribir descargas y runtime en Rust no compra nada medible hoy y
es donde vive el riesgo de regresión.
