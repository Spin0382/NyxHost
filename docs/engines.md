# Engines: Minecraft and Terraria

How NyxHost gets each server running. This covers the setup wizard and the
per-engine launch behaviour in more detail than the README.

## Setup wizard

1. Choose a game: Minecraft or Terraria, and the flavour inside Minecraft.
2. Configure: name, players, memory (Minecraft only), port, gamemode, seed.
3. Version + install: the wizard shows the detected version (the latest stable release
   for the flavour, or the chosen Terraria build) and one tap downloads the runtime
   and the server files.

Runtimes come from the Termux apt repository (headless OpenJDK for Minecraft, Mono for
Terraria), the same way `pkg install` works: the `Packages` index is parsed,
dependencies resolved and each `.deb` extracted (ar + tar.xz/tar.gz) into
`<filesDir>/prefix`. Termux itself does not need to be installed. Before reusing an
existing prefix, `RuntimeInstaller` checks the ELF headers of `java` and `mono` with
`Elf.kt` and wipes a prefix built for another ABI, which would otherwise fail later
with an opaque `Exec format error`.

## Minecraft (Java Edition)

`Engines.build()` launches a jar-based server like this:

```
java -Xms<N>M -Xmx<N>M -Djava.io.tmpdir=<prefix tmp> -Dfile.encoding=UTF-8 -jar server.jar nogui
```

There is no `-XX:+UseG1GC`: 32-bit JVMs reject that flag and the server dies with
"Option -XX:+UseG1GC not supported", so the JVM picks its own collector.
`-Djava.io.tmpdir` points at a writable folder inside the extracted prefix, because
the Termux JDK expects its tmpdir under its own prefix path, which does not exist here.

Forge and NeoForge are installed with their official installers and launched through
the generated `run.sh`; memory reaches them through `JAVA_TOOL_OPTIONS` instead.
Pumpkin is a native Rust server. It runs without a JVM and reads its port and
gamemode from `pumpkin.toml` instead of `server.properties`.

Android ships no JVM, so `JvmLocator` searches for one in this order:

```
<filesDir>/runtimes/*/bin/java            (a runtime dropped in by hand or set up in code)
<filesDir>/runtimes/bin/java
<filesDir>/prefix/usr/bin/java            (the symlink RuntimeInstaller creates)
<filesDir>/prefix/usr/lib/jvm/*/bin/java  (full Termux .deb layout, newest JDK first)
```

`Engines.prepare()` writes `eula.txt` (acceptance is configurable per server) and
`server.properties` (`server-port`, `max-players`, `motd`, `level-seed`, `gamemode`,
`difficulty`, `online-mode`, `pvp`). Both writes are idempotent and preserve lines the
app does not own.

## Terraria

The official zip from terraria.org is downloaded and the Linux build extracted
(`Linux/TerrariaServer.exe` plus its DLLs, with the bundled Mono runtime files
dropped). It launches through the installed Mono:

```
mono --server --gc=sgen -O=all Linux/TerrariaServer.exe -config serverconfig.txt
```

Without an existing `serverconfig.txt` the server gets `-port` and `-maxplayers`
arguments instead. `Engines.prepare()` generates `serverconfig.txt` with an
auto-created world on first run, so the dedicated server boots without the
interactive "Choose World / size / difficulty" prompts. Files can also be imported
through the system picker (`OpenDocument`) from the file manager screen.
