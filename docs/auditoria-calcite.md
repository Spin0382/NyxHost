# Auditoría (ponytail), Super-Linter y viabilidad de Calcite en Android

Informe de una sola pasada sobre `master` a 2026-12-13, antes de tocar código.
Las recomendaciones de la auditoría **no** se aplicaron en esta rama: son
hallazgos numerados para que el dueño elija cuáles arreglar (`arreglá el 2 y el 5`).

**Qué hace este repo:** app Android (Kotlin/Compose + core Rust por JNI) que
descarga runtimes de Termux, instala servidores de Minecraft y Terraria en el
teléfono y los corre como procesos hijo supervisados. Carga asumida en toda la
auditoría: una persona, un teléfono, pocos servidores.

## Hallazgos

### Must fix

1. **El build debug documentado no produce una APK usable**
   (`app/build.gradle.kts:139-166`, `README.md`, `.github/CONTRIBUTING.md`).
   - **Problema:** `jniLibs` no está en git y `assembleDebug` no depende de
     `cargoBuildCore`, así que un clon fresco genera un APK sin
     `libserverbox_core.so` y la app revienta (`UnsatisfiedLinkError`) al abrir
     el índice de servidores. CI sí funciona porque corre `cargoBuildCore`
     antes que `assembleRelease` en `build.yml`.
   - **Fix:** documentar el orden de CI en CONTRIBUTING, o cablear
     `assemble*` a `cargoBuildCore` cuando el NDK está presente.

2. **Los binarios de playit se descargan sin checksum** (`tunnel/PlayitManager.kt`).
   - **Problema:** `installFromGithub()` baja ejecutables que después corren
     como daemon, a diferencia de Pumpkin o de los `.deb` de Termux, que exigen
     SHA-256. Un asset o espejo alterado se ejecuta tal cual.
   - **Fix:** bajarlos con el mismo `Http.downloadTo` que ya verifica hash y
     tamaño, usando el digest que publica la API de releases.

### Should fix

3. **El zip de Terraria se instala sin checksum** (`runtime/TerrariaInstaller.kt`).
   Solo hay HTTPS y chequeo de longitud/estructura, y de ahí salen ejecutables
   que corren con Mono. Fijar el SHA-256 de cada build publicado y verificarlo.

> **Decisión del dueño (2026-12-13) sobre los hallazgos 2 y 3:** no fijar hashes
> en el código. Un hash hardcodeado se rompe en silencio el día que la fuente
> publica un reemplazo del mismo archivo, y el historial del proyecto ya sufrió
> ese problema. Solo se acepta un digest **dinámico** publicado por la propia
> fuente en tiempo de descarga — como el digest de la API de GitHub que ya usa
> Pumpkin o los checksums de la API de PaperMC; para playit el digest de la API
> de GitHub sí es viable sin hardcodear nada. Donde la fuente no publica digest
> (Terraria), quedan HTTPS + validación estructural, y la
> protección contra regresiones son tests de contrato que no dependen de
> ninguna versión concreta (ver los tests añadidos en esta misma rama).

4. **`McDownloaders.cached()` hace red dentro del lock** (`download/McDownloaders.kt:35`).
   El bloque que busca versiones corre bajo `synchronized`, así que una
   consulta lenta (timeout de HTTP: 120 s) bloquea todas las demás y el
   asistente parece colgado. Calcular fuera del lock y re-chequear adentro.

5. **Los extractores zip no validan la ruta canónica** (`ModpackInstaller.kt:199`,
   `TerrariaInstaller.kt:58`). Rechazan `..` pero escriben siguiendo symlinks
   preexistentes dentro del directorio del servidor. `AppViewModel.resolveInside`
   ya hace el chequeo canónico correcto y el extractor Rust de `.deb` quita
   symlinks colgantes: reusar ese criterio antes de escribir.

6. **Las acciones de CI van sin pin por SHA** (`.github/workflows/build.yml` usa
   `@v4` mutable) en el mismo job que restaura el keystore de firma. Fijar cada
   action a un SHA completo.

7. **Lean — `scripts/` era código muerto** (borrado en esta misma rama).
   `scripts/mc.py` (3,6k líneas) y `scripts/terraria_script_termux.sh` (1,9k)
   no tenían ninguna referencia en la app, docs o build: eran los prototipos
   de Termux que la app reemplazó.

8. **Lean — `CONTRIBUTING.md` quedó desactualizado.** El árbol de paquetes lista
   `engine/ProcessTree.kt` (no existe; hoy están `OrphanTracker.kt` y el core
   Rust) y describe `DebExtractor`/`Http` como extracción Kotlin, cuando son
   shims sobre `native/serverbox-core`. Refrescar el árbol.

