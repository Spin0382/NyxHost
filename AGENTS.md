# AGENTS.md

Puntos de partida para un agente en este repo:

- App Android nativa (Kotlin + Jetpack Compose) que hostea servidores de Minecraft y
  Terraria en el dispositivo. Nombre público: NyxHost; paquete: `com.serverbox`.
- Lee `.github/CONTRIBUTING.md` antes de tocar build, firma o release: `targetSdk = 28`
  es deliberado y no se sube (los runtimes de Termux necesitan `exec()` en el data dir).
- La arquitectura completa (árbol de paquetes y flujo de arranque) está en CONTRIBUTING;
  los motores, en `docs/motores.md`; almacenamiento, rendimiento, tema y permisos, en
  `docs/`.
- Los tests de `app/src/test/` son JVM puro, sin Robolectric: `./gradlew :app:testDebugUnitTest`.
- La propuesta de reescritura del backend en Rust está en
  `docs/rust-migration-plan.md`; no empezar fases sin leerla.
- Estilo de código: sin frameworks de UI, sin DI, sin librería de navegación; la
  navegación va por estado en `ui/AppRoot.kt`.
