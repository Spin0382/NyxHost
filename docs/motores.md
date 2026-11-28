# Motores: Minecraft y Terraria

Lo que el README no cuenta sobre cómo NyxHost pone cada servidor en pie. El asistente de
primera ejecución y el comportamiento por motor, con el detalle que necesitas para tocar
código sin sorpresas.

## Asistente de primera ejecución

1. **Elegir juego**: Minecraft o Terraria, y el sabor dentro de Minecraft.
2. **Configurar**: nombre, jugadores, memoria (MC), puerto, gamemode, semilla.
3. **Versión + instalar**: muestra la versión detectada (última Paper estable / el build
   de Terraria elegido) y con un toque descarga e instala runtime y archivos del servidor.

El runtime se obtiene del **repositorio apt de Termux** (OpenJDK headless para Minecraft,
Mono para Terraria), igual que `pkg install`: se parsea el índice `Packages`, se resuelve
la dependencia y se extrae cada `.deb` (ar + tar.xz) en `<filesDir>/prefix`. No requiere
Termux instalado. `Elf.kt` lee la cabecera del binario para rechazar un prefix construido
para otra ABI, que fallaría después con un opaco `Exec format error`.

## Minecraft (Java Edition)

`Engines.build()` lanza, según el sabor:

```
java -Xms<N>M -Xmx<N>M -XX:+UseG1GC -Dfile.encoding=UTF-8 -jar server.jar nogui
```

Forge y NeoForge se instalan con su installer oficial y arrancan por `run.sh`; ahí la
memoria se pasa por `JAVA_TOOL_OPTIONS`. Pumpkin es un servidor nativo en Rust: corre sin
JVM y toma puerto y gamemode de `pumpkin.toml` en lugar de `server.properties`.

Android no trae JVM, así que `JvmLocator` busca un **JRE embebido** en, por este orden:

```
<filesDir>/prefix/usr/bin/java            (el que instala el asistente)
<filesDir>/prefix/usr/lib/jvm/*/bin/java  (layout completo del .deb de Termux)
<filesDir>/runtimes/*/bin/java            (JRE traído a mano)
```

La app escribe `eula.txt` (aceptación configurable) y `server.properties` (`server-port`,
`max-players`, motd, gamemode, dificultad, `online-mode`) de forma idempotente.

## Terraria

Se descarga el zip oficial de terraria.org, se extrae el build de Linux
(`Linux/TerrariaServer.exe` + DLLs, descartando el runtime mono embebido del zip) y se
lanza con el Mono instalado:

```
mono TerrariaServer.exe -config serverconfig.txt
```

Si no existe `serverconfig.txt`, la app lo genera con un mundo automático. También se
pueden importar archivos con SAF desde la pantalla de detalle.
