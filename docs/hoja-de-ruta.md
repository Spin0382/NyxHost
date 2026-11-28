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

## Bugs conocidos

- **Estado stale tras un crash**: si el servidor muere solo (falta de RAM), la tarjeta
  sigue en «Detener» y solo se descubre al mandar un comando («el servidor ya no
  escucha»). `ProcessHost` sí anuncia el exit; falta que la UI vuelva a «Iniciar»
  cuando el proceso termina por su cuenta.
- **El teclado tapa la consola**: al tocar «Comando» el campo sube y deja la consola
  casi invisible. La consola debería ser lo que se ve al escribir, con una animación
  corta de expansión en vez de ceder el espacio al teclado.
