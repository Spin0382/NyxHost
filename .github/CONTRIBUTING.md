# Contribuir a NyxHost

Este documento junta lo que un agente o un colaborador necesita para compilar, probar y
entender el proyecto. Lo que ve un jugador está en el README; lo técnico vive aquí y en
`docs/`.

## Build

```bash
./gradlew :app:assembleDebug        # APK en app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # tests unitarios (JVM puro)
./gradlew :app:assembleRelease      # release con R8 + baseline profile embebido
```

Requisitos: JDK 17+, Android SDK (platform 34). AGP 8.6.1, Kotlin 2.0.21, Gradle 8.7.

`targetSdk = 28` es **deliberado** y no debe subirse: Android 10+ bloquea `exec()` de
archivos en el directorio de datos escribible de la app a partir de target 29, y correr los
runtimes de Termux lo necesita, exactamente como Termux (que también fija 28). No se
publica en Play, así que el único lint que se desactiva es `ExpiredTargetSdkVersion`.

La firma propia se toma de `keystore.properties` (ignorado por git); mientras no exista,
debug y release usan la keystore de debug, así los APKs de prueba comparten firma con el de
desarrollo y no hay que desinstalar nada.

El módulo `:baselineprofile` genera el perfil con Macrobenchmark contra un dispositivo
conectado (`./gradlew :baselineprofile:generateBaselineProfile`) y `assembleRelease` lo
compila dentro del APK en `assets/dexopt/baseline.prof`; `profileinstaller` lo aplica tras
cada actualización.

## Arquitectura

```
app/src/main/java/com/serverbox/
├── ServerBoxApp.kt              # ServiceLocator: repositorio, consola, ProcessHost, instaladores
├── MainActivity.kt              # única Activity (Compose)
├── model/ServerConfig.kt        # GameType, ServerFlavor y configuración serializable
├── data/
│   ├── ServerRepository.kt      # índice JSON + una carpeta por servidor, con cache
│   ├── ConsoleStore.kt          # buffer circular de consola por servidor
│   └── AddonFiles.kt            # rutas de mods/plugins por sabor
├── engine/
│   ├── Engines.kt               # prepara (eula/properties/toml) y construye el comando
│   ├── JvmLocator.kt            # localiza el JRE embebido para Minecraft
│   ├── ProcessHost.kt           # arranca, supervisa y bombea stdout/stderr
│   └── ProcessTree.kt           # árbol de PID vía /proc: matar el árbol, no solo la raíz
├── runtime/
│   ├── TermuxRepo.kt            # índice `Packages` del repo apt de Termux
│   ├── DebExtractor.kt          # .deb → ar → tar.xz, sin dependencias
│   ├── Elf.kt                   # cabecera ELF: detecta la ABI del paquete instalado
│   ├── RuntimeInstaller.kt      # OpenJDK headless + Mono en <filesDir>/prefix
│   └── TerrariaInstaller.kt     # zip oficial de terraria.org
├── download/
│   ├── Http.kt                  # GET/POST con timeout, reintento y descargas reanudables
│   ├── McDownloaders.kt         # Paper, Purpur, Folia, Vanilla, Fabric, Forge, NeoForge, Pumpkin
│   ├── Modrinth.kt              # búsqueda y versiones (api.modrinth.com/v2)
│   ├── ModrinthIcons.kt         # cache LRU + disco para los iconos
│   └── ModpackInstaller.kt      # modpacks .mrpack
├── tunnel/
│   ├── PlayitManager.kt         # binario playit, túnel, reinicio y dirección
│   ├── PlayitStatus.kt          # parseo de la URL que imprime playit
│   └── PollPolicy.kt            # backoff del sondeo del túnel
├── service/ServerService.kt     # foreground service + notificación + wake lock
└── ui/
    ├── AppRoot.kt               # navegación por estado
    ├── AppViewModel.kt          # AndroidViewModel único de la app
    ├── theme/{Theme,Motion,Glow}.kt
    ├── ServerListScreen.kt      # home: fichas + asistente
    ├── ServerDetailScreen.kt    # consola + arranque/parada
    ├── ServerSettingsScreen.kt  # edición de ServerConfig
    ├── SetupWizard.kt           # asistente de 3 pasos
    ├── AddonsScreen.kt          # mods/plugins del servidor
    ├── ModrinthPicker.kt        # buscador de Modrinth
    ├── FileManagerScreen.kt     # gestor de archivos
    ├── TunnelSheet.kt           # playit.gg
    ├── InstallProgress.kt       # progreso de descarga/instalación
    └── FlavorUi.kt / DropdownField.kt / Formatting.kt / Clipboard.kt
```

Flujo de arranque:

```
UI ──startForegroundService──▶ ServerService
                                  ├─ Engines.prepare()   (eula.txt, server.properties, pumpkin.toml)
                                  ├─ Engines.build()     (comando + working dir + env)
                                  ├─ ProcessHost.start() (ProcessBuilder, PID vía /proc)
                                  └─ startForeground()   (notificación + wake lock)

ProcessHost ──stdout/stderr──▶ ConsoleStore ──StateFlow──▶ Consola en pantalla
            └─ /proc─────────▶ ProcessTree  ──señales───▶ el árbol completo al parar
```

## Pruebas

`app/src/test/` es JVM puro, sin Robolectric ni instrumentación: `ServerRepositoryTest`,
`ConsoleStoreTest`, `EnginesTest`, `ProcessHostTest`, `ProcessTreeTest`, `RuntimeTest`,
`HttpTest`, `McDownloadersTest`, `ModrinthTest`, `ModpackInstallerTest`, `PlayitStatusTest`
y `PollPolicyTest`.

## Release

El APK se publica en GitHub Releases, no en git. Para instalar la última release en un
dispositivo conectado:

```bash
# download the latest APK and install it over adb
curl -sL -o NyxHost.apk https://github.com/Spin0382/NyxHost/releases/latest/download/NyxHost.apk
adb install NyxHost.apk
```
