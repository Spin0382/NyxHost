# ServerBox

App **nativa Android** (Kotlin + Jetpack Compose) para hostear y gestionar servidores de
**Minecraft (Java Edition)** y **Terraria** en el propio dispositivo, al estilo de
[Anvil-MC](https://play.google.com/store/apps/details?id=com.armmc.app).

Diseñada para ser **rápida y ligera**:

- 100 % nativa: Kotlin + Compose Material 3, **sin** frameworks de UI, sin DI, sin
  librería de navegación (navegación por estado en 10 líneas).
- Arranque en frío mínimo: single Activity, `ServiceLocator` manual en la `Application`.
- Todo el trabajo pesado corre en **subprocesos del sistema** (JVM / binario de
  Terraria), fuera del proceso de la UI.
- Consola con buffer acotado (2 000 líneas) y auto-scroll solo cuando estás abajo.
- Versión release con R8 (`minify` + `shrinkResources`).

## Arquitectura

```
app/src/main/java/com/serverbox/
├── ServerBoxApp.kt            # singletons: repositorio, consola, ProcessHost
├── MainActivity.kt            # única Activity (Compose)
├── model/ServerConfig.kt      # configuración serializable por servidor
├── data/
│   ├── ServerRepository.kt    # índice JSON + carpeta por servidor
│   └── ConsoleStore.kt        # buffer circular de consola por servidor
├── engine/
│   ├── Engines.kt             # construye el comando de arranque (MC / Terraria)
│   ├── JvmLocator.kt          # localiza el JRE embebido para Minecraft
│   └── ProcessHost.kt         # supervisa procesos, bombea stdout/stderr
├── service/ServerService.kt   # foreground service + notificación + wake lock
├── download/PaperDownloader.kt# descarga server.jar desde la API de PaperMC
└── ui/                        # pantallas Compose
```

Flujo de arranque:

```
UI ──startForegroundService──▶ ServerService
                                  ├─ Engines.prepare()   (eula.txt, server.properties)
                                  ├─ Engines.build()     (comando + working dir)
                                  ├─ ProcessHost.start() (ProcessBuilder)
                                  └─ startForeground()   (notificación + wake lock)

ProcessHost ──stdout/stderr──▶ ConsoleStore ──StateFlow──▶ Consola en pantalla
```

## Build

```bash
./gradlew :app:assembleDebug        # APK en app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # tests unitarios (JVM puro)
./gradlew :app:assembleRelease      # release con R8
```

Requisitos: JDK 17+, Android SDK (platform 34, build-tools 34).

## Asistente de primera ejecución

Al abrir la app por primera vez, un asistente de 3 pasos:

1. **Elegir juego**: Minecraft o Terraria.
2. **Configurar**: nombre, jugadores, memoria (MC).
3. **Versión + instalar**: muestra la versión (última Paper estable / Terraria 1.4.4.9)
   y con un toque descarga e instala todo: runtime + archivos del servidor.

El runtime se obtiene del **repositorio apt de Termux** (OpenJDK headless para Minecraft,
Mono para Terraria), igual que `pkg install`: se parsea el índice `Packages`, se resuelve
la dependencia y se extrae cada `.deb` (ar + tar.xz) en `<filesDir>/prefix`. No requiere
Termux instalado.

## Cómo funciona cada motor

### Minecraft (Java Edition)

`Engines.build()` lanza:

```
java -Xms<N>M -Xmx<N>M -Dfile.encoding=UTF-8 -jar server.jar nogui
```

Android no trae JVM, así que la app busca un **JRE embebido** en:

```
<filesDir>/runtimes/<nombre>/bin/java
```

El asistente instala el OpenJDK automáticamente en `<filesDir>/prefix`; `JvmLocator`
busca ahí primero (y también en `runtimes/` para JREs traídos a mano).

La app escribe `eula.txt` (aceptación configurable) y `server.properties`
(`server-port`, `max-players`, `online-mode=false`) de forma idempotente.

### Terraria

`Engines.build()` localiza el ejecutable (configurado a mano o por candidatos
`terraria-server`, `TerrariaServer`, `tshock`…) y lanza:

```
./terraria-server -port <puerto> -maxplayers <n>
```

El asistente descarga el zip oficial de terraria.org, extrae el build de Linux
(`Linux/TerrariaServer.exe` + DLLs, descartando el runtime mono embebido del zip) y lo
lanza con el Mono instalado. También se pueden importar archivos con SAF desde la
pantalla de detalle.

## Roadmap

1. ✅ **Runtimes instalables** (asistente: OpenJDK + Mono vía repo Termux).
2. ✅ **Servidores de MC y Terraria descargables** (Paper API oficial; terraria.org).
3. **Gestión**: backups automáticos del mundo, monitor de RAM/CPU, autostart con el
   móvil, exportar carpeta a almacenamiento visible.
4. **Multi-tipo MC**: Purpur, Vanilla, Fabric, Folia + selector de versión.
5. Túnel/remotización para jugar fuera de la red local (equivalente al "no port
   forwarding" de Anvil-MC).

## Permisos

- `FOREGROUND_SERVICE[_SPECIAL_USE|_DATA_SYNC]`: mantener los servadores vivos en
  segundo plano con notificación visible.
- `WAKE_LOCK`: evitar que el dispositivo duerma con jugadores conectados.
- `INTERNET`: descarga de Paper y (futuro) túnel.
- `POST_NOTIFICATIONS` (Android 13+): pedido en el primer arranque.