### Nice to have

9. `ServerRepository.get()` decodifica el JSON completo en cada llamada; con
   pocos servidores no duele, pero es trabajo repetido por lookup.
10. `material-icons-extended` entero por ~26 iconos usados; el release se salva
    por R8, el APK debug arrastra todo el set.
11. `get_bytes` en el core Rust lee la respuesta completa sin límite: un
    endpoint que devuelve GBs revienta la memoria del teléfono. Cortar a un
    máximo razonable.
12. `Elf.interpreter()` devuelve `null` ante un ELF corrupto y eso se lee como
    "nativo compatible"; el error aparece recién al hacer exec, confuso.

Omitidos por menores (3): `SetupWizard.kt`/`AppViewModel.kt` son archivos
grandes pero sin un bug concreto; `versionCode = 1` fijo; iconos PNG en un solo
density. Descartados a propósito: `targetSdk = 28` y el jar de Fabric sin
checksum son decisiones documentadas en el código, no hallazgos.

**Verdict:** sano en lo importante — checksums en casi todo, borrado seguro,
límites de memoria en consola y editor. Primero corregir el hallazgo 1.
**Lean: −5.556 líneas posibles** (hallazgo 7); ninguna dependencia eliminable
sin reemplazarla por otra.

**Not checked:** no se corrió ningún test ni build local (el teléfono de
desarrollo no tiene JDK, Android SDK ni Rust; la verificación va por GitHub
Actions). Pantallas grandes (`SetupWizard`, `AddonsScreen`, `TunnelSheet`)
revisadas por búsqueda puntual, no línea por línea. `scripts/` solo se leyó la
cabecera. Ningún hallazgo fue corregido: este documento es el informe.

## Super-Linter: ¿es buen añadido? No, todavía no

Evaluado contra este repo, no contra el caso general:

- Hoy no hay **ningún** linter configurado (sin `.github/linters/`, sin
  ktlint/detekt, sin clippy/rustfmt de proyecto) y el único control es el
  workflow `build.yml`: tests JVM + build Rust + APKs, en cada push a `master`.
- Con su default (`VALIDATE_ALL_CODEBASE=true`), la primera corrida lintaría
  todo: las 5,5k líneas legacy de `scripts/` (pylint, shellcheck), ~11k de
  Kotlin sin baseline de ktlint, y Clippy duplicando compilación que CI ya
  hace. Resultado previsible: una lista enorme en rojo, sin señal útil sobre
  el código nuevo.
- El beneficio real (YAML/Actions, Markdown, shell) es chico para un proyecto
  de una persona, y el coste es una imagen Docker pesada en cada corrida más
  el mantenimiento de versiones pinneadas.
- **Cuándo revisitarlo:** en un PR separado, solo sobre archivos cambiados
  (`VALIDATE_ALL_CODEBASE=false`), excluyendo `scripts/` (o después de borrarlo,
  hallazgo 7), con lenguajes acotados (YAML, GitHub Actions, Markdown, Shell) y
  versión fijada. Hasta entonces, no se añade ningún workflow de Super-Linter.

## Calcite: evidencia del spike (tinuxongit/calcite)

- Upstream publica `calcite-26.4-beta-4-linux-arm64` (41,4 MB, SHA-256
  `ad66bc92…77e`, coincide con el digest de la release).
- El binario es un ELF aarch64 **glibc dinámico**: intérprete
  `/lib/ld-linux-aarch64.so.1`, librerías `libc.so.6`, `libm.so.6`,
  `libpthread.so.0`, `libdl.so.2`.
- Android no tiene ese intérprete. El propio criterio de la app,
  `Elf.isAndroidNative()` en `runtime/Elf.kt`, lo marca como no ejecutable
  acá ("a Linux build asks for /lib/ld-linux*.so*, which Android lacks").
  Pumpkin funciona porque publica un binario `android-aarch64` específico.
- `--help`/`--initSettings` funcionan en un Linux glibc común (este entorno
  lo es), pero eso no prueba nada en Android. El primer arranque descarga el
  servidor vanilla 26.4 de Mojang (~50 MB) y recién después escribe
  `server.properties`/`eula.txt`.
- **Conclusión:** añadir Calcite hoy sería poner en la lista un loader que no
  puede arrancar. No se implementó.

## ¿Qué tan complicado sería una versión Android de Calcite?

