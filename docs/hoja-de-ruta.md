# Hoja de ruta

Lo hecho y lo que falta.

1. ✅ **Runtimes instalables** (OpenJDK + Mono vía repo Termux).
2. ✅ **Servidores de MC y Terraria descargables** (Paper API oficial; terraria.org).
3. **Gestión**: backups automáticos del mundo, monitor de RAM/CPU, autostart con el
   móvil, exportar carpeta a almacenamiento visible.
4. ✅ **Multi-tipo MC**: Purpur, Vanilla, Fabric, Folia, Forge, NeoForge, Pumpkin +
   selector de versión.
5. ✅ Túnel/remotización para jugar fuera de la red local (playit.gg).
6. **Backend en Rust** (propuesta analizada): ver [rust-migration-plan.md](rust-migration-plan.md).

## Bugs arreglados

- **Estado stale tras un crash**: los hilos JNI de líneas y exits morían al primer
  fallo de callback, y desde ahí la app no volvía a saber de ninguna salida. Ahora
  limpian la excepción y siguen, y `ProcessHost` además marca el servidor como parado
  cuando el pipe rechaza una escritura.
- **El teclado tapaba la consola**: mientras el IME está visible, la cabecera y la
  tarjeta de info se pliegan con animación y la consola se queda con el alto libre.