**Complejo en el rango medio-alto, y el trabajo no es el servidor: es el
build, dos riesgos de dependencias y el mantenimiento.** Solo evaluación;
nada de esto se hizo.

### Lo que juega a favor

- Es Rust casi puro (tokio, rustls, serde): compilar para
  `aarch64-linux-android` con el NDK es el mismo patrón que NyxHost ya usa en
  CI para su propio core (`cargoBuildCore`: clang del NDK como linker/CC,
  `-z max-page-size=16384`).
- La GUI (eframe/winit) es una feature opcional apagada por defecto: el build
  headless no la toca. El `build.rs` del binario es no-op fuera de Windows.
- `tools/vanilla.sh` (descarga vanilla + Vineflower + JDK para los datos de
  build) corre en el host de CI, no en el target.
- La consola por stdin/stdout y `--nogui` encajan con `ProcessHost` tal cual;
  el parser del jar vanilla es Rust (`calcite-java`), no necesita JVM.

### Riesgos concretos, en orden

1. **TLS.** Upstream usa ureq con `platform-verifier`, que en Android obtiene
   los certificados vía JNI/JVM. Un ejecutable nativo lanzado por
   `ProcessBuilder` no tiene ART inicializado: la verificación de Mojang y de
   los session servers puede fallar. Mitigación probable: cambiar las raíces a
   `webpki-roots` (raíces Mozilla embebidas). Es un cambio chico de features en
   el workspace, pero es *el* punto que puede no tener arreglo limpio.
2. **Dependencias en C.** `mimalloc-sys` y `libdeflater` compilan C y necesitan
   el clang del NDK como `CC` del target; mimalloc además debe convivir con
   Bionic y páginas de 16K. Si molesta, hay salida localizada: el crate
   `calcite-allocator` está separado y se puede caer al allocator del sistema
   perdiendo solo el tuning de memoria.
3. **Primer arranque en el teléfono.** Descargar y parsear el jar vanilla de
   ~50 MB dentro del directorio del servidor es viable (la app ya escribe ahí),
   pero hay que probarlo en hardware real: tiempo, memoria y qué pasa si el
   usuario corta el proceso a mitad.
4. **Solo arm64.** `armeabi-v7a` quedaría fuera, igual que Pumpkin hoy.

### Dónde viviría el binario y qué obliga

Como upstream no publica build Android, haría falta un fork de
`tinuxongit/calcite` con un workflow que compile por cada tag beta y suba el
asset `…-android-arm64`; NyxHost descargaría de ahí, fijado por tag + SHA-256
(nunca el `latest` de upstream). Calcite es **AGPL-3.0**: publicar el binario
obliga a ofrecer el código fuente correspondiente (el fork en el commit exacto
+ nuestros cambios) y mantener los avisos de licencia. Es burocracia de
distribución, no código, pero es trabajo real por cada release.

### Esfuerzo estimado por fases

- **A. Spike de compilación** (fork + workflow cross + raíces webpki + flags
  16K): primer binario que linkee puede llevar de medio día a dos días;
  los errores, si aparecen, estarán en TLS o en las deps C.
- **B. Smoke en dispositivo** (instalar, primer arranque con descarga de
  Mojang, mundo, cliente, consola, parada limpia): horas si A sale limpio;
  días si hay que depurar en runtime sin logs de Java.
- **C. Integración en NyxHost:** chica, el patrón de Pumpkin ya existe
  (flavor sin JVM, downloader con digest, icono, tests, docs). Horas.
- **D. Mantenimiento:** el proyecto upstream está en beta con releases cada
  pocos días fijadas a snapshots de MC. Cada bump es rebuild + nuevo hash;
  si no se sigue el ritmo, la app queda atada a un beta viejo.

### Alternativas, de menor a mayor coste para este repo

1. **Pedirle al autor un build `android-arm64`.** Él ya compila cada release
   para tres plataformas; agregaría un target más a su script *si* sus
   dependencias se lo permiten (el problema TLS de Android sería suyo también,
   pero en su build de escritorio no existe). Coste para NyxHost: un issue.
   Incertidumbre: es un proyecto beta de una persona que no acepta PRs.
2. **Fork propio con CI** (fases A–D de arriba). Control total; coste de
   mantenimiento permanente.
3. **Ejecutar el binario glibc vía un loader de Termux** (descartado en el
   spike): más frágil que compilar para Android y con el mismo problema de
   fondo.

**Veredicto:** no vale la pena hacerlo ahora. Dejar el camino abierto con un
issue a upstream pidiendo el target Android, y reevaluar cuando Calcite tenga
una release estable o publique builds para Android.
